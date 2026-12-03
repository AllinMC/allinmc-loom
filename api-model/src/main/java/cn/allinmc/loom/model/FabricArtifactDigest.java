package cn.allinmc.loom.model;

/** 参与 Fabric 编译的构件逻辑身份、长度和 SHA-256。 */
public record FabricArtifactDigest(String logicalName, String sha256, long size) {
    public FabricArtifactDigest(String logicalName, String sha256) {
        this(logicalName, sha256, -1L);
    }

    public FabricArtifactDigest(String logicalName, long size, String sha256) {
        this(logicalName, sha256, size);
    }

    public FabricArtifactDigest {
        logicalName = FabricModelSupport.required(logicalName, "logicalName");
        sha256 = FabricModelSupport.hexDigest(sha256, "sha256");
        if (size < -1) {
            throw new IllegalArgumentException("size 不能小于 -1");
        }
    }

    public String canonicalProjection() {
        return logicalName + "[sha256=" + sha256 + ",size=" + size + "]";
    }
}
