package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/** 后端解析请求的纯值模型。 */
public record BackendRequest(
        String targetId,
        String minecraftVersion,
        LoaderId loader,
        String loaderVersion,
        String backendId,
        String profileVersion,
        JavaRoleRequirements javaRequirements,
        String mappingPolicy,
        boolean remapRequired,
        Set<String> requiredCapabilities) {
    public BackendRequest {
        targetId = required(targetId, "targetId");
        minecraftVersion = required(minecraftVersion, "minecraftVersion");
        if (loader == null) {
            throw new IllegalArgumentException("loader 不能为空");
        }
        loaderVersion = required(loaderVersion, "loaderVersion");
        backendId = required(backendId, "backendId");
        profileVersion = required(profileVersion, "profileVersion");
        if (javaRequirements == null) {
            throw new IllegalArgumentException("javaRequirements 不能为空");
        }
        mappingPolicy = required(mappingPolicy, "mappingPolicy");
        requiredCapabilities = immutableSorted(requiredCapabilities, "requiredCapabilities");
    }

    public LoaderId loaderId() {
        return loader;
    }

    public String canonicalProjection() {
        return "targetId=" + targetId + ",minecraftVersion=" + minecraftVersion + ",loader=" + loader.value()
                + ",loaderVersion=" + loaderVersion + ",backendId=" + backendId + ",profileVersion=" + profileVersion
                + ",java=" + javaRequirements + ",mappingPolicy=" + mappingPolicy + ",remapRequired=" + remapRequired
                + ",requiredCapabilities=" + requiredCapabilities;
    }

    private static Set<String> immutableSorted(Set<String> values, String field) {
        if (values == null || values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException(field + " 必须只包含非空名称");
        }
        return Collections.unmodifiableSet(new TreeSet<>(values));
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
