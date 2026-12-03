package cn.allinmc.loom.gradle;

import static cn.allinmc.loom.gradle.LoomFixtureTestProject.BUILD_TASK;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.CHECK_TASK;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.EXECUTION_DIR;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.COMPILE;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.PREPARE_DEVELOPMENT_CLASSPATH;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.RESOLVE_DATABASE;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType.RESOLVE_MAPPING;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.nodeTask;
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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType;
import cn.allinmc.loom.gradle.LoomFixtureTestProject.Workspace;
import cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.Candidate;
import cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.Probe;
import cn.allinmc.loom.gradle.LoomFixtureWorkerRendezvous.Scope;
import groovy.json.JsonOutput;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("实际 fixture Worker 的并发配额与缓存作用域")
class LoomFixtureWorkerBudgetTest {
    private static final String OLDER = VERSIONS.get(0);
    private static final String NEWER = VERSIONS.get(1);
    private static final Pair DATABASES = new Pair(RESOLVE_DATABASE, RESOLVE_DATABASE);
    private static final Pair COMPILES = new Pair(COMPILE, COMPILE);
    private static final Pair MIXED = new Pair(COMPILE, RESOLVE_DATABASE);
    private static final String SENTINEL_TASK = "fixtureBudgetSentinel";
    private static final String CHECKPOINT = "budget-sentinel";
    private static final String SENTINEL = """
            abstract class FixtureBudgetSentinel extends DefaultTask {
                @org.gradle.api.tasks.InputFile
                @org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.NONE)
                abstract org.gradle.api.file.RegularFileProperty getCheckedPlan()

                @org.gradle.api.tasks.Input
                abstract org.gradle.api.provider.ListProperty<String> getProbeDirectories()

                @org.gradle.api.tasks.OutputFile
                File getCheckpoint() {
                    new File(getCheckedPlan().get().asFile.parentFile, '%s')
                }

                @org.gradle.api.tasks.TaskAction
                void markProgress() {
                    File checkpoint = getCheckpoint()
                    File workspace = checkpoint.parentFile
                    long deadline = System.nanoTime() + java.time.Duration.ofSeconds(110).toNanos()
                    while (!getProbeDirectories().get().any { new File(workspace, it + '/entered').isFile() }) {
                        if (System.nanoTime() >= deadline) {
                            throw new GradleException('哨兵没有等到候选 WorkAction 入场：' + workspace)
                        }
                        Thread.sleep(25)
                    }
                    java.nio.file.Files.createFile(checkpoint.toPath())
                }
            }
            def checkedPlanForSentinel = tasks.named('%s').get().acceptedPlan
            def sentinel = tasks.register('%s', FixtureBudgetSentinel) {
                dependsOn(fixtureBudgetReady)
                checkedPlan.set(checkedPlanForSentinel)
                probeDirectories.set(%s)
            }
            tasks.named('%s') { dependsOn(sentinel) }
            """;

    @Test
    @DisplayName("双目标逻辑上限取实际 DSL，且不突破 Gradle 自身单 worker 限制")
    void logicalBudgetFollowsDslAndGradleLimit(@TempDir Path projectDir) throws Exception {
        writeSettings(projectDir, "");
        String input = fixture(VERSIONS, false, 1, 1, false);
        var two = new Budget(true, 2, 2);
        configure(projectDir, input, two, DATABASES, true);
        Trial first = runPair(projectDir, DATABASES, true, 6);
        assertCacheStored(first.result());
        Trial reused = runPair(projectDir, DATABASES, true, 6);
        assertCacheReused(reused.result());
        assertEquivalentStates(first.workspace(), reused.workspace());

        configure(projectDir, input, new Budget(true, 1, 2), DATABASES, true);
        Trial changed = runPair(projectDir, DATABASES, false, 6);
        assertCacheStored(changed.result());
        assertEquivalentStates(reused.workspace(), changed.workspace());

        configure(projectDir, input, new Budget(false, 2, 2), DATABASES, true);
        runPair(projectDir, DATABASES, false, 6);
        configure(projectDir, input, two, DATABASES, false);
        runPair(projectDir, DATABASES, false, 1);
    }

    @Test
    @DisplayName("进程上限只额外约束两个 COMPILE，普通与混合 Worker 仍可用独立逻辑槽")
    void processBudgetIsAdditionalToLogicalBudget(@TempDir Path projectDir) throws Exception {
        writeSettings(projectDir, "");
        String input = fixture(VERSIONS, true, 8, 3, false);
        var twoLogicalOneProcess = new Budget(true, 2, 1);
        configure(projectDir, input, new Budget(true, 2, 2), COMPILES, true);
        runPair(projectDir, COMPILES, true, 6);
        configure(projectDir, input, twoLogicalOneProcess, COMPILES, true);
        runPair(projectDir, COMPILES, false, 6);
        configure(projectDir, input, twoLogicalOneProcess, DATABASES, true);
        runPair(projectDir, DATABASES, true, 6);
        configure(projectDir, input, new Budget(true, 1, 2), MIXED, true);
        runPair(projectDir, MIXED, false, 6);
        configure(projectDir, input, twoLogicalOneProcess, MIXED, true);
        runPair(projectDir, MIXED, true, 6);
    }

    @ParameterizedTest(name = "{0} 为 {1}、parallel 为 {2}、fixture 为 {3} 时应拒绝执行")
    @CsvSource({
        "maxWorkers, 0, true, FULL", "maxWorkers, -2, false, FULL",
        "maxWorkers, 0, false, EMPTY", "maxWorkers, -2, true, BASE",
        "maxProcesses, 0, true, FULL", "maxProcesses, -2, false, FULL",
        "maxProcesses, -2, true, EMPTY", "maxProcesses, 0, false, BASE"
    })
    @DisplayName("无效配额应拒绝演练且不产生执行证据，但不影响独立规划和帮助")
    void invalidFixtureBudgetDoesNotAffectStandalonePlan(String field, int value, boolean parallel,
            InputVariant variant, @TempDir Path projectDir) throws IOException {
        List<String> versions = switch (variant) {
            case FULL -> VERSIONS;
            case EMPTY -> List.of();
            case BASE -> List.of(NEWER);
        };
        var budget = new Budget(parallel, field.equals("maxWorkers") ? value : 2, field.equals("maxProcesses") ? value : 2);
        writeSettings(projectDir, "");
        writeBuild(projectDir, fixture(versions, true, 8, 3, variant == InputVariant.BASE), versions, budget.script() + RECORD_NODES);

        if (variant == InputVariant.FULL && !parallel && field.equals("maxProcesses")) {
            BuildResult help = runner(projectDir, "help", "--max-workers=6").build();
            assertOutcome(help, ":help", TaskOutcome.SUCCESS);
            assertTrue(planIds(projectDir).isEmpty(), "仅查看帮助不应产出计划");
            assertTrue(regularFiles(projectDir.resolve(EXECUTION_DIR)).isEmpty(), "仅查看帮助不应产生执行证据");
        }

        BuildResult rejected = runner(projectDir, BUILD_TASK, "--max-workers=6").buildAndFail();
        String output = rejected.getOutput();
        assertTrue(output.contains("AICL-EXECUTION-POLICY-INVALID"), () -> "无效配额应报固定诊断：\n" + output);
        assertTrue(output.contains("loom.execution." + field), () -> "无效配额应报精确 DSL 字段：\n" + output);
        assertTrue(regularFiles(projectDir.resolve(EXECUTION_DIR)).isEmpty(), "无效配额不应产生任何执行证据");

        List<String> originalIds = planIds(projectDir);
        BuildResult planOnly = runner(projectDir, "loomPlan", "--max-workers=6").build();
        assertOutcome(planOnly, ":loomPlan", TaskOutcome.SUCCESS);
        List<String> newIds = planIds(projectDir).stream().filter(id -> !originalIds.contains(id)).toList();
        assertEquals(1, newIds.size(), "独立规划应实际产出合法的新调用计划");
        if (variant != InputVariant.FULL) {
            Path plan = projectDir.resolve("build/allinmc-loom/plans").resolve(newIds.get(0)).resolve("build-plan.json");
            String published = Files.readString(plan);
            assertFalse(published.contains("\"type\":\"COMPILE\""), "对照计划实际不应选择 COMPILE");
            assertEquals(variant == InputVariant.EMPTY, published.contains("\"nodes\":[]"), "只在空请求下生成空计划");
        }
        assertTrue(regularFiles(projectDir.resolve(EXECUTION_DIR)).isEmpty(), "仅规划不得发布受检计划或节点证据");
    }

    @Test
    @DisplayName("不设置配额时双目标仍使用默认值并完成三种 Worker 模式")
    void defaultBudgetSucceeds(@TempDir Path projectDir) throws IOException {
        writeSettings(projectDir, "");
        writeBuild(projectDir, fixture(VERSIONS, false, 1, 1, false), VERSIONS, RECORD_NODES);
        BuildResult result = runner(projectDir, BUILD_TASK, "--max-workers=6").build();
        Workspace workspace = onlyWorkspace(projectDir);
        assertSuccessfulRun(result, "", workspace, List.of());
    }

    @Test
    @DisplayName("隔离子项目分别限流，配置缓存重用后仍有不同调用工作区和真实三模式证据")
    void isolatedProjectsKeepIndependentBudgetsOnCacheReuse(@TempDir Path projectDir) throws Exception {
        writeSettings(projectDir, "include ':one', ':two'\n");
        Path one = projectDir.resolve("one");
        Path two = projectDir.resolve("two");
        String input = fixture(VERSIONS, false, 1, 1, false);
        configure(one, input, new Budget(true, 1, 1), DATABASES, true);
        configure(two, input, new Budget(true, 2, 2), DATABASES, true);

        IsolatedTrial first = runIsolatedProjects(projectDir, one, two);
        assertCacheStored(first.result());
        IsolatedTrial reused = runIsolatedProjects(projectDir, one, two);
        assertCacheReused(reused.result());
        assertEquivalentStates(first.one(), reused.one());
        assertEquivalentStates(first.two(), reused.two());
        assertTrue(planIds(projectDir).isEmpty(), "根项目不应代写两个子项目的计划");
        assertTrue(regularFiles(projectDir.resolve(EXECUTION_DIR)).isEmpty(), "根项目不应代写两个子项目的执行证据");
    }

    private static Trial runPair(Path projectDir, Pair pair, boolean overlaps, int gradleWorkers) throws Exception {
        var runner = runner(projectDir, BUILD_TASK, "--configuration-cache", "--max-workers=" + gradleWorkers);
        try (var control = new LoomFixtureWorkerRendezvous()) {
            Scope scope = control.watch(projectDir, pair.candidates());
            var build = control.start(pair.toString(), runner, true);
            Probe first;
            if (overlaps) {
                List<Probe> both = enteredTogether(control, scope);
                first = both.get(0);
                for (Probe probe : both) {
                    probe.release();
                }
            } else {
                first = onlyFirst(control, scope);
                if (gradleWorkers > 1) {
                    awaitCheckpoint(control, first);
                }
                releaseInOrder(control, scope, first);
            }
            BuildResult result = build.result();
            Workspace workspace = workspace(projectDir, first.id());
            assertSuccessfulRun(result, "", workspace, pair.candidates());
            if (gradleWorkers > 1) {
                assertOutcome(result, ":" + SENTINEL_TASK, TaskOutcome.SUCCESS);
            }
            return new Trial(result, workspace);
        }
    }

    private static IsolatedTrial runIsolatedProjects(Path projectDir, Path one, Path two) throws Exception {
        var runner = runner(projectDir, ":one:" + BUILD_TASK, ":two:" + BUILD_TASK,
                "--isolated-projects", "--configuration-cache", "--max-workers=6");
        try (var control = new LoomFixtureWorkerRendezvous()) {
            Scope oneScope = control.watch(one, DATABASES.candidates());
            Scope twoScope = control.watch(two, DATABASES.candidates());
            var build = control.start("两个隔离子项目", runner, true);
            Probe oneFirst = onlyFirst(control, oneScope);
            List<Probe> twoBoth = enteredTogether(control, twoScope);
            awaitCheckpoint(control, oneFirst);
            oneFirst.assertHeld();
            assertEquals(List.of(oneFirst), oneScope.entered(), ":one 应在 :two 的两项在途时仍保持本项目单槽");
            for (Probe probe : twoBoth) {
                probe.assertHeld();
                assertNotEquals(oneFirst.workspace(), probe.workspace(), "同次调用的子项目也应各用自己的目录");
                probe.release();
            }
            releaseInOrder(control, oneScope, oneFirst);
            BuildResult result = build.result();
            Workspace oneRun = workspace(one, oneFirst.id());
            Workspace twoRun = workspace(two, twoBoth.get(0).id());
            assertSuccessfulRun(result, ":one", oneRun, DATABASES.candidates());
            assertSuccessfulRun(result, ":two", twoRun, DATABASES.candidates());
            assertOutcome(result, ":one:" + SENTINEL_TASK, TaskOutcome.SUCCESS);
            assertOutcome(result, ":two:" + SENTINEL_TASK, TaskOutcome.SUCCESS);
            return new IsolatedTrial(result, oneRun, twoRun);
        }
    }

    private static List<Probe> enteredTogether(LoomFixtureWorkerRendezvous control, Scope scope) throws Exception {
        List<Probe> both = control.await("同项目两项 WorkAction 均进入", scope::entered, probes -> probes.size() >= 2);
        assertEquals(2, both.size(), "该次只安排两个 HOLD 候选");
        assertEquals(both.get(0).id(), both.get(1).id(), "同项目候选应都来自本次调用");
        both.forEach(Probe::assertHeld);
        return both;
    }

    private static Probe onlyFirst(LoomFixtureWorkerRendezvous control, Scope scope) throws Exception {
        List<Probe> entered = control.await("单槽的首项 WorkAction 进入", scope::entered, probes -> !probes.isEmpty());
        assertEquals(1, entered.size(), "未放行时只能有一项实际进入");
        Probe first = entered.get(0);
        first.assertHeld();
        return first;
    }

    private static void awaitCheckpoint(LoomFixtureWorkerRendezvous control, Probe first) throws Exception {
        Path marker = first.workspace().resolve(CHECKPOINT);
        control.await("不占配额的独立哨兵在首项持槽时完成", () -> Files.isRegularFile(marker), Boolean.TRUE::equals);
    }

    private static void releaseInOrder(LoomFixtureWorkerRendezvous control, Scope scope, Probe first) throws Exception {
        assertEquals(List.of(first), scope.entered(), "首项放行前，另一候选不得已经进入");
        first.assertHeld();
        first.release();
        List<Probe> both = control.await("首项放行后第二项实际进入", scope::entered, probes -> probes.size() >= 2);
        assertEquals(2, both.size(), "候选应先后完成同一次调用");
        assertTrue(first.finished(), "第二项入场时首项应已完成实际工作");
        Probe second = both.get(0).equals(first) ? both.get(1) : both.get(0);
        assertEquals(first.id(), second.id(), "串行的两项仍应属于同次调用");
        second.assertHeld();
        second.release();
    }

    private static void configure(Path projectDir, String input, Budget budget, Pair pair, boolean sentinel) throws IOException {
        List<Candidate> candidates = pair.candidates();
        List<String> predecessors = Stream.concat(Stream.of(CHECK_TASK), candidates.stream()
                .filter(candidate -> candidate.type() == COMPILE)
                .map(candidate -> nodeTask(candidate.version(), PREPARE_DEVELOPMENT_CLASSPATH))).toList();
        String script = """
                def fixtureBudgetReady = tasks.register('fixtureBudgetReady') {
                    dependsOn(%s)
                }
                def heldTaskNames = %s
                heldTaskNames.each { candidate ->
                    tasks.named(candidate) {
                        dependsOn(fixtureBudgetReady)
                        fixtureProbe.set('HOLD')
                    }
                }
                """.formatted(JsonOutput.toJson(predecessors), JsonOutput.toJson(candidates.stream().map(Candidate::task).toList()));
        String sentinelScript = sentinel ? SENTINEL.formatted(CHECKPOINT, CHECK_TASK, SENTINEL_TASK,
                JsonOutput.toJson(candidates.stream().map(Candidate::relativeProbeDir).toList()), BUILD_TASK) : "";
        String realizeBeforeBudget = """
                // 提前实例化一项需要两类配额的任务，不能因此冻结执行 DSL。
                tasks.named('%s').get()
                """.formatted(nodeTask(OLDER, COMPILE));
        writeBuild(projectDir, input, VERSIONS, realizeBeforeBudget + budget.script() + RECORD_NODES
                + script + sentinelScript + budget.assertStructure());
    }

    private static void assertSuccessfulRun(BuildResult result, String project, Workspace workspace,
            List<Candidate> held) throws IOException {
        assertOutcome(result, project + ":" + BUILD_TASK, TaskOutcome.SUCCESS);
        workspace.assertStateFiles(VERSIONS);
        for (String version : VERSIONS) {
            for (NodeType required : List.of(RESOLVE_DATABASE, RESOLVE_MAPPING, COMPILE)) {
                workspace.nodeId(version, required);
                assertEquals("SUCCEEDED", workspace.state(version, required).status(), "三个隔离模式的节点应实际成功：" + required);
            }
        }
        assertProbeRecords(workspace, VERSIONS, held);
    }

    private static void assertEquivalentStates(Workspace first, Workspace second) throws IOException {
        assertNotEquals(first.id(), second.id(), "每次真实执行（含命中配置缓存）应有新的调用标识");
        assertEquals(first.planSha256(), second.planSha256(), "执行配额和调用标识不应改写规划内容");
        for (String version : VERSIONS) {
            for (NodeType type : NodeType.values()) {
                String previous = Files.readString(first.statePath(version, type));
                String current = Files.readString(second.statePath(version, type));
                assertEquals(previous.replace("\"planId\":\"" + first.id() + "\"", "\"planId\":\"" + second.id() + "\""),
                        current, "相同输入的节点状态应只改变调用标识：" + version + " / " + type);
            }
        }
    }

    private static void assertCacheStored(BuildResult result) {
        assertTrue(result.getOutput().contains("Configuration cache entry stored."),
                () -> "首次或新 DSL 真执行应保存配置缓存：\n" + result.getOutput());
    }

    private static void assertCacheReused(BuildResult result) {
        String output = result.getOutput();
        assertTrue(output.contains("Reusing configuration cache.") || output.contains("Configuration cache entry reused."),
                () -> "同命令次跑必须真正重用配置缓存：\n" + output);
    }

    private enum InputVariant { FULL, EMPTY, BASE }

    private record Budget(boolean parallel, int workers, int processes) {
        String script() {
            return """
                    loom.execution.parallel.set(%b)
                    loom.execution.maxWorkers.set(%d)
                    loom.execution.maxProcesses.set(%d)
                    """.formatted(parallel, workers, processes);
        }

        String assertStructure() {
            var nodes = VERSIONS.stream().flatMap(version -> Arrays.stream(NodeType.values())
                    .map(type -> List.of(nodeTask(version, type), type.name()))).toList();
            return """
                    def expectedNodes = %s
                    assert tasks.names.findAll { it.startsWith('loomFixtureNode_') }.toSet() == expectedNodes.collect { it[0] }.toSet() :
                        '每个槽位应保留十二种固定任务'
                    expectedNodes.each { name, type ->
                        assert tasks.named(name).get().nodeType.get().name() == type : '任务类型应与固定槽位一致：' + name
                    }
                    project.afterEvaluate { configuredProject ->
                        def capacities = configuredProject.gradle.sharedServices.registrations
                        def logical = capacities.findByName('allinmcLoomFixtureLogical' + configuredProject.path)
                        def process = capacities.findByName('allinmcLoomFixtureProcess' + configuredProject.path)
                        assert logical != null && process != null : '评估后应登记本项目的两类配额服务'
                        assert logical.maxParallelUsages.get() == %d : '逻辑服务的公开容量应跟随实际 DSL'
                        assert process.maxParallelUsages.get() == %d : '进程服务的公开容量应跟随实际 DSL'
                        assert logical.service != process.service : '逻辑和进程应注册为不同服务'
                    }
                    """.formatted(JsonOutput.toJson(nodes), parallel ? workers : 1, processes);
        }
    }

    private record Pair(NodeType older, NodeType newer) {
        List<Candidate> candidates() {
            return List.of(new Candidate(OLDER, older), new Candidate(NEWER, newer));
        }
    }

    private record Trial(BuildResult result, Workspace workspace) {
    }

    private record IsolatedTrial(BuildResult result, Workspace one, Workspace two) {
    }
}
