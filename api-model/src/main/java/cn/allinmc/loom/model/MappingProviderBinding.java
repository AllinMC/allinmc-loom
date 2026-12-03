package cn.allinmc.loom.model;

/** Fabric 映射 Provider 绑定的不可变身份。 */
public record MappingProviderBinding(String providerId, String mappingVersion, String checksum, String targetNamespace) {
    public MappingProviderBinding {
        providerId = required(providerId, "providerId");
        mappingVersion = required(mappingVersion, "mappingVersion");
        checksum = required(checksum, "checksum");
        targetNamespace = required(targetNamespace, "targetNamespace");
    }

    public static MappingProviderBinding intermediary(String version, String checksum) {
        return new MappingProviderBinding("fabric-intermediary", version, checksum, "intermediary");
    }

    public static MappingProviderBinding namedRuntime(String version, String checksum) {
        return new MappingProviderBinding("fabric-named-runtime", version, checksum, "named");
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
