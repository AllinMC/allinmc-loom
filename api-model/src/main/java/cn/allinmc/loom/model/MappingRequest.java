package cn.allinmc.loom.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 映射 Provider SPI 使用的不可变请求。 */
public record MappingRequest(
        LoomTarget target,
        String sourceNamespace,
        String targetNamespace,
        List<String> allowedProviderIds,
        MappingSelection lockedSelection,
        List<String> requiredCapabilities,
        Map<String, String> options) {
    public MappingRequest {
        if (target == null) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "target", "字段不能为空");
        }
        sourceNamespace = namespace(sourceNamespace, "sourceNamespace");
        targetNamespace = namespace(targetNamespace, "targetNamespace");
        if (allowedProviderIds == null) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "allowedProviderIds", "集合不能为空");
        }
        allowedProviderIds = sortedValues(allowedProviderIds, "allowedProviderIds");
        if (requiredCapabilities == null) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "requiredCapabilities", "集合不能为空");
        }
        requiredCapabilities = sortedValues(requiredCapabilities, "requiredCapabilities");
        if (options == null) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "options", "集合不能为空");
        }
        TreeMap<String, String> sortedOptions = new TreeMap<>();
        options.forEach((key, value) -> {
            if (key == null || key.isBlank()) {
                throw new MappingException(MappingErrorCode.REQUEST_INVALID, "options", "选项键不能为空");
            }
            if (value == null) {
                throw new MappingException(MappingErrorCode.REQUEST_INVALID, "options." + key, "选项值不能为空");
            }
            sortedOptions.put(key, value);
        });
        options = Collections.unmodifiableMap(sortedOptions);
    }

    private static String namespace(String value, String fieldPath) {
        if (value == null || value.isBlank()) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, fieldPath, "字段不能为空");
        }
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, fieldPath, "命名空间格式非法");
        }
        return value;
    }

    private static List<String> sortedValues(List<String> values, String fieldPath) {
        List<String> sorted = new ArrayList<>(values.size());
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw new MappingException(MappingErrorCode.REQUEST_INVALID, fieldPath, "集合元素不能为空");
            }
            sorted.add(value);
        }
        sorted.sort(String::compareTo);
        return List.copyOf(sorted);
    }
}
