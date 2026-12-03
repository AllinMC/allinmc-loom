package cn.allinmc.loom.gradle.internal.fixture;

import cn.allinmc.loom.engine.FixtureExecutionException;
import cn.allinmc.loom.engine.FixtureNodeState;
import cn.allinmc.loom.engine.FixtureTargetSlot;
import cn.allinmc.loom.gradle.internal.fixture.FixtureTaskFiles.InternalFile;
import cn.allinmc.loom.gradle.internal.fixture.FixtureTaskFiles.Workspace;
import cn.allinmc.loom.gradle.internal.fixture.FixtureWorkerProbe.Mode;
import cn.allinmc.loom.model.BuildNodeType;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkAction;
import org.gradle.workers.WorkParameters;

/** 消费已验证的节点快照，运算并发布该节点声明的状态文件。 */
public abstract class LoomFixtureNodeWorkAction implements WorkAction<LoomFixtureNodeWorkAction.Parameters> {
    public interface Parameters extends WorkParameters {
        Property<String> getPlanId();

        Property<String> getPlanSha256();

        Property<String> getMinecraftVersion();

        Property<String> getLoaderId();

        Property<String> getNodeType();

        Property<String> getNodeId();

        Property<String> getTargetJson();

        MapProperty<String, String> getPredecessorDigests();

        Property<Boolean> getFixtureFailure();

        Property<Boolean> getFailFast();

        Property<String> getProbeMode();

        DirectoryProperty getWorkspace();

        RegularFileProperty getOutput();
    }

    @Override
    public void execute() {
        Parameters parameters = getParameters();
        String planId = parameters.getPlanId().get();
        boolean failFast = parameters.getFailFast().get();
        FixtureTargetSlot slot = FixtureTaskFiles.slot(parameters.getMinecraftVersion().get(), parameters.getLoaderId().get(),
                FixtureTaskFiles.STATE_INVALID, "/nodes");
        BuildNodeType type = BuildNodeType.valueOf(parameters.getNodeType().get());
        String nodeId = parameters.getNodeId().get();
        Workspace workspace = FixtureTaskFiles.workspace(FixtureGradlePaths.path(parameters.getWorkspace()), planId);
        InternalFile output = workspace.nodeState(slot, type, nodeId);
        output.requireBinding(FixtureGradlePaths.path(parameters.getOutput()));

        Mode mode = Mode.parse(parameters.getProbeMode().get());
        FixtureWorkerProbe probe = mode == Mode.OFF ? null : new FixtureWorkerProbe(workspace, slot, type, nodeId);
        if (probe != null) {
            probe.enter(mode);
        }
        FixtureNodeState state = FixtureNodeState.run(planId, parameters.getPlanSha256().get(), slot, type, nodeId,
                parameters.getTargetJson().get(), parameters.getPredecessorDigests().get(), parameters.getFixtureFailure().get());
        output.publish(state.jsonBytes());
        if (probe != null) {
            probe.finish();
        }
        if (failFast && state.status() == FixtureNodeState.Status.FAILED) {
            throw new FixtureExecutionException("AICL-EXECUTION-FIXTURE-NODE-FAILED", "loom.execution.failFast",
                    "本地 fixture 节点失败（failFast=true）：槽位 " + slot.token() + " / " + type.name() + " / 节点 " + nodeId);
        }
    }
}
