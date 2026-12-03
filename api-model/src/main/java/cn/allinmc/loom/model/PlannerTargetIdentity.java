package cn.allinmc.loom.model;

import java.util.Objects;

/** 已解析目标的稳定身份，不包含执行节点或 Gradle 对象。 */
public record PlannerTargetIdentity(
        String minecraftVersion,
        LoaderId loaderId,
        String loaderVersion,
        String backendProfile,
        PlannerMappingIdentity mappingIdentity) {
    public PlannerTargetIdentity {
        minecraftVersion = required(minecraftVersion, "minecraftVersion");
        Objects.requireNonNull(loaderId, "loaderId");
        loaderVersion = required(loaderVersion, "loaderVersion");
        if (backendProfile != null) {
            required(backendProfile, "backendProfile");
        }
        Objects.requireNonNull(mappingIdentity, "mappingIdentity");
    }

    public String targetId() {
        return loaderId.value() + "-" + minecraftVersion;
    }

    public String sortKey() {
        return minecraftVersion + "\u0000" + loaderId.value() + "\u0000" + loaderVersion
                + "\u0000" + Objects.toString(backendProfile, "") + "\u0000" + mappingIdentity;
    }

    private static String required(String value, String fieldPath) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldPath + " 不能为空");
        }
        return value;
    }
}
