package cn.allinmc.loom.engine;

import java.util.Set;

/** 配置阶段生成的 Fabric 纯值执行计划。 */
public record FabricExecutionPlan(
        String minecraftVersion,
        String loaderVersion,
        Set<String> requiredCapabilities) {
    public FabricExecutionPlan {
        requiredCapabilities = Set.copyOf(requiredCapabilities);
    }

    public static FabricExecutionPlan fromConfiguration(
            FabricExecutionConfiguration configuration, FabricConfigurationProbe probe) {
        if (configuration == null) {
            throw new IllegalArgumentException("Fabric 配置不能为空");
        }
        return new FabricExecutionPlan(
                configuration.minecraftVersion(),
                configuration.loaderVersion(),
                configuration.requiredCapabilities());
    }

    public static Set<Class<?>> boundaryTypes() {
        return Set.of(String.class, Set.class, FabricExecutionConfiguration.class, FabricExecutionPlan.class);
    }
}
