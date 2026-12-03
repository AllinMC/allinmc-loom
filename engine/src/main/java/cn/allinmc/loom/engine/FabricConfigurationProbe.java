package cn.allinmc.loom.engine;

/** 配置边界探针，仅用于测试证明规划器不触发副作用。 */
public interface FabricConfigurationProbe {
    int networkCalls();

    int fileReads();

    int processStarts();
}
