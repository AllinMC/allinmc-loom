package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.fabric.official.OfficialSourcePolicy;
import cn.allinmc.loom.engine.internal.path.PathSyntax;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** 执行期读取并严格绑定官方 Minecraft 与 Fabric Meta 元数据。 */
public final class FabricExecutionMetadataLoader {
    private static final ObjectMapper MAPPER = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder()
                    .maxNestingDepth(64).maxStringLength(16_384).build())
            .build())
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final URI MANIFEST_URI = URI.create(
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    private static final URI MAVEN_ROOT = URI.create("https://maven.fabricmc.net/");
    private static final String SOURCE_CODE = "AICL-FABRIC-METADATA-SOURCE";
    private static final String FORMAT_CODE = "AICL-FABRIC-METADATA-FORMAT";
    private static final String VERSION_CODE = "AICL-FABRIC-METADATA-VERSION";
    private static final String DIGEST_CODE = "AICL-FABRIC-METADATA-DIGEST";
    private static final String LOADER_MODULE = "net.fabricmc:fabric-loader";
    private static final String INTERMEDIARY_MODULE = "net.fabricmc:intermediary";
    private static final Pattern MAIN_CLASS = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+");
    private static final int MAX_REDIRECTS = 5;
    private static final long MAX_METADATA_RESPONSE_BYTES = 16L * 1024L * 1024L;

    private final FabricExecutionTransport transport;

    public FabricExecutionMetadataLoader(FabricExecutionTransport transport) {
        if (transport == null) {
            throw failure(SOURCE_CODE, "/transport", "传输层不能为空");
        }
        this.transport = transport;
    }

    public FabricExecutionMetadata loadExact(String minecraftVersion, String loaderVersion) {
        return loadExact(minecraftVersion, loaderVersion, false);
    }

    FabricExecutionMetadata loadExact(String minecraftVersion, String loaderVersion, boolean readOptionalClientSha256) {
        requireExactVersion(minecraftVersion, "/minecraftVersion");
        requireExactVersion(loaderVersion, "/loaderVersion");

        JsonNode manifest = parse(fetch(MANIFEST_URI, OfficialSourcePolicy.MOJANG_METADATA), "/manifest");
        JsonNode entry = selectVersion(manifest, minecraftVersion);
        URI versionUri = controlledUri(text(entry, "url", "/versions/url"), "/versions/url", OfficialSourcePolicy.MOJANG_METADATA);
        String versionSha1 = declaredDigest(entry, "sha1", "/versions/sha1", 40);
        byte[] versionBytes = fetch(versionUri, OfficialSourcePolicy.MOJANG_METADATA);
        if (!versionSha1.equals(digest("SHA-1", versionBytes))) {
            throw failure(DIGEST_CODE, "/versions/sha1", "版本 JSON 的 SHA-1 与 manifest 声明不一致");
        }
        MojangVersion version = parseMojangVersion(parse(versionBytes, "/version"), minecraftVersion,
                readOptionalClientSha256);

        URI fabricUri = URI.create("https://meta.fabricmc.net/v2/versions/loader/" + minecraftVersion + "/" + loaderVersion);
        byte[] fabricBytes = fetch(fabricUri, OfficialSourcePolicy.FABRIC_META);
        FabricProfile fabric = parseFabricProfile(parse(fabricBytes, "/fabricMeta"), minecraftVersion, loaderVersion, version.libraries());
        return new FabricExecutionMetadata(
                minecraftVersion, "release", version.releaseTime(), version.javaMajor(), loaderVersion, "stable", minecraftVersion,
                fabric.clientMain(), fabric.serverMain(), MANIFEST_URI, versionUri, fabricUri,
                version.clientArtifact(), version.serverArtifact(), fabric.compileLibraries(),
                digest("SHA-256", versionBytes), digest("SHA-256", fabricBytes), fabric.loaderUri());
    }

    /** 独立读取服务端声明，不解析或合并仅编译所需的 Mojang/Fabric 客户端库。 */
    ServerMetadata loadServerExact() {
        String minecraft = FabricMappingLock.MINECRAFT_VERSION;
        String loaderVersion = FabricMappingLock.LOADER_VERSION;
        JsonNode manifest = parse(fetch(MANIFEST_URI, OfficialSourcePolicy.MOJANG_METADATA), "/manifest");
        JsonNode entry = selectVersion(manifest, minecraft);
        URI versionUri = controlledUri(text(entry, "url", "/versions/url"), "/versions/url", OfficialSourcePolicy.MOJANG_METADATA);
        byte[] versionBytes = fetch(versionUri, OfficialSourcePolicy.MOJANG_METADATA);
        if (!declaredDigest(entry, "sha1", "/versions/sha1", 40).equals(digest("SHA-1", versionBytes))) {
            throw failure(DIGEST_CODE, "/versions/sha1", "版本 JSON 的 SHA-1 与 manifest 声明不一致");
        }
        JsonNode version = parse(versionBytes, "/version");
        validateMojangTarget(version, minecraft);
        JsonNode downloads = object(version, "downloads", "/downloads");
        var server = mojangArtifact(object(downloads, "server", "/downloads/server"), "/downloads/server", OfficialSourcePolicy.MOJANG_GAME);
        URI fabricUri = URI.create("https://meta.fabricmc.net/v2/versions/loader/" + minecraft + "/" + loaderVersion);
        byte[] fabricBytes = fetch(fabricUri, OfficialSourcePolicy.FABRIC_META);
        JsonNode fabric = parse(fabricBytes, "/fabricMeta");
        MavenCoordinate loader = stableCoordinate(fabric, "loader", LOADER_MODULE, loaderVersion);
        stableCoordinate(fabric, "intermediary", INTERMEDIARY_MODULE, minecraft);
        String launcherPath = "/fabricMeta/launcherMeta";
        JsonNode launcher = object(fabric, "launcherMeta", launcherPath);
        String serverMain = mainClass(object(launcher, "mainClass", launcherPath + "/mainClass"), "server", launcherPath + "/mainClass/server");
        JsonNode libraries = object(launcher, "libraries", launcherPath + "/libraries");
        Map<String, FabricExecutionMetadata.Library> common = serverLibraries(libraries, "common");
        Map<String, FabricExecutionMetadata.Library> onlyServer = serverLibraries(libraries, "server");
        for (var entrySet : common.entrySet()) {
            var overlapping = onlyServer.remove(entrySet.getKey());
            if (overlapping != null && !overlapping.equals(entrySet.getValue())) {
                throw failure(FORMAT_CODE, launcherPath + "/libraries/server", "公共库与服务端库声明冲突");
            }
        }
        return new ServerMetadata(MANIFEST_URI, versionUri, digest("SHA-256", versionBytes), fabricUri,
                digest("SHA-256", fabricBytes), server, loader.fabricJarUri(), serverMain,
                List.copyOf(common.values()), List.copyOf(onlyServer.values()));
    }

    private static Map<String, FabricExecutionMetadata.Library> serverLibraries(JsonNode libraries, String side) {
        String path = "/fabricMeta/launcherMeta/libraries/" + side;
        JsonNode entries = array(libraries, side, path);
        if (entries.size() >= FabricSourceFacts.MAX_ARTIFACT_COUNT) {
            throw failure(FORMAT_CODE, path, "运行库声明数量超过上限");
        }
        Map<String, FabricExecutionMetadata.Library> result = new TreeMap<>();
        for (JsonNode entry : entries) {
            MavenCoordinate coordinate = MavenCoordinate.parse(text(entry, "name", path + "/name"), path + "/name");
            URI repo = controlledUri(text(entry, "url", path + "/url"), path + "/url", OfficialSourcePolicy.FABRIC_MAVEN);
            if (!"/".equals(repo.getRawPath())) {
                throw failure(SOURCE_CODE, path + "/url", "Fabric 运行库来源必须是官方 Maven 根地址");
            }
            FabricArtifactDownloadRequest request;
            if ("server".equals(side) && !entry.has("size")) {
                request = new FabricArtifactDownloadRequest(coordinate.fabricJarUri(), 0,
                        declaredDigest(entry, "sha1", path + "/sha1", 40), declaredDigest(entry, "sha256", path + "/sha256", 64));
            } else {
                request = artifact(entry, coordinate.fabricJarUri(), path, true);
            }
            addLibrary(result, coordinate, request, path);
        }
        return result;
    }

    record ServerMetadata(URI manifestUri, URI versionUri, String versionSha256, URI fabricUri, String fabricSha256,
                          FabricArtifactDownloadRequest serverArtifact, URI loaderUri, String mainClass,
                          List<FabricExecutionMetadata.Library> common, List<FabricExecutionMetadata.Library> serverOnly) {
    }

    private static JsonNode selectVersion(JsonNode manifest, String minecraftVersion) {
        JsonNode selected = null;
        for (JsonNode candidate : array(manifest, "versions", "/versions")) {
            if (minecraftVersion.equals(text(candidate, "id", "/versions/id"))) {
                if (selected != null) {
                    throw failure(VERSION_CODE, "/versions", "精确版本出现重复记录");
                }
                selected = candidate;
            }
        }
        if (selected == null) {
            throw failure(VERSION_CODE, "/versions", "未找到精确 Minecraft 版本");
        }
        requireRelease(selected, "/versions/type");
        return selected;
    }

    private static MojangVersion parseMojangVersion(JsonNode root, String minecraftVersion,
            boolean readOptionalClientSha256) {
        String releaseTime = validateMojangTarget(root, minecraftVersion);
        JsonNode downloads = object(root, "downloads", "/downloads");
        String clientPath = "/downloads/client";
        JsonNode clientNode = object(downloads, "client", clientPath);
        var client = mojangArtifact(clientNode, clientPath, OfficialSourcePolicy.MOJANG_GAME,
                readOptionalClientSha256 && clientNode.has("sha256"));
        var server = mojangArtifact(object(downloads, "server", "/downloads/server"), "/downloads/server", OfficialSourcePolicy.MOJANG_GAME);
        return new MojangVersion(releaseTime, 21, client, server, parseMojangLibraries(root));
    }

    private static String validateMojangTarget(JsonNode root, String minecraftVersion) {
        if (!minecraftVersion.equals(text(root, "id", "/id"))) {
            throw failure(VERSION_CODE, "/id", "官方版本标识与请求不匹配");
        }
        requireRelease(root, "/type");
        String releaseTime = text(root, "releaseTime", "/releaseTime");
        try {
            OffsetDateTime.parse(releaseTime);
        } catch (DateTimeParseException exception) {
            throw failure(VERSION_CODE, "/releaseTime", "releaseTime 必须是 ISO 时间");
        }
        JsonNode javaVersion = object(root, "javaVersion", "/javaVersion");
        long javaMajor = integer(javaVersion, "majorVersion", "/javaVersion/majorVersion");
        if (javaMajor != 21) {
            throw failure(VERSION_CODE, "/javaVersion/majorVersion", "执行期必须使用 Java 21");
        }
        return releaseTime;
    }

    private static Map<String, FabricExecutionMetadata.Library> parseMojangLibraries(JsonNode root) {
        Map<String, FabricExecutionMetadata.Library> libraries = new TreeMap<>();
        for (JsonNode library : array(root, "libraries", "/libraries")) {
            String name = text(library, "name", "/libraries/name");
            if (library.has("rules")) {
                array(library, "rules", "/libraries/rules");
                continue;
            }
            if (name.chars().filter(character -> character == ':').count() == 3 || library.has("natives")) {
                continue;
            }
            MavenCoordinate coordinate = MavenCoordinate.parse(name, "/libraries/name");
            JsonNode downloads = object(library, "downloads", "/libraries/downloads");
            if (downloads.has("classifiers")) {
                continue;
            }
            String path = "/libraries/downloads/artifact";
            var artifact = mojangArtifact(object(downloads, "artifact", path), path, OfficialSourcePolicy.MOJANG_LIBRARIES);
            addLibrary(libraries, coordinate, artifact, path);
        }
        return libraries;
    }

    private static FabricProfile parseFabricProfile(
            JsonNode root, String minecraftVersion, String loaderVersion, Map<String, FabricExecutionMetadata.Library> libraries) {
        MavenCoordinate loader = stableCoordinate(root, "loader", LOADER_MODULE, loaderVersion);
        stableCoordinate(root, "intermediary", INTERMEDIARY_MODULE, minecraftVersion);
        String launcherPath = "/fabricMeta/launcherMeta";
        JsonNode launcher = object(root, "launcherMeta", launcherPath);
        JsonNode mainClass = object(launcher, "mainClass", launcherPath + "/mainClass");
        String clientMain = mainClass(mainClass, "client", launcherPath + "/mainClass/client");
        String serverMain = mainClass(mainClass, "server", launcherPath + "/mainClass/server");
        JsonNode launcherLibraries = object(launcher, "libraries", launcherPath + "/libraries");
        String commonPath = launcherPath + "/libraries/common";
        for (JsonNode library : array(launcherLibraries, "common", commonPath)) {
            MavenCoordinate coordinate = MavenCoordinate.parse(text(library, "name", commonPath + "/name"), commonPath + "/name");
            URI repo = controlledUri(text(library, "url", commonPath + "/url"), commonPath + "/url", OfficialSourcePolicy.FABRIC_MAVEN);
            if (!"/".equals(repo.getRawPath())) {
                throw failure(SOURCE_CODE, commonPath + "/url", "Fabric 公共库来源必须是官方 Maven 根地址");
            }
            var request = artifact(library, coordinate.fabricJarUri(), commonPath, true);
            addLibrary(libraries, coordinate, request, commonPath);
        }
        return new FabricProfile(clientMain, serverMain, loader.fabricJarUri(), List.copyOf(libraries.values()));
    }

    private static MavenCoordinate stableCoordinate(JsonNode root, String field, String module, String version) {
        String path = "/fabricMeta/" + field;
        JsonNode item = object(root, field, path);
        if (!version.equals(text(item, "version", path + "/version")) || !bool(item, "stable", path + "/stable")) {
            throw failure(VERSION_CODE, path, "Fabric 版本未绑定精确 stable 目标");
        }
        String coordinate = text(item, "maven", path + "/maven");
        if (!(module + ":" + version).equals(coordinate)) {
            throw failure(VERSION_CODE, path + "/maven", "Fabric 坐标与请求不匹配");
        }
        return MavenCoordinate.parse(coordinate, path + "/maven");
    }

    private static void addLibrary(
            Map<String, FabricExecutionMetadata.Library> libraries,
            MavenCoordinate coordinate, FabricArtifactDownloadRequest request, String path) {
        String module = coordinate.module();
        if (LOADER_MODULE.equals(module) || INTERMEDIARY_MODULE.equals(module)) {
            throw failure(FORMAT_CODE, path, "Loader 和 Intermediary 不能作为通用库声明");
        }
        var library = new FabricExecutionMetadata.Library(coordinate.value(), request);
        var existing = libraries.putIfAbsent(module, library);
        if (existing != null && !existing.equals(library)) {
            throw failure(FORMAT_CODE, path, "编译库的坐标或构件声明冲突");
        }
    }

    private byte[] fetch(URI initial, Set<String> hosts) {
        URI current = initial;
        Set<URI> visited = new HashSet<>();
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            if (!visited.add(current)) {
                throw failure(SOURCE_CODE, "/redirect", "检测到重定向循环");
            }
            FabricTransportResponse response = transport.execute(current, MAX_METADATA_RESPONSE_BYTES);
            if (response == null) {
                throw failure(SOURCE_CODE, "/response", "传输层响应不能为空");
            }
            int status = response.statusCode();
            if (OfficialSourcePolicy.isRedirect(status)) {
                URI location = response.redirectLocation();
                if (location == null) {
                    throw failure(SOURCE_CODE, "/redirect", "redirect 缺少目标地址");
                }
                URI next = current.resolve(location);
                if (!OfficialSourcePolicy.allows(next, hosts)) {
                    throw failure(SOURCE_CODE, "/redirect", "redirect 越出该元数据的受控官方 HTTPS 来源");
                }
                current = next;
                continue;
            }
            if (status != 200) {
                throw failure(SOURCE_CODE, "/status", "官方来源未返回完整成功响应");
            }
            return responseBytes(response);
        }
        throw failure(SOURCE_CODE, "/redirect", "redirect 次数超过限制");
    }

    private static byte[] responseBytes(FabricTransportResponse response) {
        long length = response.declaredLength();
        if (length > MAX_METADATA_RESPONSE_BYTES) {
            throw failure(SOURCE_CODE, "/response", "官方响应超过大小上限");
        }
        byte[] bytes = response.bytes();
        if (bytes.length > MAX_METADATA_RESPONSE_BYTES) {
            throw failure(SOURCE_CODE, "/response", "官方响应超过大小上限");
        }
        if (length < -1 || (length >= 0 && length != bytes.length)) {
            throw failure(SOURCE_CODE, "/response", "官方响应长度与声明不一致");
        }
        return bytes;
    }

    private static FabricArtifactDownloadRequest mojangArtifact(JsonNode node, String path, Set<String> hosts) {
        return mojangArtifact(node, path, hosts, false);
    }

    private static FabricArtifactDownloadRequest mojangArtifact(JsonNode node, String path, Set<String> hosts,
            boolean requireSha256) {
        URI uri = controlledUri(text(node, "url", path + "/url"), path + "/url", hosts);
        return artifact(node, uri, path, requireSha256);
    }

    private static FabricArtifactDownloadRequest artifact(JsonNode node, URI uri, String path, boolean requireSha256) {
        long size = integer(node, "size", path + "/size");
        if (size <= 0) {
            throw failure(VERSION_CODE, path + "/size", "构件大小必须为正数");
        }
        return new FabricArtifactDownloadRequest(uri, size,
                declaredDigest(node, "sha1", path + "/sha1", 40),
                requireSha256 ? declaredDigest(node, "sha256", path + "/sha256", 64) : null);
    }

    private static String digest(String algorithm, byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new FabricExecutionException(DIGEST_CODE, "/digest", "运行时不支持摘要算法", exception);
        }
    }

    private static String declaredDigest(JsonNode node, String field, String path, int size) {
        String value = text(node, field, path);
        if (value.length() != size || !value.matches("[0-9a-fA-F]+")) {
            throw failure(FORMAT_CODE, path, "构件或元数据的摘要格式非法");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static JsonNode parse(byte[] bytes, String path) {
        JsonNode root;
        try {
            root = MAPPER.readTree(bytes);
        } catch (IOException | RuntimeException exception) {
            throw failure(FORMAT_CODE, path, "响应 JSON 无法解析");
        }
        if (root == null || !root.isObject()) {
            throw failure(FORMAT_CODE, path, "响应 JSON 必须是对象");
        }
        return root;
    }

    private static JsonNode object(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isObject()) {
            throw failure(FORMAT_CODE, path, "字段必须是对象");
        }
        return value;
    }

    private static JsonNode array(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isArray()) {
            throw failure(FORMAT_CODE, path, "字段必须是数组");
        }
        return value;
    }

    private static String text(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw failure(FORMAT_CODE, path, "字段必须是非空字符串");
        }
        return value.textValue();
    }

    private static long integer(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw failure(FORMAT_CODE, path, "字段必须是可表示的整数");
        }
        return value.longValue();
    }

    private static boolean bool(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isBoolean()) {
            throw failure(FORMAT_CODE, path, "字段必须是布尔值");
        }
        return value.booleanValue();
    }

    private static URI controlledUri(String value, String path, Set<String> hosts) {
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException exception) {
            throw failure(SOURCE_CODE, path, "来源 URL 格式非法");
        }
        if (!OfficialSourcePolicy.allows(uri, hosts)) {
            throw failure(SOURCE_CODE, path, "来源必须是受控官方 HTTPS 地址");
        }
        return uri;
    }

    private static void requireExactVersion(String value, String path) {
        if (!isExactVersion(value)) {
            throw failure(VERSION_CODE, path, "执行期必须使用精确数字版本，不得使用 latest");
        }
    }

    private static boolean isExactVersion(String value) {
        if (value == null || value.length() < 3 || value.length() > 20) {
            return false;
        }
        List<String> parts = PathSyntax.splitLiteral(value, '.');
        return parts.size() >= 2 && parts.size() <= 3 && parts.stream().allMatch(part -> !part.isEmpty()
                && part.length() <= 6 && part.chars().allMatch(character -> PathSyntax.isAsciiDigit((char) character)));
    }

    private static void requireRelease(JsonNode parent, String path) {
        if (!"release".equals(text(parent, "type", path))) {
            throw failure(VERSION_CODE, path, "官方版本不是 release");
        }
    }

    private static String mainClass(JsonNode parent, String field, String path) {
        String value = text(parent, field, path);
        if (value.length() > 256 || !MAIN_CLASS.matcher(value).matches()) {
            throw failure(FORMAT_CODE, path, "入口必须是完整 Java 类名");
        }
        return value;
    }

    private static FabricExecutionException failure(String code, String path, String message) {
        return new FabricExecutionException(code, path, message);
    }

    private record MojangVersion(
            String releaseTime, int javaMajor,
            FabricArtifactDownloadRequest clientArtifact, FabricArtifactDownloadRequest serverArtifact,
            Map<String, FabricExecutionMetadata.Library> libraries) {
    }

    private record FabricProfile(String clientMain, String serverMain, URI loaderUri,
                                 List<FabricExecutionMetadata.Library> compileLibraries) {
    }

    private record MavenCoordinate(String group, String artifact, String version) {
        private static MavenCoordinate parse(String value, String path) {
            List<String> parts = PathSyntax.splitLiteral(value, ':');
            if (parts.size() != 3 || !isGroup(parts.get(0)) || !isMavenPart(parts.get(1)) || !isMavenPart(parts.get(2))
                    || "latest".equalsIgnoreCase(parts.get(2)) || "release".equalsIgnoreCase(parts.get(2))
                    || parts.get(2).toUpperCase(Locale.ROOT).endsWith("-SNAPSHOT")) {
                throw failure(FORMAT_CODE, path, "Maven 坐标必须是无 classifier 的精确 GAV");
            }
            return new MavenCoordinate(parts.get(0), parts.get(1), parts.get(2));
        }

        private static boolean isGroup(String group) {
            return group.length() <= 256 && PathSyntax.splitLiteral(group, '.').stream()
                    .allMatch(part -> isCoordinatePart(part, false));
        }

        private static boolean isMavenPart(String part) {
            return part.length() <= 128 && isCoordinatePart(part, true);
        }

        private static boolean isCoordinatePart(String part, boolean allowDotAndPlus) {
            if (part.isEmpty() || !(PathSyntax.isAsciiAlphanumeric(part.charAt(0)) || part.charAt(0) == '_')) {
                return false;
            }
            for (int index = 1; index < part.length(); index++) {
                char value = part.charAt(index);
                if (!(PathSyntax.isAsciiAlphanumeric(value) || value == '_' || value == '-'
                        || (allowDotAndPlus && (value == '.' || value == '+')))) {
                    return false;
                }
            }
            return true;
        }

        private String module() {
            return group + ":" + artifact;
        }

        private String value() {
            return module() + ":" + version;
        }

        private URI fabricJarUri() {
            return MAVEN_ROOT.resolve(group.replace('.', '/') + "/" + artifact + "/" + version + "/" + artifact + "-" + version + ".jar");
        }
    }
}
