package cn.allinmc.loom.engine;

import java.net.URI;
import java.util.List;
import java.util.regex.Pattern;

/** 正式 Fabric 单目标映射锁；来源与命名空间不能由调用方替换。 */
public record FabricMappingLock(long archiveLength, String archiveSha256, String mappingSha256) {
    static final int SCHEMA_VERSION = 2;
    static final String MINECRAFT_VERSION = "1.21.11";
    static final String LOADER_VERSION = "0.20.1";
    static final String COORDINATE = "net.fabricmc:intermediary:" + MINECRAFT_VERSION;
    static final URI META_URI = URI.create("https://meta.fabricmc.net/v2/versions/intermediary/" + MINECRAFT_VERSION);
    static final URI ARCHIVE_URI = URI.create("https://maven.fabricmc.net/net/fabricmc/intermediary/"
            + MINECRAFT_VERSION + "/intermediary-" + MINECRAFT_VERSION + "-v2.jar");
    static final URI SIDECAR_URI = URI.create(ARCHIVE_URI + ".sha256");
    static final String ARCHIVE_ENTRY = "mappings/mappings.tiny";
    static final String FORMAT = "tiny-v2";
    static final String SOURCE_NAMESPACE = "official";
    static final String TARGET_NAMESPACE = "intermediary";
    static final List<String> TRANSFORMATION_PATH = List.of(SOURCE_NAMESPACE, TARGET_NAMESPACE);
    static final int MAX_ARCHIVE_BYTES = 16 * 1024 * 1024;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    public FabricMappingLock {
        if (archiveLength <= 0 || archiveLength > MAX_ARCHIVE_BYTES) {
            throw invalid("/archiveLength", "映射归档长度超出允许范围");
        }
        requireSha256(archiveSha256, "/archiveSha256");
        requireSha256(mappingSha256, "/mappingSha256");
    }

    public String coordinate() {
        return COORDINATE;
    }

    public URI archiveUri() {
        return ARCHIVE_URI;
    }

    public URI sidecarUri() {
        return SIDECAR_URI;
    }

    static FabricExecutionException invalid(String field, String message) {
        return new FabricExecutionException("AICL-FABRIC-MAPPING-LOCK", field, message);
    }

    private static void requireSha256(String value, String field) {
        if (value == null || !SHA256.matcher(value).matches()) {
            throw invalid(field, "映射锁摘要必须为小写 SHA-256 十六进制值");
        }
    }
}
