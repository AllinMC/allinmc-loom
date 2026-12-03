package cn.allinmc.loom.gradle;

import static cn.allinmc.loom.gradle.LoomFixtureTestProject.BUILD_TASK;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.COMPILE;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.PACKAGE;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.PROCESS_RESOURCES;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.VERIFY;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.onlyWorkspace;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.planIds;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.regularFiles;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.runner;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.workspace;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.writeBuild;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.writeSettings;
import static cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.RECORD_NODES;
import static cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.VERSIONS;
import static cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.assertOutcome;
import static cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.assertProbeRecords;
import static cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.fixture;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType;
import cn.allinmc.loom.gradle.LoomFixtureTestProject.Workspace;
import cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.Candidate;
import cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.Probe;
import cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.Scope;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("共享输入和构建目录的独立 fixture 调用")
class LoomFixtureWorkerInvocationTest {
    private static final String VERSION = VERSIONS.get(1);
    private static final List<String> TARGET = List.of(VERSION);
    private static final Candidate COMPILE_CANDIDATE = new Candidate(VERSION, COMPILE);
    private static final List<Candidate> HELD = List.of(COMPILE_CANDIDATE);

    @Test
    @DisplayName("同一目标的两个单槽调用可同时进入进程 Worker，故障只影响本次调用且不改旧文件")
    void independentInvocationsOverlapAndFailureIsLocal(@TempDir Path root) throws Exception {
        Path projectDir = root.resolve("project");
        Path healthyHome = Files.createDirectory(root.resolve("healthy-testkit"));
        Path failingHome = Files.createDirectory(root.resolve("failing-testkit"));
        Path healthyCache = Files.createDirectory(root.resolve("healthy-project-cache"));
        Path failingCache = Files.createDirectory(root.resolve("failing-project-cache"));
        writeSettings(projectDir, "");
        writeBuild(projectDir, fixture(TARGET, true, 8, 3, false), TARGET, RECORD_NODES + invocationScript());

        BuildResult baseline = invocation(projectDir, healthyHome, healthyCache, false, false).build();
        assertOutcome(baseline, ":" + BUILD_TASK, TaskOutcome.SUCCESS);
        Workspace previous = onlyWorkspace(projectDir);
        previous.assertStateFiles(TARGET);
        assertProbeRecords(previous, TARGET, List.of());
        Path[] preservedRoots = {previous.directory(),
            projectDir.resolve("build/allinmc-loom/plans").resolve(previous.id()), projectDir.resolve("fixtures")};
        Map<Path, byte[]> previousFiles = snapshot(preservedRoots);

        try (var control = new LoomFixtureWorkerRendezvous()) {
            Scope healthyScope = control.watch(projectDir, HELD);
            var healthy = control.start("成功调用", invocation(projectDir, healthyHome, healthyCache, true, false), true);
            Probe healthyProbe = firstEntered(control, healthyScope, "成功调用进入 COMPILE");

            // 首项保持在途后再启动另一 TestKit 调用，按实际发现的调用 ID 区分同名节点。
            Scope failingScope = control.watch(projectDir, HELD);
            var failing = control.start("故障调用", invocation(projectDir, failingHome, failingCache, true, true), false);
            Probe failingProbe = firstEntered(control, failingScope, "同目录故障调用也进入 COMPILE");
            assertNotEquals(healthyProbe.id(), failingProbe.id(), "共享构建目录的独立调用必须使用不同 ID");
            healthyProbe.assertHeld();
            failingProbe.assertHeld();

            failingProbe.release();
            BuildResult failure = failing.result();
            assertOutcome(failure, ":" + COMPILE_CANDIDATE.task(), TaskOutcome.SUCCESS);
            assertOutcome(failure, ":" + BUILD_TASK, TaskOutcome.FAILED);
            assertTrue(failure.getOutput().contains("AICL-EXECUTION-FIXTURE-NODE-FAILED"), "故障侧应报告 fixture 业务失败");
            Workspace failedRun = workspace(projectDir, failingProbe.id());
            failedRun.assertStateFiles(TARGET);
            assertEquals("FAILED", failedRun.state(VERSION, COMPILE).status(), "仅故障侧的 COMPILE 状态应失败");
            assertEquals("BLOCKED", failedRun.state(VERSION, PROCESS_RESOURCES).status(), "失败的真实直接后继应阻断");
            assertEquals(List.of(failedRun.nodeId(VERSION, COMPILE)), failedRun.state(VERSION, PROCESS_RESOURCES).blockedBy(),
                    "资源节点应只被故障侧的直接 COMPILE 前置阻断");
            assertEquals("BLOCKED", failedRun.state(VERSION, VERIFY).status(), "故障侧的验证应阻断");
            assertEquals(List.of(failedRun.nodeId(VERSION, PACKAGE)), failedRun.state(VERSION, VERIFY).blockedBy(),
                    "验证只记录被阻断的直接打包前置");
            assertProbeRecords(failedRun, TARGET, HELD);
            assertPreserved(previousFiles, preservedRoots);

            healthyProbe.assertHeld();
            Workspace successfulRun = workspace(projectDir, healthyProbe.id());
            assertTrue(Files.notExists(successfulRun.statePath(VERSION, COMPILE)), "故障侧不得替仍在等待的成功侧发布状态");
            healthyProbe.release();
            BuildResult success = healthy.result();
            assertOutcome(success, ":" + COMPILE_CANDIDATE.task(), TaskOutcome.SUCCESS);
            assertOutcome(success, ":" + BUILD_TASK, TaskOutcome.SUCCESS);
            successfulRun.assertStateFiles(TARGET);
            assertEquals("SUCCEEDED", successfulRun.state(VERSION, VERIFY).status(), "另一调用应完整完成验证");
            assertProbeRecords(successfulRun, TARGET, HELD);
            for (NodeType type : NodeType.values()) {
                assertEquals(previous.state(VERSION, type), successfulRun.state(VERSION, type), "成功侧状态应与基线等价：" + type);
            }
            assertEquals(previous.planSha256(), failedRun.planSha256(), "单次故障开关不应改变共享输入的计划");
            assertEquals(previous.planSha256(), successfulRun.planSha256(), "独立调用应生成相同内容的计划");
            assertEquals(Set.of(previous.id(), failedRun.id(), successfulRun.id()), Set.copyOf(planIds(projectDir)),
                    "三次调用应恰好使用三个计划目录");
            assertPreserved(previousFiles, preservedRoots);
        }
    }

    private static String invocationScript() {
        return """
                loom.execution.maxWorkers.set(1)
                loom.execution.maxProcesses.set(1)
                loom.execution.failFast.set(false)
                def holdCompile = providers.gradleProperty('fixtureInvocationHold').map { it.toBoolean() }.orElse(false)
                def failCompile = providers.gradleProperty('fixtureInvocationFail').map { it.toBoolean() }.orElse(false)
                tasks.named('%s') {
                    fixtureProbe.set(holdCompile.map { it ? 'HOLD' : 'RECORD' })
                    fixtureFailure.set(failCompile)
                }
                """.formatted(COMPILE_CANDIDATE.task());
    }

    private static GradleRunner invocation(Path projectDir, Path testKitHome, Path projectCache, boolean hold, boolean fail) {
        // TestKit 默认使用正在运行本套件的本地 Gradle 分发；只分离用户目录和项目缓存，不请求分发下载。
        return runner(projectDir, BUILD_TASK, "--no-configuration-cache", "--max-workers=2",
                "--project-cache-dir", projectCache.toString(), "-PfixtureInvocationHold=" + hold, "-PfixtureInvocationFail=" + fail)
                .withTestKitDir(testKitHome.toFile());
    }

    private static Probe firstEntered(LoomFixtureWorkerRendezvous control, Scope scope, String event) throws Exception {
        List<Probe> probes = control.await(event, scope::entered, found -> !found.isEmpty());
        assertEquals(1, probes.size(), "只应发现新增调用的一个 COMPILE Worker：" + event);
        Probe probe = probes.get(0);
        probe.assertHeld();
        return probe;
    }

    private static Map<Path, byte[]> snapshot(Path... roots) throws IOException {
        Map<Path, byte[]> files = new LinkedHashMap<>();
        for (Path root : roots) {
            for (Path path : regularFiles(root)) {
                files.put(path, Files.readAllBytes(path));
            }
        }
        return files;
    }

    private static void assertPreserved(Map<Path, byte[]> previous, Path... roots) throws IOException {
        Map<Path, byte[]> current = snapshot(roots);
        assertEquals(previous.keySet(), current.keySet(), "两次重叠调用不得增删或移动旧文件和共享输入");
        for (Map.Entry<Path, byte[]> entry : previous.entrySet()) {
            assertArrayEquals(entry.getValue(), current.get(entry.getKey()), "旧文件及共享输入应逐字节不变：" + entry.getKey());
        }
    }
}
