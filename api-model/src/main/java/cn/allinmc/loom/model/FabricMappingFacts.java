package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.List;

/** 已验证的 Fabric 映射来源、命名空间和内容事实。 */
public record FabricMappingFacts(
        String provider,
        String version,
        String sourceNamespace,
        String targetNamespace,
        String mappingSha256,
        List<String> transformationFacts) {
    public FabricMappingFacts(
            String provider, String version, String sourceNamespace, String targetNamespace, String mappingSha256) {
        this(provider, version, sourceNamespace, targetNamespace, mappingSha256, List.of());
    }

    public FabricMappingFacts {
        provider = FabricModelSupport.required(provider, "provider");
        version = FabricModelSupport.required(version, "version");
        sourceNamespace = FabricModelSupport.namespace(sourceNamespace, "sourceNamespace");
        targetNamespace = FabricModelSupport.namespace(targetNamespace, "targetNamespace");
        mappingSha256 = FabricModelSupport.hexDigest(mappingSha256, "mappingSha256");
        if (transformationFacts == null || transformationFacts.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("transformationFacts 必须只包含非空事实");
        }
        transformationFacts = Collections.unmodifiableList(List.copyOf(transformationFacts));
    }

    public String canonicalProjection() {
        return "provider=" + provider + ",version=" + version + ",source=" + sourceNamespace + ",target="
                + targetNamespace + ",sha256=" + mappingSha256 + ",transformations=" + transformationFacts;
    }
}
