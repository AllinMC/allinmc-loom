package cn.allinmc.loom.gradle.internal.fixture;

import cn.allinmc.loom.engine.FixtureExecutionPlan;
import cn.allinmc.loom.engine.FixtureNodeState;
import cn.allinmc.loom.engine.FixtureTargetSlot;
import cn.allinmc.loom.gradle.internal.fixture.FixtureTaskFiles.InternalFile;
import cn.allinmc.loom.gradle.internal.fixture.FixtureTaskFiles.Workspace;
import cn.allinmc.loom.gradle.internal.fixture.FixtureWorkerProbe.Mode;
import cn.allinmc.loom.model.BuildNodeType;
import java.util.EnumMap;
import java.util.Map;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.LocalState;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;
import org.gradle.workers.WorkQueue;
import org.gradle.workers.WorkerExecutor;

/** 在一个固定槽位中演练计划选择的节点，发布该槽位类型独占的状态。 */
@DisableCachingByDefault(because = "节点状态只在本次调用的工作区中有效")
public abstract class LoomFixtureNodeTask extends DefaultTask {
    public LoomFixtureNodeTask() {
        getFixtureFailure().convention(false);
        getFixtureProbe().convention(Mode.OFF.name());
    }

    @Inject
    protected abstract WorkerExecutor getWorkerExecutor();

    @InputFile
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getAcceptedPlan();

    @Input
    public abstract Property<String> getExpectedPlanId();

    @Input
    public abstract Property<String> getMinecraftVersion();

    @Input
    public abstract Property<String> getLoaderId();

    @Input
    public abstract Property<BuildNodeType> getNodeType();

    @Input
    public abstract Property<Boolean> getFixtureFailure();

    @Input
    public abstract Property<Boolean> getFailFast();

    @Input
    public abstract Property<String> getFixtureProbe();

    @Internal
    public abstract DirectoryProperty getWorkspace();

    @LocalState
    public abstract DirectoryProperty getProbeDirectory();

    @InputFiles
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract ConfigurableFileCollection getPredecessorStates();

    @OutputFile
    public abstract RegularFileProperty getOutput();

    @TaskAction
    public void executeNode() {
        String expectedPlanId = getExpectedPlanId().get();
        Workspace workspace = FixtureTaskFiles.workspace(FixtureGradlePaths.path(getWorkspace()), expectedPlanId);
        InternalFile accepted = workspace.acceptedPlan(FixtureGradlePaths.path(getAcceptedPlan()));
        FixtureExecutionPlan plan = FixtureExecutionPlan.readAccepted(
                accepted.read(FixtureTaskFiles.PLAN_INVALID), expectedPlanId);
        FixtureTargetSlot slot = FixtureTaskFiles.slot(getMinecraftVersion().get(), getLoaderId().get(),
                FixtureTaskFiles.STATE_INVALID, "/nodes");
        BuildNodeType type = getNodeType().get();
        if (!plan.slots().contains(slot)) {
            throw workspace.nodeState(slot, type, null).invalid("节点槽位未在受检计划的请求中声明");
        }
        FixtureExecutionPlan.Node node = plan.node(slot, type).orElse(null);
        InternalFile output = workspace.nodeState(slot, type, node == null ? null : node.id());
        output.requireBinding(FixtureGradlePaths.path(getOutput()));

        // 未计划节点不打开静态集合中未被计划选中的文件。
        Map<BuildNodeType, FixtureNodeState> predecessors = node == null
                ? Map.of() : readPredecessors(workspace, plan, slot, node);
        var prepared = FixtureNodeState.prepare(plan, slot, type, predecessors);
        if (prepared.immediate() != null) {
            output.publish(prepared.immediate().jsonBytes());
            return;
        }
        submitNode(workspace, output, plan, node, prepared.predecessorDigests());
    }

    private void submitNode(Workspace workspace, InternalFile output, FixtureExecutionPlan plan,
            FixtureExecutionPlan.Node node, Map<String, String> predecessorDigests) {
        String planId = plan.planId();
        String planSha256 = plan.planSha256();
        FixtureTargetSlot slot = node.slot();
        BuildNodeType type = node.type();
        String nodeId = node.id();
        String targetJson = FixtureNodeState.encodeTarget(node.target());
        Mode mode = Mode.parse(getFixtureProbe().get());
        if (mode != Mode.OFF) {
            var probe = new FixtureWorkerProbe(workspace, slot, type, nodeId);
            probe.recordTask(FixtureGradlePaths.path(getProbeDirectory()));
        }
        String minecraftVersion = slot.minecraftVersion();
        String loaderId = slot.loaderId().value();
        String nodeType = type.name();
        String probeMode = mode.name();
        boolean fixtureFailure = getFixtureFailure().get();
        boolean failFast = getFailFast().get();
        var workspaceDirectory = workspace.directory().toFile();
        var outputFile = output.path().toFile();
        // 由 Gradle 等待所属工作，任务不再读取或写入该 Worker 的结果。
        Isolation.forNodeType(type).queue(getWorkerExecutor()).submit(LoomFixtureNodeWorkAction.class, parameters -> {
            parameters.getPlanId().set(planId);
            parameters.getPlanSha256().set(planSha256);
            parameters.getMinecraftVersion().set(minecraftVersion);
            parameters.getLoaderId().set(loaderId);
            parameters.getNodeType().set(nodeType);
            parameters.getNodeId().set(nodeId);
            parameters.getTargetJson().set(targetJson);
            parameters.getPredecessorDigests().set(predecessorDigests);
            parameters.getFixtureFailure().set(fixtureFailure);
            parameters.getFailFast().set(failFast);
            parameters.getProbeMode().set(probeMode);
            parameters.getWorkspace().fileValue(workspaceDirectory);
            parameters.getOutput().fileValue(outputFile);
        });
    }

    private Map<BuildNodeType, FixtureNodeState> readPredecessors(Workspace workspace, FixtureExecutionPlan plan,
            FixtureTargetSlot slot, FixtureExecutionPlan.Node node) {
        var actual = plan.predecessors(node);
        if (actual.isEmpty()) {
            return Map.of();
        }
        var declared = FixtureGradlePaths.paths(getPredecessorStates());
        Map<BuildNodeType, FixtureNodeState> states = new EnumMap<>(BuildNodeType.class);
        for (FixtureExecutionPlan.Node predecessor : actual) {
            BuildNodeType type = predecessor.type();
            InternalFile file = workspace.nodeState(slot, type, predecessor.id());
            if (!declared.contains(file.path())) {
                throw file.invalid("实际直接前置状态未绑定到声明的输入文件");
            }
            states.put(type, FixtureNodeState.read(file.read(FixtureTaskFiles.STATE_INVALID), plan, slot, type));
        }
        return states;
    }

    /** 队列选择与进程槽用量使用同一固定节点分类。 */
    enum Isolation {
        NONE,
        CLASS_LOADER,
        PROCESS;

        static Isolation forNodeType(BuildNodeType type) {
            return switch (type) {
                case RESOLVE_MAPPING -> CLASS_LOADER;
                case COMPILE -> PROCESS;
                default -> NONE;
            };
        }

        WorkQueue queue(WorkerExecutor executor) {
            return switch (this) {
                case NONE -> executor.noIsolation();
                case CLASS_LOADER -> executor.classLoaderIsolation();
                case PROCESS -> executor.processIsolation();
            };
        }
    }
}
