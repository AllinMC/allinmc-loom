package cn.allinmc.loom.gradle;

import static cn.allinmc.loom.gradle.LoomFixtureTestProject.BUILD_TASK;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.CHECK_TASK;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.EXECUTION_DIR;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.COMPILE;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.PACKAGE;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.PREPARE_DEVELOPMENT_CLASSPATH;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.RESOLVE_DATABASE;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.RESOLVE_MAPPING;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.VERIFY;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.nodeTask;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.onlyWorkspace;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.planIds;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.regularFiles;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.runner;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.validFixture;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.workspace;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.writeBuild;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.writeSettings;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeState;
import cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType;
import cn.allinmc.loom.gradle.LoomFixtureTestProject.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class LoomFixtureWorkerFailureTest {
    private static final String OLDER = "1.20.1";
    private static final String NEWER = "1.21.1";
    private static final List<String> BOTH = List.of(OLDER, NEWER);
    private static final String OLDER_ROOT = nodeTask(OLDER, RESOLVE_DATABASE);
    private static final String NEWER_ROOT = nodeTask(NEWER, RESOLVE_DATABASE);
    private static final String FAILED_COMPILE = nodeTask(OLDER, COMPILE);
    private static final String BUSINESS_FAILURE = "AICL-EXECUTION-FIXTURE-NODE-FAILED";
    private static final String STATE_INVALID = "AICL-EXECUTION-STATE-INVALID";
    private static final String PLAN_INVALID = "AICL-EXECUTION-PLAN-INVALID";
    private static final String EXIT_FILE = "fixture-failure-task-exited";
    private static final int EVENT_TIMEOUT_SECONDS = 120;

    @ParameterizedTest(name = "[{index}] 替换受检计划为 {0}，否则替换前置状态")
    @ValueSource(booleans = {true, false})
    @DisplayName("同次调用的双子项目即使计划与状态字节相同也不能混用实际路径")
    void rejectsIdenticalFilesFromAnotherProject(boolean replacePlan, @TempDir Path projectDir) throws IOException {
        String fixture = validFixture();
        Path donor = projectDir.resolve("donor");
        Path recipient = projectDir.resolve("recipient");
        String consumer = nodeTask(OLDER, RESOLVE_MAPPING);
        String donorNode = ":donor:" + OLDER_ROOT;
        String recipientNode = ":recipient:" + OLDER_ROOT;
        String predecessorField = nodeField(OLDER, RESOLVE_DATABASE);
        String relativePath = replacePlan ? "accepted-plan.json" : predecessorField.substring(1) + ".json";
        String setInput = replacePlan ? "acceptedPlan.set(foreign)" : "predecessorStates.setFrom(foreign)";
        writeSettings(projectDir, "include('donor', 'recipient')\n");
        writeBuild(donor, fixture, BOTH, "");
        writeBuild(recipient, fixture, BOTH, """
                def donorExecution = layout.projectDirectory.dir('../donor/%s')
                tasks.named('%s') {
                    dependsOn('%s', '%s')
                    def foreign = expectedPlanId.map { id -> donorExecution.file("${id}/%s") }
                    %s
                    fixtureProbe.set('RECORD')
                }
                """.formatted(EXECUTION_DIR, consumer, donorNode, recipientNode, relativePath, setInput));

        BuildResult result = runner(projectDir, ":recipient:" + BUILD_TASK, "--no-configuration-cache").buildAndFail();

        assertOutcome(result, ":donor:" + CHECK_TASK, TaskOutcome.SUCCESS);
        assertOutcome(result, ":recipient:" + CHECK_TASK, TaskOutcome.SUCCESS);
        assertOutcome(result, donorNode, TaskOutcome.SUCCESS);
        assertOutcome(result, recipientNode, TaskOutcome.SUCCESS);
        assertOutcome(result, ":recipient:" + consumer, TaskOutcome.FAILED);
        assertNotExecuted(result, ":recipient:" + BUILD_TASK);
        assertDiagnostic(result, STATE_INVALID, replacePlan ? "/acceptedPlan" : predecessorField);
        Workspace from = onlyWorkspace(donor);
        Workspace own = onlyWorkspace(recipient);
        assertEquals(own.id(), from.id(), "同一次构建的两个项目应共享本次调用标识");
        assertDistinctFilesWithSameBytes(own.directory().resolve("accepted-plan.json"),
                from.directory().resolve("accepted-plan.json"));
        assertDistinctFilesWithSameBytes(own.statePath(OLDER, RESOLVE_DATABASE), from.statePath(OLDER, RESOLVE_DATABASE));
        assertNoState(own, OLDER, RESOLVE_MAPPING);
        assertNoState(from, OLDER, RESOLVE_MAPPING);
        assertNoProbe(own, OLDER, RESOLVE_MAPPING);
        assertNoProbe(from, OLDER, RESOLVE_MAPPING);
    }

    @Test
    @DisplayName("绑定到同项目上次调用的受检计划应在提交 Worker 前失败且不改动旧计划")
    void rejectsAcceptedPlanFromPreviousInvocation(@TempDir Path projectDir) throws IOException {
        String fixture = validFixture();
        writeSettings(projectDir, "");
        writeBuild(projectDir, fixture, BOTH, "");
        runner(projectDir, BUILD_TASK).build();
        Workspace previous = onlyWorkspace(projectDir);
        Path previousPlan = previous.directory().resolve("accepted-plan.json");
        byte[] previousBytes = Files.readAllBytes(previousPlan);
        writeBuild(projectDir, fixture, BOTH, mustRunAfter(NEWER_ROOT, OLDER_ROOT) + """
                tasks.named('%s') {
                    acceptedPlan.set(layout.projectDirectory.file('%s/%s/accepted-plan.json'))
                    fixtureProbe.set('RECORD')
                }
                """.formatted(OLDER_ROOT, EXECUTION_DIR, previous.id()));

        BuildResult result = runner(projectDir, BUILD_TASK, "--max-workers=1").buildAndFail();

        assertOutcome(result, ":" + CHECK_TASK, TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + OLDER_ROOT, TaskOutcome.FAILED);
        assertNotExecuted(result, ":" + BUILD_TASK);
        assertDiagnostic(result, STATE_INVALID, "/acceptedPlan");
        assertEquals(2, planIds(projectDir).size(), "新的失败调用也应独立发布自己的计划");
        String newId = planIds(projectDir).stream().filter(id -> !id.equals(previous.id())).findFirst().orElseThrow();
        Workspace own = workspace(projectDir, newId);
        assertArrayEquals(previousBytes, Files.readAllBytes(previousPlan), "拒绝外调用计划不应改写旧计划");
        assertNoProbe(own, OLDER, RESOLVE_DATABASE);
        assertNoState(own, OLDER, RESOLVE_DATABASE);
    }

    @Test
    @DisplayName("计划检查成功后若受检计划被损坏，真实消费任务应失败且没有开始 Worker")
    void rejectsDamagedAcceptedPlanBeforeWorkerStarts(@TempDir Path projectDir) throws IOException {
        writeProject(projectDir, false, mustRunAfter(NEWER_ROOT, OLDER_ROOT) + probe(OLDER_ROOT, "RECORD", false) + """
                tasks.named('%s') {
                    doLast { task -> task.acceptedPlan.get().asFile.setText('{', 'UTF-8') }
                }
                """.formatted(CHECK_TASK));

        BuildResult result = runner(projectDir, BUILD_TASK, "--no-configuration-cache", "--max-workers=1").buildAndFail();

        assertOutcome(result, ":" + CHECK_TASK, TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + OLDER_ROOT, TaskOutcome.FAILED);
        assertNotExecuted(result, ":" + BUILD_TASK);
        assertDiagnostic(result, PLAN_INVALID, "/content");
        List<String> ids = planIds(projectDir);
        assertEquals(1, ids.size(), "应只产生一个调用工作区");
        Path directory = projectDir.resolve(EXECUTION_DIR).resolve(ids.get(0));
        assertEquals("{", Files.readString(directory.resolve("accepted-plan.json")), "检查后确实破坏了受检计划");
        assertTrue(regularFiles(directory.resolve("probes")).isEmpty(), "受检计划损坏时不应提交 Worker");
        assertTrue(regularFiles(directory.resolve("nodes")).isEmpty(), "受检计划损坏时不应产生任何业务状态");
    }

    @Test
    @DisplayName("节点输出属性换入工作区以外的文件时应在提交前失败且不写任何输出")
    void rejectsReboundOutputBeforeWorkerStarts(@TempDir Path projectDir) throws IOException {
        writeProject(projectDir, false, mustRunAfter(NEWER_ROOT, OLDER_ROOT) + """
                tasks.named('%s') {
                    output.set(layout.buildDirectory.file('unexpected-fixture-state.json'))
                    fixtureProbe.set('RECORD')
                }
                """.formatted(OLDER_ROOT));

        BuildResult result = runner(projectDir, BUILD_TASK, "--max-workers=1").buildAndFail();

        assertOutcome(result, ":" + CHECK_TASK, TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + OLDER_ROOT, TaskOutcome.FAILED);
        assertNotExecuted(result, ":" + BUILD_TASK);
        assertDiagnostic(result, STATE_INVALID, nodeField(OLDER, RESOLVE_DATABASE));
        Workspace run = onlyWorkspace(projectDir);
        assertNoState(run, OLDER, RESOLVE_DATABASE);
        assertNoProbe(run, OLDER, RESOLVE_DATABASE);
        assertTrue(Files.notExists(projectDir.resolve("build/unexpected-fixture-state.json"), NOFOLLOW_LINKS),
                "不得写入重绑的外部输出位置");
    }

    @ParameterizedTest(name = "[{index}] 输出是符号链接 = {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("Worker 原子发布应拒绝已占用输出，不覆盖普通文件、不跟随符号链接且不清理其他暂存")
    void neverOverwritesExistingOutput(boolean symbolicLink, @TempDir Path projectDir) throws Exception {
        writeProject(projectDir, false, mustRunAfter(NEWER_ROOT, OLDER_ROOT) + probe(OLDER_ROOT, "HOLD", false));

        try (HoldingBuild build = new HoldingBuild(projectDir, BUILD_TASK, "--max-workers=1")) {
            Workspace run = build.awaitWorkspace();
            Path probe = build.observe(run, OLDER, RESOLVE_DATABASE);
            build.awaitFile(probe.resolve("entered"));
            Path output = run.statePath(OLDER, RESOLVE_DATABASE);
            assertNoState(run, OLDER, RESOLVE_DATABASE);
            Files.createDirectories(output.getParent());
            Path otherStaging = Files.writeString(output.resolveSibling("allinmc-fixture-other.tmp"), "独立暂存", CREATE_NEW);
            Path original;
            if (symbolicLink) {
                original = Files.writeString(projectDir.resolve("untouched-fixture-state"), "已有内容", CREATE_NEW);
                Files.createSymbolicLink(output, original.toAbsolutePath());
            } else {
                original = Files.writeString(output, "已有内容", CREATE_NEW);
            }
            release(probe);
            BuildResult result = build.awaitResult();

            assertOutcome(result, ":" + OLDER_ROOT, TaskOutcome.FAILED);
            assertNotExecuted(result, ":" + BUILD_TASK);
            assertDiagnostic(result, STATE_INVALID, nodeField(OLDER, RESOLVE_DATABASE));
            assertEquals("已有内容", Files.readString(original), "原子拒绝不应损坏占用文件或链接目标");
            assertEquals(symbolicLink, Files.isSymbolicLink(output), "发布失败不应更改已有输出的文件类型");
            if (symbolicLink) {
                assertEquals(original.toAbsolutePath(), Files.readSymbolicLink(output), "发布不得替换预置的链接");
            }
            assertEquals("独立暂存", Files.readString(otherStaging), "不得清理不属于本次发布的暂存文件");
            try (Stream<Path> entries = Files.list(output.getParent())) {
                assertEquals(Set.of(output, otherStaging), Set.copyOf(entries.toList()), "拒绝发布后不应留下额外成品或暂存");
            }
            assertTrue(Files.notExists(probe.resolve("finished")), "写出未完成时 Worker 不应留下完成记录");
        }
    }

    @ParameterizedTest(name = "[{index}] DSL 主动失败 = {0}，Gradle 失败后继续 = {1}")
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    @DisplayName("预期故障同时遵守实际 DSL 与 Gradle 继续策略，而非相反的规划快照")
    void expectedFailureFollowsDslAndGradleContinue(boolean failFast, boolean keepGoing, @TempDir Path projectDir)
            throws IOException {
        String packageTask = nodeTask(OLDER, PACKAGE);
        String script = probe(FAILED_COMPILE, "RECORD", true) + probe(packageTask, "RECORD", false)
                + probe(NEWER_ROOT, "RECORD", false) + mustRunAfter(NEWER_ROOT, FAILED_COMPILE);
        writeProject(projectDir, failFast, script);
        List<String> arguments = new ArrayList<>(List.of(BUILD_TASK, "--max-workers=1"));
        if (keepGoing) {
            arguments.add("--continue");
        }

        BuildResult result = runner(projectDir, arguments.toArray(String[]::new)).buildAndFail();

        assertOutcome(result, ":" + CHECK_TASK, TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + FAILED_COMPILE, failFast ? TaskOutcome.FAILED : TaskOutcome.SUCCESS);
        Workspace run = onlyWorkspace(projectDir);
        String failingId = run.nodeId(OLDER, COMPILE);
        NodeState state = run.state(OLDER, COMPILE);
        assertEquals(new NodeState("FAILED", List.of(), null), state, "预期失败应发布无摘要的同格式失败状态");
        assertTrue(result.getOutput().contains(BUSINESS_FAILURE), "构建结果应包含预期演练失败码");
        assertTrue(result.getOutput().contains(failingId), "预期失败诊断应包含甲的实际节点标识");
        assertProcessWorker(probeDirectory(run, OLDER, COMPILE));
        assertNoProbe(run, OLDER, PACKAGE);
        if (failFast) {
            assertTrue(result.getOutput().contains("failFast"), "主动失败诊断应说明执行策略");
            assertDependentDidNotRun(result, run);
        } else {
            assertOutcome(result, ":" + BUILD_TASK, TaskOutcome.FAILED);
            assertOutcome(result, ":" + packageTask, TaskOutcome.SUCCESS);
            assertOutcome(result, ":" + nodeTask(OLDER, VERIFY), TaskOutcome.SUCCESS);
            String packageId = run.nodeId(OLDER, PACKAGE);
            List<String> packageInputs = directPredecessors(run, packageId);
            assertTrue(packageInputs.contains(failingId), "该 fixture 应使甲编译成为打包的实际直接前置");
            assertEquals(new NodeState("BLOCKED", packageInputs, null), run.state(OLDER, PACKAGE),
                    "打包只能记录实际直接失败或被阻断的前置");
            assertEquals(new NodeState("BLOCKED", List.of(packageId), null), run.state(OLDER, VERIFY),
                    "验证只能记录实际直接前置，不能越过打包反报编译故障");
        }
        if (!failFast || keepGoing) {
            assertOutcome(result, ":" + NEWER_ROOT, TaskOutcome.SUCCESS);
            assertAfter(result, ":" + FAILED_COMPILE, ":" + NEWER_ROOT);
            assertOutcome(result, ":" + nodeTask(NEWER, VERIFY), TaskOutcome.SUCCESS);
            assertSucceeded(run, NEWER, RESOLVE_DATABASE);
            assertSucceeded(run, NEWER, VERIFY);
            assertTrue(Files.isRegularFile(probeDirectory(run, NEWER, RESOLVE_DATABASE).resolve("finished")),
                    "乙应完成真实工作，而不只是 Gradle 任务成功");
        } else {
            assertNotExecuted(result, ":" + NEWER_ROOT);
            assertNoProbe(run, NEWER, RESOLVE_DATABASE);
            assertNoState(run, NEWER, RESOLVE_DATABASE);
        }
    }

    @Test
    @DisplayName("主动失败后 Gradle finalizer 确认甲任务退出，已入场的独立乙仍能写出完成状态")
    void inFlightWorkerSurvivesIndependentFailFastTask(@TempDir Path projectDir) throws Exception {
        String script = probe(FAILED_COMPILE, "HOLD", true) + probe(NEWER_ROOT, "HOLD", false) + """
                def ready = tasks.register('prepareFixtureFailureRendezvous') {
                    dependsOn('%s', '%s')
                }
                def exitFile = layout.buildDirectory.file('%s').get().asFile
                def exited = tasks.register('recordFixtureFailureTaskExit') {
                    outputs.file(exitFile)
                    doLast { java.nio.file.Files.createFile(exitFile.toPath()) }
                }
                tasks.named('%s') { dependsOn(ready); finalizedBy(exited) }
                tasks.named('%s') { dependsOn(ready) }
                """.formatted(CHECK_TASK, nodeTask(OLDER, PREPARE_DEVELOPMENT_CLASSPATH), EXIT_FILE, FAILED_COMPILE, NEWER_ROOT);
        writeProject(projectDir, true, script);

        try (HoldingBuild build = new HoldingBuild(projectDir, BUILD_TASK, "--configuration-cache", "--max-workers=6")) {
            Workspace run = build.awaitWorkspace();
            Path bad = build.observe(run, OLDER, COMPILE);
            Path independent = build.observe(run, NEWER, RESOLVE_DATABASE);
            Path taskExited = projectDir.resolve("build").resolve(EXIT_FILE);
            run.nodeId(OLDER, COMPILE);
            run.nodeId(NEWER, RESOLVE_DATABASE);
            build.awaitFile(independent.resolve("entered"));
            build.awaitFile(bad.resolve("entered"));
            assertTrue(Files.notExists(bad.resolve("release")), "双 Worker 入场前不应放行故障 Worker");
            assertTrue(Files.notExists(independent.resolve("release")), "双 Worker 入场前不应放行独立 Worker");
            assertTrue(Files.notExists(taskExited), "甲仍在会合时 finalizer 不应提前记录任务退出");
            release(bad);
            build.awaitFile(taskExited);
            assertEquals("FAILED", run.state(OLDER, COMPILE).status(), "甲的 Gradle 任务退出前应已完整发布失败状态");
            assertTrue(Files.notExists(independent.resolve("finished")), "甲任务已退出时乙仍应停在放行点");
            assertNoState(run, NEWER, RESOLVE_DATABASE);
            release(independent);
            BuildResult result = build.awaitResult();

            assertOutcome(result, ":" + CHECK_TASK, TaskOutcome.SUCCESS);
            assertOutcome(result, ":" + FAILED_COMPILE, TaskOutcome.FAILED);
            assertOutcome(result, ":recordFixtureFailureTaskExit", TaskOutcome.SUCCESS);
            assertOutcome(result, ":" + NEWER_ROOT, TaskOutcome.SUCCESS);
            assertDependentDidNotRun(result, run);
            assertSucceeded(run, NEWER, RESOLVE_DATABASE);
            assertTrue(Files.isRegularFile(independent.resolve("finished")), "甲退出后，已入场且获放行的乙仍应完成实际 Worker");
        }
    }

    @ParameterizedTest(name = "[{index}] DSL 主动失败 = {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("真实进程 Worker 异常应传播原始原因、不发布业务失败且释放逻辑槽和进程槽")
    void crashedProcessReturnsBothSlotsWithoutPublishingBusinessState(boolean failFast, @TempDir Path projectDir)
            throws IOException {
        String goodCompile = nodeTask(NEWER, COMPILE);
        String script = "loom { execution { maxWorkers.set(1); maxProcesses.set(1) } }\n"
                + probe(FAILED_COMPILE, "CRASH", false) + probe(goodCompile, "RECORD", false)
                + mustRunAfter(NEWER_ROOT, FAILED_COMPILE);
        writeProject(projectDir, failFast, script);

        BuildResult result = runner(projectDir, BUILD_TASK, "--configuration-cache", "--max-workers=6", "--continue",
                "--stacktrace").buildAndFail();

        assertOutcome(result, ":" + CHECK_TASK, TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + FAILED_COMPILE, TaskOutcome.FAILED);
        Workspace run = onlyWorkspace(projectDir);
        run.nodeId(OLDER, COMPILE);
        assertDependentDidNotRun(result, run);
        assertNoState(run, OLDER, COMPILE);
        assertTrue(regularFiles(run.directory().resolve("nodes")).stream()
                .allMatch(path -> path.getFileName().toString().endsWith(".json")), "进程意外不应留下部分文件");
        assertTrue(result.getOutput().contains("java.lang.IllegalStateException: 测试专用 Worker 意外失败"),
                "应保留真实 Worker 原因，而不是用业务失败替代");
        assertFalse(result.getOutput().contains(BUSINESS_FAILURE), "任一策略都不应包装进程异常为 fixture 业务失败");
        Path badProbe = probeDirectory(run, OLDER, COMPILE);
        assertProcessWorker(badProbe);
        assertTrue(Files.notExists(badProbe.resolve("finished")), "意外中断的 Worker 不应留下完成记录");
        assertAfter(result, ":" + FAILED_COMPILE, ":" + NEWER_ROOT);
        assertOutcome(result, ":" + goodCompile, TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + nodeTask(NEWER, VERIFY), TaskOutcome.SUCCESS);
        assertSucceeded(run, NEWER, COMPILE);
        assertSucceeded(run, NEWER, VERIFY);
        Path goodProbe = probeDirectory(run, NEWER, COMPILE);
        assertProcessWorker(goodProbe);
        assertTrue(Files.isRegularFile(goodProbe.resolve("finished")), "甲实际失败后乙仍能使用回收的逻辑槽和进程槽完成");
    }

    private static void writeProject(Path projectDir, boolean failFast, String script) throws IOException {
        writeSettings(projectDir, "");
        String fixture = validFixture();
        String snapshot = "\"failFast\": true";
        assertTrue(fixture.contains(snapshot), "原 fixture 快照应开启 failFast，才能检验与 DSL 策略相反的输入");
        if (failFast) {
            fixture = fixture.replace(snapshot, "\"failFast\": false");
            script = "loom { execution { failFast.set(true) } }\n" + script;
        }
        writeBuild(projectDir, fixture, BOTH, script);
    }

    private static String probe(String task, String mode, boolean fail) {
        return """
                tasks.named('%s') { fixtureProbe.set('%s'); fixtureFailure.set(%s) }
                """.formatted(task, mode, fail);
    }

    private static String mustRunAfter(String task, String earlier) {
        return "tasks.named('%s') { mustRunAfter('%s') }\n".formatted(task, earlier);
    }

    private static String nodeField(String version, NodeType type) {
        return "/nodes/" + nodeTask(version, type).split("_", 3)[1] + "/" + type.name();
    }

    private static Path probeDirectory(Workspace run, String version, NodeType type) {
        return run.directory().resolve("probes").resolve(run.statePath(version, type).getParent().getFileName()).resolve(type.name());
    }

    private static void assertDistinctFilesWithSameBytes(Path own, Path foreign) throws IOException {
        assertFalse(Files.isSameFile(own, foreign), "两个独立项目应有不同的物理文件");
        assertArrayEquals(Files.readAllBytes(own), Files.readAllBytes(foreign), "同一调用的相同 fixture 应产生完全相同的字节");
    }

    private static void assertDiagnostic(BuildResult result, String code, String field) {
        assertTrue(result.getOutput().contains("code=" + code + " field=" + field + " message="),
                () -> "应按实际失败边界报告原有错误码与字段：" + code + " / " + field + "\n" + result.getOutput());
        assertFalse(result.getOutput().contains(BUSINESS_FAILURE), "绑定或发布异常不应报告为预期业务失败");
    }

    private static void assertOutcome(BuildResult result, String path, TaskOutcome outcome) {
        BuildTask task = result.task(path);
        assertNotNull(task, () -> "应存在 Gradle 任务结果：" + path + "\n" + result.getOutput());
        assertEquals(outcome, task.getOutcome(), "Gradle 任务结果应符合预期：" + path);
    }

    private static void assertNotExecuted(BuildResult result, String path) {
        BuildTask task = result.task(path);
        assertTrue(task == null || task.getOutcome() == TaskOutcome.SKIPPED, "Gradle 不应执行该任务：" + path);
    }

    private static void assertAfter(BuildResult result, String earlier, String later) {
        List<String> order = result.getTasks().stream().map(BuildTask::getPath).toList();
        assertTrue(order.indexOf(earlier) >= 0 && order.indexOf(later) > order.indexOf(earlier),
                "测试的先后约束应使乙实际在甲结束后执行：" + order);
    }

    private static List<String> directPredecessors(Workspace run, String nodeId) {
        return run.planItems("edges").stream()
                .map(item -> assertInstanceOf(Map.class, item, "计划依赖边应为对象"))
                .filter(edge -> nodeId.equals(edge.get("to")))
                .map(edge -> assertInstanceOf(String.class, edge.get("from"), "计划依赖边应声明前置标识"))
                .sorted().toList();
    }

    private static void assertDependentDidNotRun(BuildResult result, Workspace run) {
        for (NodeType type : List.of(PACKAGE, VERIFY)) {
            run.nodeId(OLDER, type);
            assertNotExecuted(result, ":" + nodeTask(OLDER, type));
            assertNoState(run, OLDER, type);
        }
        assertNotExecuted(result, ":" + BUILD_TASK);
    }

    private static void assertNoState(Workspace run, String version, NodeType type) {
        Path state = run.statePath(version, type);
        assertTrue(Files.notExists(state, NOFOLLOW_LINKS), "不得发布节点业务状态或部分成品：" + state);
    }

    private static void assertNoProbe(Workspace run, String version, NodeType type) throws IOException {
        Path directory = probeDirectory(run, version, type);
        assertTrue(regularFiles(directory).isEmpty(), "未执行的节点不应留下 Worker 提交或入场记录：" + directory);
    }

    private static void assertSucceeded(Workspace run, String version, NodeType type) throws IOException {
        NodeState state = run.state(version, type);
        assertEquals("SUCCEEDED", state.status(), "状态应证明节点实际演练成功：" + version + " / " + type);
        assertEquals(List.of(), state.blockedBy(), "已完成的节点没有阻断者");
        assertNotNull(state.fixtureResultSha256(), "已完成的节点应发布演练摘要");
        assertTrue(state.fixtureResultSha256().matches("[0-9a-f]{64}"), "演练摘要应为小写 SHA-256");
    }

    private static void assertProcessWorker(Path directory) throws IOException {
        assertNotEquals(readPid(directory.resolve("task")), readPid(directory.resolve("entered")),
                "COMPILE 的真实 Worker 必须与所属 Gradle 任务在不同 JVM：" + directory);
    }

    private static String readPid(Path file) throws IOException {
        assertTrue(Files.isRegularFile(file), "应有真实探针记录：" + file);
        List<String> lines = Files.readAllLines(file);
        assertEquals(2, lines.size(), "真实探针记录应有进程身份和定义标记两行：" + file);
        assertTrue(lines.get(0).matches("[1-9][0-9]*") && !lines.get(1).isBlank(), "进程身份与定义标记应有效：" + file);
        return lines.get(0);
    }

    private static void release(Path probe) throws IOException {
        Files.createDirectories(probe);
        try {
            Files.createFile(probe.resolve("release"));
        } catch (FileAlreadyExistsException ignored) {
            // 测试异常退出时会再次尝试放行，已有信号无需覆盖。
        }
    }

    private static final class HoldingBuild implements AutoCloseable {
        private final Path projectDir;
        private final Set<Path> held = new LinkedHashSet<>();
        private final ExecutorService executor = Executors.newSingleThreadExecutor();
        private final Future<BuildResult> result;

        private HoldingBuild(Path projectDir, String... arguments) {
            this.projectDir = projectDir;
            result = executor.submit(() -> runner(projectDir, arguments).buildAndFail());
        }

        private Workspace awaitWorkspace() throws Exception {
            await("调用计划发布：" + projectDir, () -> visiblePlanIds().size() == 1);
            String planId = visiblePlanIds().get(0);
            awaitFile(projectDir.resolve(EXECUTION_DIR).resolve(planId).resolve("accepted-plan.json"));
            return workspace(projectDir, planId);
        }

        private List<String> visiblePlanIds() throws IOException {
            try {
                return planIds(projectDir);
            } catch (UncheckedIOException exception) {
                // 原子发布时，目录遍历可能刚好看到随后被移动的暂存文件。
                if (exception.getCause() instanceof NoSuchFileException) {
                    return List.of();
                }
                throw exception;
            }
        }

        private Path observe(Workspace run, String version, NodeType type) {
            Path probe = probeDirectory(run, version, type);
            held.add(probe);
            return probe;
        }

        private void awaitFile(Path path) throws Exception {
            await("事件文件：" + path, () -> Files.isRegularFile(path));
        }

        private void await(String event, Callable<Boolean> observed) throws Exception {
            long deadline = System.nanoTime() + SECONDS.toNanos(EVENT_TIMEOUT_SECONDS);
            while (!observed.call()) {
                if (result.isDone()) {
                    BuildResult finished = result.get();
                    assertTrue(observed.call(), () -> "构建提前结束，未看到" + event + "\n" + finished.getOutput());
                    return;
                }
                assertTrue(System.nanoTime() - deadline < 0, "等待超时，未看到" + event);
                Thread.sleep(20);
            }
        }

        private BuildResult awaitResult() throws Exception {
            return result.get(EVENT_TIMEOUT_SECONDS, SECONDS);
        }

        @Override
        public void close() throws IOException, InterruptedException {
            try {
                if (!result.isDone()) {
                    if (held.isEmpty()) {
                        // 即使测试在拿到工作区对象前失败，也尽量放行已经留下证据的 Worker。
                        for (String id : visiblePlanIds()) {
                            Path probes = projectDir.resolve(EXECUTION_DIR).resolve(id).resolve("probes");
                            for (Path marker : regularFiles(probes)) {
                                String name = marker.getFileName().toString();
                                if ("task".equals(name) || "entered".equals(name)) {
                                    held.add(marker.getParent());
                                }
                            }
                        }
                    }
                    IOException failure = null;
                    for (Path probe : held) {
                        try {
                            release(probe);
                        } catch (IOException exception) {
                            if (failure == null) {
                                failure = exception;
                            } else {
                                failure.addSuppressed(exception);
                            }
                        }
                    }
                    if (failure != null) {
                        throw failure;
                    }
                }
            } finally {
                executor.shutdown();
                try {
                    if (!executor.awaitTermination(EVENT_TIMEOUT_SECONDS + 5, SECONDS)) {
                        fail("放行后构建没有在限时内退出：" + projectDir);
                    }
                } finally {
                    executor.shutdownNow();
                }
            }
        }
    }
}
