package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** 由命名空间事实驱动的结构化 Fabric 重映射请求。 */
public record FabricRemapRequest(
        String inputDigest,
        FabricMappingFacts mappingFacts,
        RemapDecision decision,
        FabricNamespaceFacts namespaceFacts,
        ToolIdentity toolIdentity,
        Map<String, String> options) {
    public FabricRemapRequest(
            String inputDigest,
            FabricMappingFacts mappingFacts,
            RemapDecision decision,
            FabricNamespaceFacts namespaceFacts) {
        this(inputDigest, mappingFacts, decision, namespaceFacts, null, Map.of());
    }

    public FabricRemapRequest {
        inputDigest = FabricModelSupport.hexDigest(inputDigest, "inputDigest");
        if (mappingFacts == null) {
            throw new IllegalArgumentException("mappingFacts 不能为空");
        }
        if (decision == null) {
            throw new IllegalArgumentException("decision 不能为空");
        }
        if (namespaceFacts == null) {
            throw new IllegalArgumentException("namespaceFacts 不能为空");
        }
        if (options == null || options.entrySet().stream().anyMatch(entry -> entry.getKey() == null
                || entry.getKey().isBlank() || entry.getValue() == null)) {
            throw new IllegalArgumentException("options 必须只包含非空键和非空值");
        }
        options = Collections.unmodifiableMap(new TreeMap<>(options));
    }

    public static FabricRemapRequest from(
            String inputDigest,
            FabricMappingFacts mappingFacts,
            RemapDecision decision,
            FabricNamespaceFacts namespaceFacts) {
        return new FabricRemapRequest(inputDigest, mappingFacts, decision, namespaceFacts);
    }

    public CanonicalIdentity canonicalIdentity() {
        return CanonicalIdentity.of("input=" + inputDigest + ";mapping=" + mappingFacts.canonicalProjection()
                + ";decision=" + decision + ";namespace=" + namespaceFacts.canonicalProjection() + ";tool="
                + FabricModelSupport.value(toolIdentity == null ? null : toolIdentity.canonicalProjection())
                + ";options=" + options);
    }

    public FabricRemapRequest withNamespaceFacts(FabricNamespaceFacts facts) {
        return new FabricRemapRequest(inputDigest, mappingFacts, decision, facts, toolIdentity, options);
    }
}
