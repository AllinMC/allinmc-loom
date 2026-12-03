package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.ProvenanceRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** 生成不含摘要、机器路径和随机标识的稳定映射解析 JSON 字节。 */
public final class MappingResolutionSerializer {
    private MappingResolutionSerializer() {
        // 仅提供无状态序列化方法。
    }

    public static byte[] canonicalBytes(MappingResolution resolution) {
        try {
            return mapper().writeValueAsString(toMap(resolution)).getBytes(StandardCharsets.UTF_8);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法序列化映射解析记录", exception);
        }
    }

    private static ObjectMapper mapper() {
        return new ObjectMapper();
    }

    private static Map<String, Object> toMap(MappingResolution resolution) {
        MappingCandidate candidate = resolution.candidate();
        MappingSelection selection = candidate.selection();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("providerId", selection.providerId());
        result.put("mappingVersion", selection.mappingVersion());
        result.put("sourceNamespace", selection.sourceNamespace());
        result.put("targetNamespace", selection.targetNamespace());
        result.put("contentSha256", selection.contentSha256());
        result.put("sourceUri", candidate.sourceUri());
        result.put("provenance", provenance(candidate.provenance()));
        result.put("capabilities", candidate.capabilities().stream().sorted().toList());
        result.put("transformationPath", resolution.transformationPath().stream().map(MappingResolutionSerializer::step).toList());
        return result;
    }

    private static Map<String, Object> provenance(ProvenanceRecord provenance) {
        return MappingCanonicalProvenance.fields(provenance);
    }

    private static Map<String, Object> step(MappingTransformationStep step) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("stepId", step.stepId());
        result.put("fromNamespace", step.fromNamespace());
        result.put("toNamespace", step.toNamespace());
        result.put("toolId", step.toolId());
        result.put("toolVersion", step.toolVersion());
        return result;
    }
}
