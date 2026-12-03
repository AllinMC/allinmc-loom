package cn.allinmc.loom.model;

/** 只描述映射转换路径、不执行转换的不可变步骤。 */
public record MappingTransformationStep(
        String stepId,
        String fromNamespace,
        String toNamespace,
        String toolId,
        String toolVersion) {
    public MappingTransformationStep {
        stepId = required(stepId, "stepId");
        fromNamespace = namespace(fromNamespace, "fromNamespace");
        toNamespace = namespace(toNamespace, "toNamespace");
        toolId = required(toolId, "toolId");
        toolVersion = required(toolVersion, "toolVersion");
    }

    private static String required(String value, String fieldPath) {
        if (value == null || value.isBlank()) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, fieldPath, "字段不能为空");
        }
        return value;
    }

    private static String namespace(String value, String fieldPath) {
        value = required(value, fieldPath);
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, fieldPath, "命名空间格式非法");
        }
        return value;
    }
}
