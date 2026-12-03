package cn.allinmc.loom.gradle.internal.fixture;

import cn.allinmc.loom.engine.FixtureExecutionException;
import cn.allinmc.loom.engine.FixtureExecutionPlan;
import cn.allinmc.loom.engine.FixtureTargetSlot;
import cn.allinmc.loom.gradle.ExecutionSpec;
import cn.allinmc.loom.gradle.internal.loom.LoomPlanTask;
import cn.allinmc.loom.model.BuildNodeType;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;

/** 仅在所属项目的配置阶段接线，不参与任务执行。 */
public final class FixtureTaskRegistration {
    private final TaskContainer tasks;
    private final Provider<String> planId;
    private final Provider<Boolean> failFast;
    private final Provider<Directory> workspace;
    private final TaskProvider<LoomCheckFixturePlanTask> guard;
    private final Provider<RegularFile> acceptedPlan;
    private final TaskProvider<LoomBuildFixtureTask> aggregate;
    private final Map<String, FixtureTargetSlot> slotsByToken = new HashMap<>();
    private final Map<TaskProvider<LoomFixtureNodeTask>, BuildNodeType> pendingBudgetUses = new LinkedHashMap<>();
    private BiConsumer<TaskProvider<LoomFixtureNodeTask>, BuildNodeType> budgetUsage;

    public FixtureTaskRegistration(
            TaskContainer tasks,
            DirectoryProperty buildDirectory,
            TaskProvider<LoomPlanTask> planTask,
            Provider<String> planId,
            ExecutionSpec execution) {
        this.tasks = tasks;
        this.planId = planId;
        this.failFast = execution.getFailFast();
        Provider<Directory> workspace = buildDirectory.dir(planId.map(FixtureTaskFiles::workspacePath));
        this.workspace = workspace;
        Provider<RegularFile> plan = planTask.flatMap(LoomPlanTask::getOutput);
        Provider<RegularFile> fixture = planTask.flatMap(LoomPlanTask::getInput);
        Provider<RegularFile> acceptedOutput = workspace.map(directory -> directory.file(FixtureTaskFiles.ACCEPTED_PLAN_NAME));
        Provider<Integer> maxWorkers = checkedCapacity(execution.getMaxWorkers(), "loom.execution.maxWorkers");
        Provider<Integer> maxProcesses = checkedCapacity(execution.getMaxProcesses(), "loom.execution.maxProcesses");
        TaskProvider<LoomCheckFixturePlanTask> guard = tasks.register(
                "loomCheckFixturePlan", LoomCheckFixturePlanTask.class, task -> {
                    task.dependsOn(planTask);
                    task.getPlan().set(plan);
                    task.getFixture().set(fixture);
                    task.getExpectedPlanId().set(planId);
                    task.getWorkspace().set(workspace);
                    task.getWorkspace().disallowChanges();
                    task.getMaxWorkers().set(maxWorkers);
                    task.getMaxWorkers().disallowChanges();
                    task.getMaxProcesses().set(maxProcesses);
                    task.getMaxProcesses().disallowChanges();
                    task.getDeclaredTargets().set(List.of());
                    task.getAcceptedPlan().set(acceptedOutput);
                });
        this.guard = guard;
        Provider<RegularFile> acceptedPlan = guard.flatMap(LoomCheckFixturePlanTask::getAcceptedPlan);
        this.acceptedPlan = acceptedPlan;
        aggregate = tasks.register("loomBuildFixture", LoomBuildFixtureTask.class, task -> {
            task.setGroup("allinmc loom");
            task.setDescription("按已校验计划演练已声明的目标并汇总节点状态");
            task.dependsOn(guard);
            task.getAcceptedPlan().set(acceptedPlan);
            task.getExpectedPlanId().set(planId);
            task.getWorkspace().set(workspace);
            task.getWorkspace().disallowChanges();
            task.getDeclaredTargets().set(List.of());
        });
    }

    public void bindBudgetUsage(BiConsumer<TaskProvider<LoomFixtureNodeTask>, BuildNodeType> usage) {
        budgetUsage = usage;
        pendingBudgetUses.forEach(usage);
        pendingBudgetUses.clear();
    }

    public void registerTarget(String minecraftVersion, String loaderId) {
        FixtureTargetSlot slot = FixtureTargetSlot.of(minecraftVersion, loaderId);
        String token = slot.token();
        FixtureTargetSlot previous = slotsByToken.putIfAbsent(token, slot);
        if (previous != null) {
            boolean duplicate = previous.minecraftVersion().equals(slot.minecraftVersion())
                    && previous.loaderId() == slot.loaderId();
            throw new FixtureExecutionException(
                    "AICL-EXECUTION-SLOT-INVALID",
                    "loom.planner.target",
                    duplicate ? "重复声明了同一个 fixture 目标槽位" : "不同 fixture 目标槽位产生了相同令牌");
        }
        String version = slot.minecraftVersion();
        String loader = slot.loaderId().value();
        var nodes = new EnumMap<BuildNodeType, TaskProvider<LoomFixtureNodeTask>>(BuildNodeType.class);
        // 先登记整套任务，再按直接边接线，不依赖枚举顺序或任务实现时机。
        for (BuildNodeType type : BuildNodeType.values()) {
            nodes.put(type, tasks.register("loomFixtureNode_" + token + "_" + type.name(), LoomFixtureNodeTask.class));
        }
        TaskProvider<LoomCheckFixturePlanTask> guard = this.guard;
        Provider<RegularFile> acceptedPlan = this.acceptedPlan;
        Provider<String> planId = this.planId;
        Provider<Boolean> failFast = this.failFast;
        Provider<Directory> workspace = this.workspace;
        nodes.forEach((type, node) -> {
            var predecessors = FixtureExecutionPlan.staticPredecessors(type).stream()
                    .map(nodes::get)
                    .toList();
            var predecessorStates = outputsOf(predecessors);
            String statePath = FixtureTaskFiles.nodeStatePath(slot, type);
            String probePath = FixtureTaskFiles.probeDirectoryPath(slot, type);
            Provider<RegularFile> output = workspace.map(directory -> directory.file(statePath));
            Provider<Directory> probe = workspace.map(directory -> directory.dir(probePath));
            node.configure(task -> {
                task.dependsOn(guard, predecessors);
                task.getAcceptedPlan().set(acceptedPlan);
                task.getExpectedPlanId().set(planId);
                task.getWorkspace().set(workspace);
                task.getWorkspace().disallowChanges();
                task.getProbeDirectory().set(probe);
                task.getProbeDirectory().disallowChanges();
                task.getMinecraftVersion().set(version);
                task.getLoaderId().set(loader);
                task.getNodeType().set(type);
                task.getNodeType().disallowChanges();
                task.getFailFast().set(failFast);
                task.getFailFast().disallowChanges();
                task.getPredecessorStates().from(predecessorStates);
                task.getOutput().set(output);
            });
            if (budgetUsage == null) {
                pendingBudgetUses.put(node, type);
            } else {
                budgetUsage.accept(node, type);
            }
        });

        // 从声明入口追加消费者输入，节点的懒配置动作不反向修改其他任务。
        List<String> target = List.of(version, loader);
        var states = outputsOf(nodes.values());
        guard.configure(task -> task.getDeclaredTargets().addAll(target));
        aggregate.configure(task -> {
            task.getDeclaredTargets().addAll(target);
            task.getNodeStates().from(states);
        });
    }

    private static Provider<Integer> checkedCapacity(Provider<Integer> declared, String field) {
        return declared.orElse(0).map(value -> {
            if (value < 1) {
                throw new FixtureExecutionException(
                        "AICL-EXECUTION-POLICY-INVALID", field, "本地 fixture 并发配额必须为正整数");
            }
            return value;
        });
    }

    private static List<Provider<RegularFile>> outputsOf(Collection<TaskProvider<LoomFixtureNodeTask>> nodes) {
        return nodes.stream().map(node -> node.flatMap(LoomFixtureNodeTask::getOutput)).toList();
    }
}
