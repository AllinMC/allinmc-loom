package cn.allinmc.loom.model;

/** 执行策略的不可变快照。 */
public record ExecutionModel(
        boolean parallel,
        int maxWorkers,
        int maxProcesses,
        int maxLegacyProcesses,
        boolean failFast) {
}
