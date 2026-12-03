package cn.allinmc.loom.model;


/** 锁定映射身份的不可变值对象，不负责验证摘要。 */
public record MappingSelection(
        String providerId,
        String mappingVersion,
        String sourceNamespace,
        String targetNamespace,
        String contentSha256) {
    public MappingSelection {
        providerId = required(providerId, "providerId");
        mappingVersion = required(mappingVersion, "mappingVersion");
        sourceNamespace = namespace(sourceNamespace, "sourceNamespace");
        targetNamespace = namespace(targetNamespace, "targetNamespace");
        contentSha256 = required(contentSha256, "contentSha256");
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
