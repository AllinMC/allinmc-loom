package cn.allinmc.loom.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 映射 Provider 对请求支持性的稳定说明，不包含评分。 */
public record MappingSupportResult(boolean supported, String reason, List<String> missingCapabilities) {
    public MappingSupportResult {
        if (reason == null || reason.isBlank()) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "reason", "支持性原因不能为空");
        }
        Objects.requireNonNull(missingCapabilities, "missingCapabilities");
        missingCapabilities = sortedValues(missingCapabilities);
    }

    private static List<String> sortedValues(List<String> values) {
        List<String> sorted = new ArrayList<>(values.size());
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw new MappingException(MappingErrorCode.REQUEST_INVALID, "missingCapabilities", "能力名称不能为空");
            }
            sorted.add(value);
        }
        sorted.sort(String::compareTo);
        return List.copyOf(sorted);
    }
}
