package cn.allinmc.loom.gradle.internal.fixture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import cn.allinmc.loom.engine.FixtureExecutionException;
import cn.allinmc.loom.engine.FixtureTargetSlot;
import cn.allinmc.loom.model.BuildNodeType;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FixtureTaskFilesTest {
    @TempDir
    Path buildDirectory;

    @Test
    @DisplayName("工作区、节点状态和探针路径保留固定分段与调用身份")
    void pathsUseInvocationAndSlot() {
        var slot = FixtureTargetSlot.of("1.21.11", "fabric");
        var type = BuildNodeType.COMPILE;
        String planId = "run.A-1_2";
        assertEquals("allinmc-loom/fixture-execution/run.A-1_2", FixtureTaskFiles.workspacePath(planId),
                "计划标识应原样用于工作区最后一段");
        assertEquals("probes/" + slot.token() + "/COMPILE", FixtureTaskFiles.probeDirectoryPath(slot, type),
                "探针目录由槽位令牌和固定枚举决定");
        Path directory = buildDirectory.resolve("allinmc-loom/fixture-execution").resolve(planId);
        var workspace = FixtureTaskFiles.workspace(directory, planId);
        assertEquals(directory.resolve("nodes").resolve(slot.token()).resolve("COMPILE.json"),
                workspace.nodeState(slot, type, "用于诊断的节点").path(), "诊断用节点标识不得参与路径计算");
    }

    @Test
    @DisplayName("受检计划只能写入本次工作区且不能覆盖")
    void acceptedPlanBindsToInvocationAndPreservesFirstOutput() {
        Path container = buildDirectory.resolve("allinmc-loom/fixture-execution");
        Path directory = container.resolve("run-1");
        var workspace = FixtureTaskFiles.workspace(directory, "run-1");
        var wrongWorkspace = assertThrows(FixtureExecutionException.class,
                () -> FixtureTaskFiles.workspace(buildDirectory.resolve("other/fixture-execution/run-1"), "run-1"),
                "相同调用标识不能绑定到其他容器");
        var wrongInvocation = assertThrows(FixtureExecutionException.class,
                () -> workspace.acceptedPlan(container.resolve("run-2/accepted-plan.json")),
                "不能使用另一次调用的受检计划");
        assertEquals("AICL-EXECUTION-STATE-INVALID", wrongWorkspace.code(), "错误码应稳定");
        assertEquals("/acceptedPlan", wrongInvocation.fieldPath(), "错误应定位到受检计划");
        var accepted = workspace.acceptedPlan(directory.resolve("accepted-plan.json"));
        byte[] original = {1, 2, 3};
        accepted.publish(original);
        assertThrows(FixtureExecutionException.class, () -> accepted.publish(new byte[] {4}), "不能覆盖已发布内容");
        assertArrayEquals(original, accepted.read("AICL-EXECUTION-PLAN-INVALID"), "第一次发布的内容应保持不变");
    }
}
