package cn.allinmc.loom.gradle;

import static cn.allinmc.loom.gradle.LoomFixtureTestProject.BUILD_TASK;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.COMPILE;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.PACKAGE;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.PREPARE_DEVELOPMENT_CLASSPATH;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.PROCESS_MIXINS;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.PROCESS_RESOURCES;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.REMAP;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.RESOLVE_DATABASE;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.RESOLVE_LOADER_ARTIFACTS;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.RESOLVE_MAPPING;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.RESOLVE_MINECRAFT_ARTIFACTS;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.RESOLVE_SOURCE_OVERLAY;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.VERIFY;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.nodeTask;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.onlyWorkspace;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.planIds;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.regularFiles;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.runner;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.sha256;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.validFixture;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.workspace;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.writeBuild;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.writeSettings;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeState;
import cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType;
import cn.allinmc.loom.gradle.LoomFixtureTestProject.Workspace;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoomFixtureWorkerTest {
    private static final String OLDER = "1.20.1";
    private static final String NEWER = "1.21.1";
    private static final List<String> VERSIONS = List.of(OLDER, NEWER);
    // 旧骨架也须执行到业务断言，不因尚未提供探针属性而在配置阶段中断。
    private static final String RECORD_PROBES = """
            tasks.configureEach { task ->
                if (task.name.startsWith('loomFixtureNode_') && task.hasProperty('fixtureProbe')) {
                    task.getFixtureProbe().set('RECORD')
                }
            }
            """;
    private static final Map<NodeType, List<NodeType>> COMPILE_FAILURE_BLOCKERS = Map.of(
            PROCESS_RESOURCES, List.of(COMPILE),
            PROCESS_MIXINS, List.of(COMPILE),
            PACKAGE, List.of(COMPILE, PROCESS_RESOURCES, PROCESS_MIXINS),
            VERIFY, List.of(PACKAGE));
    private static final Map<NodeType, List<NodeType>> ISOLATION_RESULT_PREDECESSORS = Map.of(
            RESOLVE_DATABASE, List.of(),
            RESOLVE_MAPPING, List.of(RESOLVE_DATABASE),
            RESOLVE_SOURCE_OVERLAY, List.of(RESOLVE_DATABASE),
            RESOLVE_MINECRAFT_ARTIFACTS, List.of(RESOLVE_DATABASE),
            RESOLVE_LOADER_ARTIFACTS, List.of(RESOLVE_DATABASE),
            PREPARE_DEVELOPMENT_CLASSPATH, List.of(RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY,
                    RESOLVE_MINECRAFT_ARTIFACTS, RESOLVE_LOADER_ARTIFACTS),
            COMPILE, List.of(PREPARE_DEVELOPMENT_CLASSPATH));

    @Test
    @DisplayName("仅可运行节点各执行一项 Worker；编译业务失败不阻断独立目标，未计划节点忽略故障注入")
    void recordsOnlyRunnableNodesAfterBusinessFailure(@TempDir Path projectDir) throws IOException {
        String failedCompile = nodeTask(OLDER, COMPILE);
        String independentRoot = nodeTask(NEWER, RESOLVE_DATABASE);
        writeProject(projectDir, RECORD_PROBES + """
                tasks.named('%s') { getFixtureFailure().set(true) }
                tasks.named('%s') { getFixtureFailure().set(true) }
                tasks.named('%s') { mustRunAfter('%s') }
                """.formatted(failedCompile, nodeTask(NEWER, REMAP), independentRoot, failedCompile));

        BuildResult result = runner(projectDir, BUILD_TASK).buildAndFail();

        assertOutcome(result, failedCompile, TaskOutcome.SUCCESS);
        assertOutcome(result, nodeTask(NEWER, VERIFY), TaskOutcome.SUCCESS);
        assertOutcome(result, BUILD_TASK, TaskOutcome.FAILED);
        List<String> order = result.getTasks().stream().map(BuildTask::getPath).toList();
        assertTrue(order.indexOf(":" + independentRoot) > order.indexOf(":" + failedCompile),
                "独立目标的首节点应在真实编译业务失败后执行");
        Workspace run = onlyWorkspace(projectDir);
        assertTrue(result.getOutput().contains("AICL-EXECUTION-FIXTURE-NODE-FAILED"), "应由聚合任务报告业务失败");
        assertTrue(result.getOutput().contains(run.nodeId(OLDER, COMPILE)), "聚合诊断应标出实际故障节点");
        assertStates(run, true);
        assertProbeRecords(run, true);
    }

    @Test
    @DisplayName("不启用内部探针时，真实演练仍发布状态但不留下探针文件")
    void probesAreDisabledByDefault(@TempDir Path projectDir) throws IOException {
        writeProject(projectDir, "");

        runner(projectDir, BUILD_TASK).build();

        Workspace run = onlyWorkspace(projectDir);
        assertStates(run, false);
        assertEquals(List.of(), regularFiles(run.directory().resolve("probes")), "默认执行不应写探针文件");
    }

    @Test
    @DisplayName("配置缓存首次保存且次跑复用，两次各自发布状态和真实 Worker 证据")
    void cacheReuseRecordsWorkersInNewWorkspace(@TempDir Path projectDir) throws IOException {
        recordCacheInvocations(projectDir);
    }

    @Test
    @DisplayName("配置缓存首存和复用时，数据库、映射与编译节点应执行三种不同隔离的 Worker 并保持结果")
    void usesThreeFixedWorkerIsolationModes(@TempDir Path projectDir) throws IOException {
        for (Workspace run : recordCacheInvocations(projectDir)) {
            for (String version : VERSIONS) {
                assertWorkerIsolation(run, version);
                for (NodeType type : List.of(RESOLVE_DATABASE, RESOLVE_MAPPING, COMPILE)) {
                    assertEquals(referenceDigest(run, version, type), run.state(version, type).fixtureResultSha256(),
                            "隔离模式不能改变独立参考摘要：" + version + " / " + type + " / " + run.id());
                }
            }
        }
    }

    private static List<Workspace> recordCacheInvocations(Path projectDir) throws IOException {
        writeProject(projectDir, RECORD_PROBES);
        String[] arguments = {BUILD_TASK, "--configuration-cache"};

        BuildResult initial = runner(projectDir, arguments).build();
        assertTrue(initial.getOutput().contains("Configuration cache entry stored."), "首跑应保存配置缓存");
        Workspace first = onlyWorkspace(projectDir);
        assertStates(first, false);
        List<String> firstStates = normalizedStates(first);
        assertProbeRecords(first, false);

        BuildResult repeated = runner(projectDir, arguments).build();
        assertTrue(repeated.getOutput().contains("Reusing configuration cache.")
                        || repeated.getOutput().contains("Configuration cache entry reused."), "次跑应复用配置缓存");
        List<String> ids = planIds(projectDir);
        assertEquals(2, ids.size(), "两次调用应各自写出计划");
        assertTrue(ids.contains(first.id()), "次跑应保留首跑的计划");
        Workspace second = workspace(projectDir, ids.stream().filter(id -> !id.equals(first.id())).findFirst().orElseThrow());
        assertStates(second, false);
        assertEquals(firstStates, normalizedStates(second), "跨调用只归一化标识后，节点状态的字节应一致");
        assertProbeRecords(second, false);
        return List.of(first, second);
    }

    private static void writeProject(Path projectDir, String extra) throws IOException {
        writeSettings(projectDir, "");
        writeBuild(projectDir, validFixture(), VERSIONS, extra);
    }

    private static String expectedStatus(String version, NodeType type, boolean compileFailure) {
        if (type == REMAP) {
            return "NOT_PLANNED";
        }
        if (compileFailure && OLDER.equals(version)) {
            if (type == COMPILE) {
                return "FAILED";
            }
            if (COMPILE_FAILURE_BLOCKERS.containsKey(type)) {
                return "BLOCKED";
            }
        }
        return "SUCCEEDED";
    }

    private static void assertStates(Workspace run, boolean compileFailure) throws IOException {
        run.assertStateFiles(VERSIONS);
        for (String version : VERSIONS) {
            for (NodeType type : NodeType.values()) {
                NodeState state = run.state(version, type);
                String label = "：" + version + " / " + type;
                String status = expectedStatus(version, type, compileFailure);
                assertEquals(status, state.status(), "节点应发布准确业务状态" + label);
                List<String> blockers = "BLOCKED".equals(status) ? COMPILE_FAILURE_BLOCKERS.get(type).stream()
                        .map(blocker -> run.nodeId(version, blocker)).sorted().toList() : List.of();
                assertEquals(blockers, state.blockedBy(), "只列出排序后的实际直接阻断者" + label);
                if ("SUCCEEDED".equals(status)) {
                    assertNotNull(state.fixtureResultSha256(), "成功节点应有结果摘要" + label);
                    assertTrue(state.fixtureResultSha256().matches("[0-9a-f]{64}"), "结果摘要应为小写 SHA-256" + label);
                } else {
                    assertNull(state.fixtureResultSha256(), "非成功节点不应有结果摘要" + label);
                }
            }
            String databaseInput = "AICL-FIXTURE-NODE-v1\n" + run.nodeId(version, RESOLVE_DATABASE) + "\n";
            assertEquals(sha256(databaseInput.getBytes(UTF_8)), run.state(version, RESOLVE_DATABASE).fixtureResultSha256(),
                    "数据库节点的结果应匹配无前置条件的独立摘要公式：" + version);
        }
    }

    private static void assertProbeRecords(Workspace run, boolean compileFailure) throws IOException {
        Path probes = run.directory().resolve("probes");
        List<Path> expected = new ArrayList<>();
        for (String version : VERSIONS) {
            for (NodeType type : NodeType.values()) {
                String status = expectedStatus(version, type, compileFailure);
                if (!"SUCCEEDED".equals(status) && !"FAILED".equals(status)) {
                    continue;
                }
                Path node = probeDirectory(run, version, type);
                Path task = node.resolve("task");
                Path entered = node.resolve("entered");
                Path finished = node.resolve("finished");
                ProbeIdentity worker = readIdentity(entered);
                ProbeIdentity owner = readIdentity(task);
                assertTrue(Files.isRegularFile(finished), "Worker 必须完成实际工作：" + finished);
                assertEquals(0L, Files.size(finished), "完成标记应为空文件：" + finished);
                if (type == RESOLVE_DATABASE) {
                    assertEquals(owner.pid(), worker.pid(), "数据库 Worker 与任务应位于同一进程：" + version);
                    assertEquals(owner.marker(), worker.marker(), "数据库 Worker 与任务应共享探针类定义：" + version);
                }
                expected.addAll(List.of(task, entered, finished));
            }
        }
        assertEquals(expected.stream().sorted().toList(), regularFiles(probes),
                "每个可运行节点仅有一组完整记录；阻断、未计划节点不留探针文件");
    }

    private static void assertWorkerIsolation(Workspace run, String version) throws IOException {
        String label = "：" + version + " / " + run.id();
        Path database = probeDirectory(run, version, RESOLVE_DATABASE);
        ProbeIdentity baseline = readIdentity(database.resolve("task"));
        assertEquals(baseline, readIdentity(database.resolve("entered")),
                "数据库 Worker 应与任务共享进程和探针类定义" + label);

        Path mapping = probeDirectory(run, version, RESOLVE_MAPPING);
        ProbeIdentity mappingTask = readIdentity(mapping.resolve("task"));
        ProbeIdentity mappingWorker = readIdentity(mapping.resolve("entered"));
        assertEquals(baseline, mappingTask, "映射任务应与数据库任务共享进程和探针类定义" + label);
        assertEquals(mappingTask.pid(), mappingWorker.pid(), "映射 Worker 应与所属任务位于同一进程" + label);
        assertNotEquals(mappingTask.marker(), mappingWorker.marker(), "映射 Worker 应在隔离范围重新定义探针类" + label);

        Path compile = probeDirectory(run, version, COMPILE);
        ProbeIdentity compileTask = readIdentity(compile.resolve("task"));
        ProbeIdentity compileWorker = readIdentity(compile.resolve("entered"));
        assertEquals(baseline, compileTask, "编译任务应与数据库任务共享进程和探针类定义" + label);
        assertNotEquals(compileTask.pid(), compileWorker.pid(), "编译 Worker 应以独立进程运行" + label);
    }

    private static Path probeDirectory(Workspace run, String version, NodeType type) {
        Path slotToken = run.statePath(version, type).getParent().getFileName();
        return run.directory().resolve("probes").resolve(slotToken).resolve(type.name());
    }

    private static String referenceDigest(Workspace run, String version, NodeType type) {
        // 只从受检计划读取节点标识，按手写直接边递归计算，不使用已经写出的状态摘要。
        Map<String, String> inputs = new TreeMap<>();
        for (NodeType predecessor : ISOLATION_RESULT_PREDECESSORS.get(type)) {
            inputs.put(run.nodeId(version, predecessor), referenceDigest(run, version, predecessor));
        }
        StringBuilder canonical = new StringBuilder("AICL-FIXTURE-NODE-v1\n").append(run.nodeId(version, type)).append('\n');
        inputs.forEach((id, digest) -> canonical.append(id).append('=').append(digest).append('\n'));
        return sha256(canonical.toString().getBytes(UTF_8));
    }

    private static ProbeIdentity readIdentity(Path file) throws IOException {
        assertTrue(Files.isRegularFile(file), "可运行节点应留下 Worker 探针记录：" + file);
        String[] lines = Files.readString(file, UTF_8).split("\n", -1);
        assertEquals(3, lines.length, "单次记录只含进程标识和定义标记两行：" + file);
        assertEquals("", lines[2], "定义标记行应以换行结束：" + file);
        assertTrue(lines[0].matches("[1-9][0-9]*"), "首行应为实际进程的正整数标识：" + file);
        assertTrue(!lines[1].isBlank() && lines[1].indexOf('\r') < 0, "次行应有非空的类定义标记：" + file);
        return new ProbeIdentity(lines[0], lines[1]);
    }

    private static List<String> normalizedStates(Workspace run) throws IOException {
        List<String> normalized = new ArrayList<>();
        String invocationField = "\"planId\":\"" + run.id() + "\"";
        for (String version : VERSIONS) {
            for (NodeType type : NodeType.values()) {
                Path path = run.statePath(version, type);
                String state = Files.readString(path, UTF_8);
                assertTrue(state.contains(invocationField), "规范状态中应有本次调用标识：" + path);
                normalized.add(state.replace(invocationField, "\"planId\":\"normalized\""));
            }
        }
        return normalized;
    }

    private static void assertOutcome(BuildResult result, String taskName, TaskOutcome expected) {
        BuildTask task = result.task(":" + taskName);
        assertNotNull(task, "预期节点或聚合任务应实际执行：" + taskName);
        assertEquals(expected, task.getOutcome(), "Gradle 任务结果应符合预期：" + taskName);
    }

    private record ProbeIdentity(String pid, String marker) {
    }
}
