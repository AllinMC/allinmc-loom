package cn.allinmc.loom.model;

/** Planner 选中映射的稳定锁定身份。 */
public record PlannerMappingIdentity(
        String providerId,
        String mappingVersion,
        String sourceNamespace,
        String targetNamespace,
        String contentSha256) {
    public PlannerMappingIdentity {
        providerId = required(providerId, "providerId");
        mappingVersion = required(mappingVersion, "mappingVersion");
        sourceNamespace = required(sourceNamespace, "sourceNamespace");
        targetNamespace = required(targetNamespace, "targetNamespace");
        contentSha256 = required(contentSha256, "contentSha256");
    }

    private static String required(String value, String fieldPath) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldPath + " 不能为空");
        }
        return value;
    }
}
