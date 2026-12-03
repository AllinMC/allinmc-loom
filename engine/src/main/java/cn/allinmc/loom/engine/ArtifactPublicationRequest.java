package cn.allinmc.loom.engine;

import java.nio.file.Path;

public record ArtifactPublicationRequest(
        Path storageRoot,
        String invocationId,
        String targetToken,
        String expectedDigest,
        Mode mode,
        Limits limits) {

    public ArtifactPublicationRequest {
        if (storageRoot == null) {
            throw ArtifactPublicationException.of(
                    ArtifactPublicationException.PATH_CODE, "storageRoot", "存储根路径不能为空");
        }
        ArtifactPathRules.validateTokenForPublication(invocationId, "invocationId");
        ArtifactPathRules.validateTokenForPublication(targetToken, "targetToken");
        if (expectedDigest != null) {
            ArtifactPathRules.validateDigestForPublication(expectedDigest, "expectedDigest");
            expectedDigest = expectedDigest.toLowerCase(java.util.Locale.ROOT);
        }
        if (mode == null) {
            throw ArtifactPublicationException.of(
                    ArtifactPublicationException.PATH_CODE, "mode", "发布模式不能为空");
        }
        if (limits == null) {
            throw ArtifactPublicationException.of(
                    ArtifactPublicationException.PATH_CODE, "limits", "发布限制不能为空");
        }
    }

    public enum Mode {
        AUTO,
        SHARED,
        PRIVATE
    }

    public record Limits(long maxBytes, int maxEntries, int maxEntryNameLength) {
        public Limits {
            if (maxBytes <= 0) {
                throw ArtifactPublicationException.of(
                        ArtifactPublicationException.FORMAT_CODE,
                        "limits.maxBytes",
                        "必须是正整数");
            }
            if (maxEntries <= 0) {
                throw ArtifactPublicationException.of(
                        ArtifactPublicationException.FORMAT_CODE,
                        "limits.maxEntries",
                        "必须是正整数");
            }
            if (maxEntryNameLength <= 0) {
                throw ArtifactPublicationException.of(
                        ArtifactPublicationException.FORMAT_CODE,
                        "limits.maxEntryNameLength",
                        "必须是正整数");
            }
        }
    }
}
