package cn.allinmc.loom.gradle.internal.fixture;

import cn.allinmc.loom.engine.FixtureExecutionException;
import cn.allinmc.loom.engine.FixtureExecutionPlan;
import cn.allinmc.loom.engine.FixtureNodeState;
import cn.allinmc.loom.engine.FixtureTargetSlot;
import cn.allinmc.loom.gradle.internal.fixture.FixtureTaskFiles.InternalFile;
import cn.allinmc.loom.gradle.internal.fixture.FixtureTaskFiles.Workspace;
import cn.allinmc.loom.model.BuildNodeType;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 核对全部声明的内部状态，由最终生命周期任务一次性汇报业务失败。 */
@DisableCachingByDefault(because = "汇集本次调用的状态，不产生可复用的输出")
public abstract class LoomBuildFixtureTask extends DefaultTask {
    @InputFile
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getAcceptedPlan();

    @Input
    public abstract Property<String> getExpectedPlanId();

    @Input
    public abstract ListProperty<String> getDeclaredTargets();

    @Internal
    public abstract DirectoryProperty getWorkspace();

    @InputFiles
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract ConfigurableFileCollection getNodeStates();

    @TaskAction
    public void summarize() {
        String expectedPlanId = getExpectedPlanId().get();
        Workspace workspace = FixtureTaskFiles.workspace(FixtureGradlePaths.path(getWorkspace()), expectedPlanId);
        InternalFile accepted = workspace.acceptedPlan(FixtureGradlePaths.path(getAcceptedPlan()));
        FixtureExecutionPlan plan = FixtureExecutionPlan.readAccepted(
                accepted.read(FixtureTaskFiles.PLAN_INVALID), expectedPlanId);
        List<FixtureTargetSlot> slots = FixtureTaskFiles.declaredSlots(getDeclaredTargets().get(),
                FixtureTaskFiles.STATE_INVALID, "/nodes");
        var uniqueSlots = new HashSet<>(slots);
        if (uniqueSlots.size() != slots.size() || !uniqueSlots.equals(new HashSet<>(plan.slots()))) {
            throw new FixtureExecutionException(FixtureTaskFiles.STATE_INVALID, "/nodes",
                    "声明的状态槽位与受检计划的请求不一致");
        }
        slots.sort(Comparator.comparing(FixtureTargetSlot::token));
        List<FixtureNodeState> failures = FixtureNodeState.validateAggregate(plan, readStates(workspace, plan, slots));
        if (!failures.isEmpty()) {
            String summary = failures.stream().map(LoomBuildFixtureTask::describe).collect(Collectors.joining("\n"));
            throw new FixtureExecutionException("AICL-EXECUTION-FIXTURE-NODE-FAILED", "/nodes",
                    "本地 fixture 演练有失败或阻断的节点：\n" + summary);
        }
        getLogger().lifecycle("AllinMC Loom 本地 fixture 演练通过：{} 个声明槽位", slots.size());
    }

    private Map<FixtureTargetSlot, Map<BuildNodeType, FixtureNodeState>> readStates(
            Workspace workspace, FixtureExecutionPlan plan, List<FixtureTargetSlot> slots) {
        var unconsumed = FixtureGradlePaths.paths(getNodeStates());
        Map<FixtureTargetSlot, Map<BuildNodeType, FixtureNodeState>> states = new LinkedHashMap<>();
        for (FixtureTargetSlot slot : slots) {
            Map<BuildNodeType, FixtureNodeState> byType = new EnumMap<>(BuildNodeType.class);
            for (BuildNodeType type : BuildNodeType.values()) {
                String nodeId = plan.node(slot, type).map(FixtureExecutionPlan.Node::id).orElse(null);
                InternalFile file = workspace.nodeState(slot, type, nodeId);
                if (!unconsumed.remove(file.path())) {
                    throw file.invalid("槽位类型状态未绑定到声明的输入文件");
                }
                byType.put(type, FixtureNodeState.read(file.read(FixtureTaskFiles.STATE_INVALID), plan, slot, type));
            }
            states.put(slot, byType);
        }
        if (!unconsumed.isEmpty()) {
            throw new FixtureExecutionException(FixtureTaskFiles.STATE_INVALID, "/nodes",
                    "聚合输入包含不属于声明槽位类型的状态路径");
        }
        return states;
    }

    private static String describe(FixtureNodeState state) {
        String identity = "槽位 " + state.slot().token() + " / " + state.type().name() + " / 节点 " + state.nodeId();
        return switch (state.status()) {
            case FAILED -> "失败：" + identity;
            case BLOCKED -> "阻断：" + identity + "；直接阻断节点：" + String.join("、", state.blockedBy());
            default -> throw new IllegalStateException("聚合仅汇报失败或阻断的节点");
        };
    }
}
