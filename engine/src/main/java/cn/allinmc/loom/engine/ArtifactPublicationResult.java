package cn.allinmc.loom.engine;

import java.util.Objects;
import java.util.regex.Pattern;

public record ArtifactPublicationResult(
        StorageKind storageKind,
        String relativePath,
        long length,
        String artifactDigest) {
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    public ArtifactPublicationResult {
        Objects.requireNonNull(storageKind, "storageKind");
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("relativePath 不能为空");
        }
        if (length < 0) {
            throw new IllegalArgumentException("length 不能为负数");
        }
        if (artifactDigest == null || !SHA256.matcher(artifactDigest).matches()) {
            throw new IllegalArgumentException("artifactDigest 必须是 64 位小写 SHA-256");
        }
    }

    public String sha256() {
        return artifactDigest;
    }

    public long size() {
        return length;
    }

    public enum StorageKind {
        SHARED,
        PRIVATE
    }
}
