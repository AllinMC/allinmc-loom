package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.path.PathSyntax;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 窄 Fabric 目标中，已验证的编译输入及其来源事实。 */
public record FabricSourceFacts(
        int schema,
        String minecraftVersion,
        String loaderVersion,
        String manifestSource,
        MetadataDocument versionMetadata,
        MetadataDocument fabricMetadata,
        String mappingCoordinate,
        String mappingSha256,
        String loaderChecksumSource,
        ServerArtifact server,
        List<ClasspathArtifact> artifacts) {
    static final String MINECRAFT = FabricMappingLock.MINECRAFT_VERSION;
    static final String LOADER = FabricMappingLock.LOADER_VERSION;
    static final String CLIENT_COORDINATE = "com.mojang:minecraft:" + MINECRAFT + ":client";
    static final String LOADER_COORDINATE = "net.fabricmc:fabric-loader:" + LOADER;
    static final long MAX_ARTIFACT_BYTES = 64L * 1024L * 1024L;
    static final long MAX_CLASSPATH_BYTES = 256L * 1024L * 1024L;
    static final int MAX_ARTIFACT_COUNT = 128;
    static final int MAX_FACTS_BYTES = 256 * 1024;
    private static final Set<String> OFFICIAL_HOSTS = Set.of(
            "piston-meta.mojang.com", "launchermeta.mojang.com", "piston-data.mojang.com",
            "resources.download.minecraft.net", "libraries.minecraft.net", "meta.fabricmc.net", "maven.fabricmc.net");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
            .build();

    public FabricSourceFacts {
        if (schema != 1 || !MINECRAFT.equals(minecraftVersion) || !LOADER.equals(loaderVersion)
                || !FabricMappingLock.COORDINATE.equals(mappingCoordinate)) {
            throw invalid("target", "事实必须绑定精确 Fabric 目标和 Intermediary 坐标");
        }
        requireSource(manifestSource);
        requireSource(loaderChecksumSource);
        requireDigest(mappingSha256, 64);
        if (versionMetadata == null || fabricMetadata == null || server == null
                || artifacts == null || artifacts.size() < 2 || artifacts.size() > MAX_ARTIFACT_COUNT) {
            throw invalid("sources", "缺少元数据、服务器声明或 classpath 构件集合不合法");
        }
        artifacts = List.copyOf(artifacts);
        validateClasspath(artifacts);
        if (!loaderChecksumSource.equals(artifacts.get(1).source() + ".sha256")) {
            throw invalid("loaderChecksumSource", "Loader 旁车必须与构件地址对应");
        }
    }

    private static void validateClasspath(List<ClasspathArtifact> artifacts) {
        if (!CLIENT_COORDINATE.equals(artifacts.get(0).coordinate())
                || !LOADER_COORDINATE.equals(artifacts.get(1).coordinate())) {
            throw invalid("artifacts", "classpath 必须以官方 client 和 Loader 开头");
        }
        Set<String> coordinates = new HashSet<>();
        long total = 0;
        for (int index = 0; index < artifacts.size(); index++) {
            ClasspathArtifact artifact = artifacts.get(index);
            total += artifact.length();
            if (!artifact.fileName().equals(fileName(index)) || !coordinates.add(artifact.coordinate())
                    || total > MAX_CLASSPATH_BYTES
                    || (index > 2 && artifacts.get(index - 1).coordinate().compareTo(artifact.coordinate()) >= 0)) {
                throw invalid("artifacts", "classpath 文件名、坐标、顺序或总大小不合法");
            }
        }
    }

    /** 对不含 identity 字段的规范 JSON 计算 SHA-256。 */
    public String identity() {
        try {
            return ChecksumVerifier.sha256(JSON.writeValueAsBytes(this));
        } catch (IOException exception) {
            throw invalid("identity", "无法编码源码准备事实", exception);
        }
    }

    static byte[] encode(FabricSourceFacts facts) throws IOException {
        ObjectNode body = JSON.valueToTree(facts);
        body.put("identity", facts.identity());
        byte[] bytes = JSON.writeValueAsBytes(body);
        if (bytes.length > MAX_FACTS_BYTES) {
            throw invalid("sources.json", "源码事实超过大小上限");
        }
        return bytes;
    }

    static FabricSourceFacts decode(byte[] bytes) throws IOException {
        if (!(JSON.readTree(bytes) instanceof ObjectNode body)) {
            throw invalid("sources.json", "源码事实必须是 JSON 对象");
        }
        body.remove("identity");
        FabricSourceFacts facts = JSON.treeToValue(body, FabricSourceFacts.class);
        if (!Arrays.equals(bytes, encode(facts))) {
            throw invalid("sources.json", "源码事实不是规范 JSON 或 identity 不一致");
        }
        return facts;
    }

    static String fileName(int index) {
        return String.format(Locale.ROOT, "%03d.jar", index);
    }

    private static void requireSource(String source) {
        if (source == null || source.length() > 2048) {
            throw invalid("source", "事实的来源必须是有长度上限的官方 HTTPS 地址");
        }
        URI uri;
        try {
            uri = URI.create(source);
        } catch (IllegalArgumentException exception) {
            throw invalid("source", "事实的来源不是合法 URI", exception);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || !OFFICIAL_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT)) || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw invalid("source", "事实的来源必须是官方 HTTPS 地址");
        }
    }

    private static void requireDigest(String digest, int length) {
        if (digest == null || !digest.matches("[0-9a-f]{" + length + "}")) {
            throw invalid("digest", "事实的摘要不是小写十六进制");
        }
    }

    private static FabricExecutionException invalid(String path, String message) {
        return invalid(path, message, null);
    }

    private static FabricExecutionException invalid(String path, String message, Throwable cause) {
        return new FabricExecutionException("AICL-FABRIC-SOURCE-FACTS", path, message, cause);
    }

    /** 精确版本元数据的地址和实际 SHA-256。 */
    public record MetadataDocument(String source, String sha256) {
        public MetadataDocument {
            requireSource(source);
            requireDigest(sha256, 64);
        }
    }

    /** 服务器构件只记录官方声明，不下载、不参与编译。 */
    public record ServerArtifact(String source, String sha1, long length) {
        public ServerArtifact {
            requireSource(source);
            requireDigest(sha1, 40);
            if (length <= 0) {
                throw invalid("server.length", "服务器声明长度必须为正数");
            }
        }
    }

    private static boolean isClasspathFileName(String value) {
        return value != null && value.length() == 7 && value.endsWith(".jar")
                && PathSyntax.isAsciiDigit(value.charAt(0)) && PathSyntax.isAsciiDigit(value.charAt(1))
                && PathSyntax.isAsciiDigit(value.charAt(2));
    }

    /** 编译 classpath 中的实际普通 JAR 与可复验内容事实。 */
    public record ClasspathArtifact(String fileName, String coordinate, String source, String sha256, long length) {
        public ClasspathArtifact {
            if (!isClasspathFileName(fileName)
                    || coordinate == null || !coordinate.matches("[A-Za-z0-9._+:-]{1,256}")
                    || length <= 0 || length > MAX_ARTIFACT_BYTES) {
                throw invalid("artifacts", "构件文件名、坐标或长度不合法");
            }
            requireSource(source);
            requireDigest(sha256, 64);
        }
    }
}
