package cn.allinmc.loom.engine;

import java.util.Set;

/** Fabric 执行配置的纯字符串快照。 */
public record FabricExecutionConfiguration(
        String minecraftVersion,
        String loaderVersion,
        Set<String> requiredCapabilities) {
    public FabricExecutionConfiguration {
        if (minecraftVersion == null || minecraftVersion.isBlank()
                || loaderVersion == null || loaderVersion.isBlank()) {
            throw new IllegalArgumentException("Fabric 版本不能为空");
        }
        if (requiredCapabilities == null || requiredCapabilities.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("能力集合不能为空且不得包含空值");
        }
        requiredCapabilities = Set.copyOf(requiredCapabilities);
    }
}
