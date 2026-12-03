package cn.allinmc.loom.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 映射 Provider 声明的不可变候选，不执行评分或摘要验证。 */
public record MappingCandidate(
        MappingSelection selection,
        String sourceUri,
        ProvenanceRecord provenance,
        List<String> capabilities,
        List<MappingTransformationStep> transformationPath,
        int declaredPriority) {
    public MappingCandidate {
        Objects.requireNonNull(selection, "selection");
        sourceUri = required(sourceUri, "sourceUri");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(capabilities, "capabilities");
        capabilities = sortedCapabilities(capabilities);
        Objects.requireNonNull(transformationPath, "transformationPath");
        transformationPath = List.copyOf(transformationPath);
    }

    private static List<String> sortedCapabilities(List<String> values) {
        List<String> sorted = new ArrayList<>(values.size());
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw new MappingException(MappingErrorCode.REQUEST_INVALID, "capabilities", "能力名称不能为空");
            }
            sorted.add(value);
        }
        sorted.sort(String::compareTo);
        return List.copyOf(sorted);
    }

    private static String required(String value, String fieldPath) {
        if (value == null || value.isBlank()) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, fieldPath, "字段不能为空");
        }
        return value;
    }
}
