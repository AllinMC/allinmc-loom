package cn.allinmc.loom.engine;

import java.net.URI;
import java.util.Locale;

/** Fabric 构件下载请求的不可变值。 */
public record FabricArtifactDownloadRequest(
        URI uri,
        long expectedLength,
        String expectedSha1,
        String expectedSha256) {
    public FabricArtifactDownloadRequest {
        if (uri == null) {
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-SOURCE", "uri", "构件来源不能为空");
        }
        if (expectedLength < 0) {
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-LENGTH", "expectedLength", "声明长度不能为负数");
        }
        expectedSha1 = normalize(expectedSha1, 40, "expectedSha1");
        expectedSha256 = normalize(expectedSha256, 64, "expectedSha256");
    }

    private static String normalize(String value, int length, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.toLowerCase(Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{" + length + "}")) {
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-DIGEST", field, field + " 必须是十六进制摘要");
        }
        return normalized;
    }
}
