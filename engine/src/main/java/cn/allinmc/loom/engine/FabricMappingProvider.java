package cn.allinmc.loom.engine;

import cn.allinmc.loom.api.MappingProvider;
import cn.allinmc.loom.engine.internal.path.PathSyntax;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingErrorCode;
import cn.allinmc.loom.model.MappingException;
import cn.allinmc.loom.model.MappingRequest;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingSupportResult;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.ProvenanceRecord;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 通过 Fabric Meta v2 选择并校验 Intermediary/Yarn 映射的执行期 Provider。 */
public final class FabricMappingProvider implements MappingProvider {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String MINECRAFT_VERSION = "1.21.11";
    private static final String META_BASE = "https://meta.fabricmc.net/v2/versions/";
    private static final String MAVEN_BASE = "https://maven.fabricmc.net/";
    private static final String INTERMEDIARY_ID = "fabric-intermediary";
    private static final String YARN_ID = "fabric-yarn";
    private static final String TINY_V2 = "tiny-v2";
    private static final String MAPPING_VERSION_OPTION = "mappingVersion";
    private final FabricExecutionTransport transport;
    private final FabricArtifactDownloader downloader;
    private final String providerId;
    private final String sourceNamespace;
    private final String targetNamespace;
    private final String metaKind;

    public FabricMappingProvider(FabricExecutionTransport transport, FabricArtifactDownloader downloader) {
        if (transport == null) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "transport", "传输层不能为空");
        }
        if (downloader == null) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "downloader", "构件下载器不能为空");
        }
        this.transport = transport;
        this.downloader = downloader;
        this.providerId = INTERMEDIARY_ID;
        this.sourceNamespace = "official";
        this.targetNamespace = "intermediary";
        this.metaKind = "intermediary";
    }

    public FabricMappingProvider(FabricExecutionTransport transport, FabricArtifactDownloader downloader, boolean yarn) {
        this(transport, downloader, yarn ? YARN_ID : INTERMEDIARY_ID);
    }

    public FabricMappingProvider(
            FabricExecutionTransport transport, FabricArtifactDownloader downloader, String providerId) {
        if (transport == null) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "transport", "传输层不能为空");
        }
        if (downloader == null) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "downloader", "构件下载器不能为空");
        }
        if (!INTERMEDIARY_ID.equals(providerId) && !YARN_ID.equals(providerId)) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "providerId", "Fabric provider 标识不受支持");
        }
        this.transport = transport;
        this.downloader = downloader;
        this.providerId = providerId;
        boolean yarn = YARN_ID.equals(providerId);
        this.sourceNamespace = yarn ? "intermediary" : "official";
        this.targetNamespace = yarn ? "named" : "intermediary";
        this.metaKind = yarn ? "yarn" : "intermediary";
    }

    public static FabricMappingProvider intermediary(
            FabricExecutionTransport transport, FabricArtifactDownloader downloader) {
        return new FabricMappingProvider(transport, downloader, false);
    }

    public static FabricMappingProvider yarn(FabricExecutionTransport transport, FabricArtifactDownloader downloader) {
        return new FabricMappingProvider(transport, downloader, true);
    }

    @Override
    public String id() {
        return providerId;
    }

    @Override
    public MappingSupportResult supports(MappingRequest request) {
        validateRequest(request);
        String unsupported = unsupportedReason(request);
        if (unsupported != null) {
            return new MappingSupportResult(false, unsupported, missingCapabilities(request));
        }
        return new MappingSupportResult(true, "Fabric 映射 Provider 支持当前精确目标和命名空间", List.of());
    }

    @Override
    public MappingResolution resolve(MappingRequest request) {
        validateRequest(request);
        MappingSupportResult support = supports(request);
        if (!support.supported()) {
            throw new MappingException(MappingErrorCode.NOT_SUPPORTED, supportFieldPath(request), support.reason());
        }
        String metaUri = META_BASE + metaKind + "/" + MINECRAFT_VERSION;
        JsonNode entry = selectMetaEntry(metaUri, requestedVersion(request));
        String version = text(entry, "version", "meta.version");
        String coordinate = text(entry, "maven", "meta.maven");
        boolean stable = bool(entry, "stable", "meta.stable");
        String gameVersion = text(entry, "gameVersion", "meta.gameVersion");
        if (!stable || !MINECRAFT_VERSION.equals(gameVersion) || "latest".equalsIgnoreCase(version)) {
            throw new MappingException(MappingErrorCode.NOT_FOUND, "meta", "没有稳定且精确匹配目标版本的 Fabric 映射");
        }
        URI artifactUri = mavenUri(coordinate, "artifact");
        URI sidecarUri = URI.create(artifactUri.toString() + ".sha256");
        byte[] mappingBytes = download(artifactUri, "artifact");
        byte[] sidecarBytes = download(sidecarUri, "sidecar");
        String actualDigest = ChecksumVerifier.sha256(mappingBytes);
        String sidecarDigest = parseSidecar(sidecarBytes);
        if (!actualDigest.equalsIgnoreCase(sidecarDigest)) {
            throw new MappingException(
                    MappingErrorCode.CHECKSUM_MISMATCH,
                    "sidecar.contentSha256",
                    "Fabric 映射实际摘要与 .sha256 旁车摘要不一致");
        }
        if (!matchesTinyHeader(mappingBytes, sourceNamespace, targetNamespace)) {
            throw new MappingException(
                    MappingErrorCode.CANDIDATE_INVALID,
                    "candidate.namespaceHeader",
                    "实际 Tiny/Tiny v2 header 与请求命名空间不匹配或格式非法");
        }
        MappingSelection selection = new MappingSelection(
                providerId, version, sourceNamespace, targetNamespace, actualDigest);
        String artifact = artifactUri.toString();
        ProvenanceRecord provenance = new ProvenanceRecord(
                coordinate,
                metaUri,
                "fabric-meta-v2",
                "fabric-meta:" + metaKind + ":" + version,
                actualDigest,
                "mapping-header-v1",
                1,
                List.of(metaUri, artifact, sidecarUri.toString(), "maven-sidecar", "tiny-header-verified"));
        MappingTransformationStep step = new MappingTransformationStep(
                "tiny-header-validation", sourceNamespace, targetNamespace, "mapping-header", "v1");
        MappingCandidate candidate = new MappingCandidate(
                selection, artifact, provenance, List.of(TINY_V2), List.of(step), 10);
        if (request.lockedSelection() != null && !request.lockedSelection().equals(selection)) {
            throw new MappingException(MappingErrorCode.LOCK_MISMATCH, "lockedSelection", "锁定映射身份与实际 Fabric 映射不一致");
        }
        return new MappingResolution(candidate, List.of(step));
    }

    private JsonNode selectMetaEntry(String metaUri, String requestedVersion) {
        JsonNode root = readMeta(metaUri);
        if (!root.isArray()) {
            throw new MappingException(MappingErrorCode.NOT_FOUND, "meta", "Fabric Meta 响应必须是数组");
        }
        List<JsonNode> matches = new ArrayList<>();
        for (JsonNode entry : root) {
            if (!entry.isObject()) {
                continue;
            }
            String version = optionalText(entry, "version");
            String gameVersion = optionalText(entry, "gameVersion");
            if (version == null || gameVersion == null || !MINECRAFT_VERSION.equals(gameVersion)
                    || !bool(entry, "stable", "meta.stable") || "latest".equalsIgnoreCase(version)) {
                continue;
            }
            if (requestedVersion == null || requestedVersion.equals(version)) {
                matches.add(entry);
            }
        }
        if (matches.isEmpty()) {
            throw new MappingException(MappingErrorCode.NOT_FOUND, "meta.version", "Fabric Meta 没有稳定且精确匹配的映射版本");
        }
        matches.sort((left, right) -> compareMappingVersions(
                optionalText(right, "version"), optionalText(left, "version")));
        return matches.get(0);
    }

    private static int compareMappingVersions(String left, String right) {
        String[] leftParts = left.split("\\+build\\.", -1);
        String[] rightParts = right.split("\\+build\\.", -1);
        if (leftParts.length == 2 && rightParts.length == 2 && leftParts[0].equals(rightParts[0])) {
            try {
                return Integer.compare(Integer.parseInt(leftParts[1]), Integer.parseInt(rightParts[1]));
            } catch (NumberFormatException ignored) {
                // 非标准 build 后缀退回稳定的字典序比较
            }
        }
        return left.compareTo(right);
    }

    private JsonNode readMeta(String uri) {
        FabricTransportResponse response;
        try {
            response = transport.execute(URI.create(uri));
        } catch (FabricExecutionException exception) {
            throw new MappingException(MappingErrorCode.NOT_FOUND, "meta", "Fabric Meta 请求失败", exception);
        }
        if (response == null || response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new MappingException(MappingErrorCode.NOT_FOUND, "meta", "Fabric Meta 返回非成功状态");
        }
        try {
            return MAPPER.readTree(response.bytes());
        } catch (IOException | RuntimeException exception) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, "meta", "Fabric Meta JSON 格式非法", exception);
        }
    }

    private byte[] download(URI uri, String fieldPath) {
        try {
            return downloader.download(uri);
        } catch (FabricArtifactDownloadException exception) {
            throw new MappingException(MappingErrorCode.NOT_FOUND, fieldPath, "Fabric 映射构件下载失败", exception);
        }
    }

    private static URI mavenUri(String coordinate, String fieldPath) {
        List<String> parts = PathSyntax.splitLiteral(coordinate, ':');
        if (parts.size() < 3 || parts.size() > 4 || !parts.stream().allMatch(FabricMappingProvider::hasMavenCharacters)) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, "meta.maven", "Maven 坐标格式非法");
        }
        String group = parts.get(0);
        String artifact = parts.get(1);
        String version = parts.get(2);
        String classifier = parts.size() == 4 ? parts.get(3) : null;
        if (group.isBlank() || artifact.isBlank() || version.isBlank()
                || (classifier != null && classifier.isBlank())) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, "meta.maven", "Maven 坐标字段不能为空");
        }
        StringBuilder path = new StringBuilder(MAVEN_BASE)
                .append(group.replace('.', '/')).append('/').append(artifact).append('/').append(version).append('/')
                .append(artifact).append('-').append(version);
        if (classifier != null) {
            path.append('-').append(classifier);
        }
        path.append(".jar");
        try {
            URI uri = URI.create(path.toString());
            if (!MAVEN_BASE.startsWith(uri.getScheme() + "://" + uri.getHost() + "/")) {
                throw new IllegalArgumentException("来源主机不受控");
            }
            return uri;
        } catch (IllegalArgumentException exception) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, fieldPath, "Maven 构件地址非法", exception);
        }
    }

    private static boolean hasMavenCharacters(String part) {
        for (int index = 0; index < part.length(); index++) {
            char value = part.charAt(index);
            if (!PathSyntax.isAsciiAlphanumeric(value) && value != '.' && value != '_' && value != '+' && value != '-') {
                return false;
            }
        }
        return true;
    }

    private static String parseSidecar(byte[] bytes) {
        String value = new String(bytes, StandardCharsets.US_ASCII).trim().split("\\s+", -1)[0].toLowerCase(Locale.ROOT);
        if (!value.matches("[0-9a-f]{64}")) {
            throw new MappingException(MappingErrorCode.CHECKSUM_INVALID, "sidecar.contentSha256", "旁车摘要必须是 64 位十六进制值");
        }
        return value;
    }

    private static boolean matchesTinyHeader(byte[] bytes, String source, String target) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        int end = text.indexOf('\n');
        String header = end >= 0 ? text.substring(0, end) : text;
        if (header.startsWith("\uFEFF")) {
            header = header.substring(1);
        }
        if (header.endsWith("\r")) {
            header = header.substring(0, header.length() - 1);
        }
        String[] fields = header.split("\\t", -1);
        int start;
        if (fields.length >= 5 && "tiny".equals(fields[0]) && "2".equals(fields[1]) && "0".equals(fields[2])) {
            start = 3;
        } else if (fields.length >= 3 && "v1".equals(fields[0])) {
            start = 1;
        } else {
            return false;
        }
        Set<String> namespaces = new HashSet<>();
        for (int index = start; index < fields.length; index++) {
            if (!fields[index].matches("[A-Za-z0-9][A-Za-z0-9._-]*") || !namespaces.add(fields[index])) {
                return false;
            }
        }
        return fields.length - start >= 2 && source.equals(fields[start]) && target.equals(fields[start + 1]);
    }

    private String unsupportedReason(MappingRequest request) {
        LoomTarget target = request.target();
        if (!MINECRAFT_VERSION.equals(target.minecraftVersion()) || target.loader() != LoaderId.FABRIC) {
            return "仅支持 Minecraft 1.21.11 与 Fabric 目标";
        }
        if (!request.allowedProviderIds().isEmpty() && !request.allowedProviderIds().contains(providerId)) {
            return "允许的 provider 列表不包含当前 Fabric provider";
        }
        if (request.lockedSelection() != null && !providerId.equals(request.lockedSelection().providerId())) {
            return "锁定选择的 provider 与当前 Fabric provider 不匹配";
        }
        if (!sourceNamespace.equals(request.sourceNamespace()) || !targetNamespace.equals(request.targetNamespace())) {
            return "请求命名空间方向与当前 Fabric provider 不匹配";
        }
        if (request.lockedSelection() != null && "latest".equalsIgnoreCase(request.lockedSelection().mappingVersion())) {
            return "锁定映射版本不得使用 latest";
        }
        if ("latest".equalsIgnoreCase(request.options().get(MAPPING_VERSION_OPTION))) {
            return "请求映射版本不得使用 latest";
        }
        if (!request.requiredCapabilities().stream().allMatch(TINY_V2::equals)) {
            return "当前 Fabric provider 仅声明 tiny-v2 能力";
        }
        return null;
    }

    private static List<String> missingCapabilities(MappingRequest request) {
        return request.requiredCapabilities().stream().filter(value -> !TINY_V2.equals(value)).distinct().sorted().toList();
    }

    private String requestedVersion(MappingRequest request) {
        String option = request.options().get(MAPPING_VERSION_OPTION);
        if (option != null && !option.isBlank()) {
            return option;
        }
        MappingSelection locked = request.lockedSelection();
        return locked == null ? null : locked.mappingVersion();
    }

    private static void validateRequest(MappingRequest request) {
        if (request == null) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "request", "请求不能为空");
        }
    }

    private static String supportFieldPath(MappingRequest request) {
        if (request.lockedSelection() != null && "latest".equalsIgnoreCase(request.lockedSelection().mappingVersion())) {
            return "lockedSelection.mappingVersion";
        }
        if ("latest".equalsIgnoreCase(request.options().get(MAPPING_VERSION_OPTION))) {
            return "options.mappingVersion";
        }
        return "request";
    }

    private static String text(JsonNode node, String field, String path) {
        String value = optionalText(node, field);
        if (value == null) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, path, "Meta 字段必须是非空字符串");
        }
        return value;
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }

    private static boolean bool(JsonNode node, String field, String path) {
        JsonNode value = node.get(field);
        if (value == null || !value.isBoolean()) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, path, "Meta 字段必须是布尔值");
        }
        return value.booleanValue();
    }
}
