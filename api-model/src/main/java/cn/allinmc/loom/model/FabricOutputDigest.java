package cn.allinmc.loom.model;

/** 编译或重映射输出的命名空间、长度和 SHA-256。 */
public record FabricOutputDigest(String namespace, String sha256, long size) {
    public FabricOutputDigest {
        namespace = FabricModelSupport.namespace(namespace, "namespace");
        sha256 = FabricModelSupport.hexDigest(sha256, "sha256");
        if (size < 0) {
            throw new IllegalArgumentException("size 不能为负数");
        }
    }

    public String canonicalProjection() {
        return "namespace=" + namespace + ",sha256=" + sha256 + ",size=" + size;
    }
}
