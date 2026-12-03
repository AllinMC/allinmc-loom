package cn.allinmc.loom.gradle;

import org.gradle.api.provider.Property;

/** 执行策略的托管声明。 */
public abstract class ExecutionSpec {
    public abstract Property<Boolean> getParallel();

    public abstract Property<Integer> getMaxWorkers();

    public abstract Property<Integer> getMaxProcesses();

    public abstract Property<Integer> getMaxLegacyProcesses();

    public abstract Property<Boolean> getFailFast();
}
