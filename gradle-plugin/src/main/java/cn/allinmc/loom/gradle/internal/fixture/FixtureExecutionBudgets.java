package cn.allinmc.loom.gradle.internal.fixture;

import cn.allinmc.loom.gradle.ExecutionSpec;
import cn.allinmc.loom.gradle.internal.fixture.LoomFixtureNodeTask.Isolation;
import cn.allinmc.loom.model.BuildNodeType;
import org.gradle.api.provider.Provider;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.api.services.BuildServiceRegistry;
import org.gradle.api.tasks.TaskProvider;

/** 将项目 DSL 的容量接到 Gradle 的任务级用量限制，不持有运行状态。 */
public record FixtureExecutionBudgets(Provider<Slots> logical, Provider<Slots> process) {
    public static FixtureExecutionBudgets register(BuildServiceRegistry services, String projectPath, ExecutionSpec execution) {
        var parallel = execution.getParallel();
        var maxWorkers = execution.getMaxWorkers();
        var maxProcesses = execution.getMaxProcesses();
        parallel.finalizeValue();
        maxWorkers.finalizeValue();
        maxProcesses.finalizeValue();
        // 无效值的单槽仅供 Gradle 登记；守门仍拒绝原值，独立规划和帮助不因配额失败。
        int logicalCapacity = parallel.getOrElse(true) ? Math.max(1, maxWorkers.getOrElse(0)) : 1;
        int processCapacity = Math.max(1, maxProcesses.getOrElse(0));
        return new FixtureExecutionBudgets(
                registerSlots(services, "allinmcLoomFixtureLogical" + projectPath, logicalCapacity),
                registerSlots(services, "allinmcLoomFixtureProcess" + projectPath, processCapacity));
    }

    public void declareUse(TaskProvider<LoomFixtureNodeTask> node, BuildNodeType type) {
        var logicalSlots = logical;
        var processSlots = process;
        boolean isProcess = Isolation.forNodeType(type) == Isolation.PROCESS;
        node.configure(task -> {
            task.usesService(logicalSlots);
            if (isProcess) {
                task.usesService(processSlots);
            }
        });
    }

    private static Provider<Slots> registerSlots(BuildServiceRegistry services, String name, int capacity) {
        return services.registerIfAbsent(name, Slots.class, spec -> spec.getMaxParallelUsages().set(capacity));
    }

    /** 只让 Gradle 分配、持有和释放用量，服务本身不执行任何工作。 */
    public abstract static class Slots implements BuildService<BuildServiceParameters.None> {
    }
}
