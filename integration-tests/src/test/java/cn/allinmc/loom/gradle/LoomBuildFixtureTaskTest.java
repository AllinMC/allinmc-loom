package cn.allinmc.loom.gradle;

import static cn.allinmc.loom.gradle.LoomFixtureTestProject.BUILD_TASK;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.CHECK_TASK;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.EXECUTION_DIR;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeState;
import cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType;
import cn.allinmc.loom.gradle.LoomFixtureTestProject.Workspace;
import groovy.json.JsonOutput;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoomBuildFixtureTaskTest {
    private static final String OLDER = "1.20.1";
    private static final String NEWER = "1.21.1";
    private static final List<String> BOTH_VERSIONS = List.of(OLDER, NEWER);
    private static final String BAD_NODE_ID = "v1:" + "0".repeat(64);

    private static final Map<NodeType, List<NodeType>> BASE_EDGES = Map.of(
            RESOLVE_DATABASE, List.of(),
            RESOLVE_MAPPING, List.of(RESOLVE_DATABASE),
            RESOLVE_SOURCE_OVERLAY, List.of(RESOLVE_DATABASE));
    private static final Map<NodeType, List<NodeType>> REMAP_EDGES = withBaseEdges(Map.of(
            RESOLVE_MINECRAFT_ARTIFACTS, List.of(RESOLVE_DATABASE),
            PREPARE_DEVELOPMENT_CLASSPATH, List.of(RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY, RESOLVE_MINECRAFT_ARTIFACTS),
            COMPILE, List.of(PREPARE_DEVELOPMENT_CLASSPATH),
            PROCESS_RESOURCES, List.of(COMPILE),
            REMAP, List.of(COMPILE),
            PACKAGE, List.of(REMAP, PROCESS_RESOURCES),
            VERIFY, List.of(PACKAGE)));
    private static final Map<NodeType, List<NodeType>> DIRECT_EDGES = withBaseEdges(Map.of(
            RESOLVE_LOADER_ARTIFACTS, List.of(RESOLVE_DATABASE),
            PREPARE_DEVELOPMENT_CLASSPATH, List.of(RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY, RESOLVE_LOADER_ARTIFACTS),
            COMPILE, List.of(PREPARE_DEVELOPMENT_CLASSPATH),
            PROCESS_MIXINS, List.of(COMPILE),
            PACKAGE, List.of(COMPILE, PROCESS_MIXINS),
            VERIFY, List.of(PACKAGE)));

    @Test
    @DisplayName("同一 Loader 的两版本应只消费各自的实际边，未计划的重映射应忽略故障注入")
    void conditionalEdgesDetermineFixtureDigests(@TempDir Path projectDir) throws IOException {
        // 新版后端声明了重映射类型，但不要求重映射，故该节点不应执行任何 fixture 动作。
        writeProject(projectDir, conditionalFixture(), BOTH_VERSIONS, injectFailure(NEWER, REMAP));

        runner(projectDir, BUILD_TASK).build();

        Workspace run = onlyWorkspace(projectDir);
        run.assertStateFiles(BOTH_VERSIONS);
        assertSuccessfulTarget(run, OLDER, REMAP_EDGES);
        assertSuccessfulTarget(run, NEWER, DIRECT_EDGES);
    }

    @Test
    @DisplayName("默认策略下甲的预期失败仅阻断实际后继，乙在甲失败后仍成功，最后由聚合任务报错")
    void expectedFailureLeavesIndependentTargetRunning(@TempDir Path projectDir) throws IOException {
        String badCompile = nodeTask(OLDER, COMPILE);
        String independentRoot = nodeTask(NEWER, RESOLVE_DATABASE);
        String ordering = """
                tasks.named('%s') { mustRunAfter('%s') }
                """.formatted(independentRoot, badCompile);
        // 原 fixture 的 snapshot.execution.failFast 为 true；执行仍只读取 DSL 的默认 false。
        writeProject(projectDir, conditionalFixture(), BOTH_VERSIONS, injectFailure(OLDER, COMPILE) + ordering);

        BuildResult result = runner(projectDir, BUILD_TASK).buildAndFail();

        assertOutcome(result, ":" + badCompile, TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + BUILD_TASK, TaskOutcome.FAILED);
        List<String> order = result.getTasks().stream().map(BuildTask::getPath).toList();
        assertTrue(order.indexOf(":" + badCompile) >= 0
                        && order.indexOf(":" + independentRoot) > order.indexOf(":" + badCompile),
                "由测试排序约束保证乙的首个实际节点在甲的失败状态写出后执行");
        Workspace run = onlyWorkspace(projectDir);
        run.assertStateFiles(BOTH_VERSIONS);
        assertState(run, OLDER, COMPILE, "FAILED", List.of(), null);
        assertBlocked(run, OLDER, REMAP, COMPILE);
        assertBlocked(run, OLDER, PROCESS_RESOURCES, COMPILE);
        assertBlocked(run, OLDER, PACKAGE, REMAP, PROCESS_RESOURCES);
        assertBlocked(run, OLDER, VERIFY, PACKAGE);
        for (NodeType type : List.of(RESOLVE_DATABASE, RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY,
                RESOLVE_MINECRAFT_ARTIFACTS, PREPARE_DEVELOPMENT_CLASSPATH)) {
            assertState(run, OLDER, type, "SUCCEEDED", List.of(), referenceDigest(run, OLDER, type, REMAP_EDGES));
        }
        assertState(run, OLDER, RESOLVE_LOADER_ARTIFACTS, "NOT_PLANNED", List.of(), null);
        assertState(run, OLDER, PROCESS_MIXINS, "NOT_PLANNED", List.of(), null);
        assertSuccessfulTarget(run, NEWER, DIRECT_EDGES);
        assertTrue(result.getOutput().contains("AICL-EXECUTION-FIXTURE-NODE-FAILED"), "仅聚合应报告 fixture 失败码");
        assertTrue(result.getOutput().contains(run.nodeId(OLDER, COMPILE)), "聚合诊断应指出故障节点标识");
    }

    @Test
    @DisplayName("DSL 启用 failFast 时正常节点仍能通过受检计划并完整执行")
    void enabledFailFastAllowsSuccessfulFixture(@TempDir Path projectDir) throws IOException {
        String fixture = replaceOnce(conditionalFixture(), "\"failFast\": true", "\"failFast\": false");
        writeProject(projectDir, fixture, BOTH_VERSIONS, "loom { execution { failFast.set(true) } }\n");

        BuildResult result = runner(projectDir, BUILD_TASK).build();

        assertOutcome(result, ":loomPlan", TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + CHECK_TASK, TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + BUILD_TASK, TaskOutcome.SUCCESS);
        Workspace run = onlyWorkspace(projectDir);
        run.assertStateFiles(BOTH_VERSIONS);
        assertSuccessfulTarget(run, OLDER, REMAP_EDGES);
        assertSuccessfulTarget(run, NEWER, DIRECT_EDGES);
    }

    @Test
    @DisplayName("损坏已写出的重映射状态应使真实消费者打包失败，验证与聚合不得执行")
    void damagedStateOfActualPredecessorFailsConsumer(@TempDir Path projectDir) throws IOException {
        String producer = nodeTask(OLDER, REMAP);
        String fixture = withRequests(conditionalFixture(), List.of(OLDER));
        String corruptState = """
                tasks.named('%s') {
                    doLast { task ->
                        File stateFile = task.getOutput().get().getAsFile()
                        String text = stateFile.getText('UTF-8')
                        def state = new groovy.json.JsonSlurper().parseText(text)
                        if (state.status != 'SUCCEEDED' || state.nodeId == '%s') {
                            throw new GradleException('应先有带真实标识的成功重映射状态')
                        }
                        stateFile.setText(text.replace((String) state.nodeId, '%s'), 'UTF-8')
                    }
                }
                """.formatted(producer, BAD_NODE_ID, BAD_NODE_ID);
        writeProject(projectDir, fixture, List.of(OLDER), corruptState);

        BuildResult result = runner(projectDir, BUILD_TASK, "--no-configuration-cache").buildAndFail();

        assertOutcome(result, ":" + CHECK_TASK, TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + producer, TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + nodeTask(OLDER, PACKAGE), TaskOutcome.FAILED);
        assertNotExecuted(result, ":" + nodeTask(OLDER, VERIFY));
        assertNotExecuted(result, ":" + BUILD_TASK);
        assertTrue(result.getOutput().contains("AICL-EXECUTION-STATE-INVALID"), "打包应因真实状态损坏而非 fixture 预期故障失败");
        assertFalse(result.getOutput().contains("AICL-EXECUTION-FIXTURE-NODE-FAILED"), "真实任务失败不应降级为业务失败");
        Workspace run = onlyWorkspace(projectDir);
        assertTrue(Files.readString(run.statePath(OLDER, REMAP)).contains(BAD_NODE_ID), "故障应来自修改后的已发布前置状态");
        assertFalse(Files.exists(run.statePath(OLDER, PACKAGE)), "打包失败不得发布业务状态");
        assertFalse(Files.exists(run.statePath(OLDER, VERIFY)), "依赖阻断应使验证不留下状态");
    }

    @Test
    @DisplayName("部分或全部解析跳过时仍应写满声明槽位，未跳过的版本应继续执行")
    void skippedTargetsStillPublishAllStates(@TempDir Path projectDir) throws IOException {
        String fixture = conditionalFixture();
        String skipped = changeHostRequirement(fixture, OLDER);
        assertInactiveTargets(projectDir.resolve("partial"), skipped, "skippedTargets", "excludedTargets", false);
        assertInactiveTargets(projectDir.resolve("all"), changeHostRequirement(skipped, NEWER),
                "skippedTargets", "excludedTargets", true);
    }

    @Test
    @DisplayName("部分或全部图排除时仍应写满声明槽位，未排除的版本应继续执行")
    void excludedTargetsStillPublishAllStates(@TempDir Path projectDir) throws IOException {
        // 仅声明编译会因缺失准备节点被排除，而不是在前一阶段被解析跳过。
        String incompleteBackend = backend(false, COMPILE);
        String excluded = withBackend(conditionalFixture(), OLDER, incompleteBackend);
        assertInactiveTargets(projectDir.resolve("partial"), excluded, "excludedTargets", "skippedTargets", false);
        assertInactiveTargets(projectDir.resolve("all"), withBackend(excluded, NEWER, incompleteBackend),
                "excludedTargets", "skippedTargets", true);
    }

    @Test
    @DisplayName("零请求且无槽位声明时仍应检查空计划，但不生成节点状态")
    void emptyRequestsHaveNoNodeStates(@TempDir Path projectDir) throws IOException {
        List<String> noVersions = List.of();
        writeProject(projectDir, withRequests(validFixture(), noVersions), noVersions, "");

        runner(projectDir, BUILD_TASK).build();

        Workspace run = onlyWorkspace(projectDir);
        assertTrue(run.planItems("requestedTargets").isEmpty(), "空声明的 fixture 不应推断请求目标");
        assertTrue(run.planItems("nodes").isEmpty(), "零请求应产生成功空图");
        run.assertStateFiles(noVersions);
    }

    @Test
    @DisplayName("合法缺省后端的目标只应演练数据库、映射和覆盖三个基础节点")
    void backendFreeTargetRunsOnlyBaseNodes(@TempDir Path projectDir) throws IOException {
        String fixture = withBackend(withRequests(validFixture(), List.of(NEWER)), NEWER, "null");
        fixture = replaceOnce(fixture, "\"requireBackend\": true", "\"requireBackend\": false");
        fixture = replaceOnce(fixture, "\"requiredBackendCapabilities\": [\"compile\"]", "\"requiredBackendCapabilities\": []");
        writeProject(projectDir, fixture, List.of(NEWER), "");

        runner(projectDir, BUILD_TASK).build();

        Workspace run = onlyWorkspace(projectDir);
        assertEquals(3, run.planItems("nodes").size(), "合法无后端的目标只应包含三个基础节点");
        run.assertStateFiles(List.of(NEWER));
        assertSuccessfulTarget(run, NEWER, BASE_EDGES);
    }

    @Test
    @DisplayName("真实演练应先存后复用配置缓存，第二次仍执行并写入新调用目录")
    void configurationCacheReuseStillWritesNewStates(@TempDir Path projectDir) throws IOException {
        writeProject(projectDir, withRequests(conditionalFixture(), List.of(NEWER)), List.of(NEWER), "");
        String[] args = {BUILD_TASK, "--configuration-cache"};

        BuildResult first = runner(projectDir, args).build();
        assertCacheStored(first);
        Workspace previous = onlyWorkspace(projectDir);
        assertCompletedInvocation(first, "", previous, NEWER, DIRECT_EDGES);
        String previousVerify = Files.readString(previous.statePath(NEWER, VERIFY));

        BuildResult second = runner(projectDir, args).build();
        assertCacheReused(second);
        String nextId = nextPlanId(projectDir, previous.id());
        Workspace next = workspace(projectDir, nextId);
        assertCompletedInvocation(second, "", next, NEWER, DIRECT_EDGES);
        assertEquals(previous.planSha256(), next.planSha256(), "相同输入换调用目录不应改变计划内容摘要");
        assertEquals(previousVerify, Files.readString(previous.statePath(NEWER, VERIFY)), "次跑应保留首跑节点状态的原字节");
    }

    @Test
    @DisplayName("隔离项目先保存再复用配置缓存，两个子项目每次同调用标识但不共享计划或节点文件")
    void isolatedProjectsKeepTheirOutputsSeparate(@TempDir Path projectDir) throws IOException {
        writeSettings(projectDir, "include ':one', ':two'\n");
        Path one = projectDir.resolve("one");
        Path two = projectDir.resolve("two");
        String fixture = conditionalFixture();
        writeBuild(one, withRequests(fixture, List.of(OLDER)), List.of(OLDER), "");
        writeBuild(two, withRequests(fixture, List.of(NEWER)), List.of(NEWER), "");
        String[] args = {":one:" + BUILD_TASK, ":two:" + BUILD_TASK, "--isolated-projects", "--configuration-cache"};

        BuildResult first = runner(projectDir, args).build();
        assertCacheStored(first);
        Workspace firstOne = onlyWorkspace(one);
        Workspace firstTwo = onlyWorkspace(two);
        assertIsolatedInvocation(first, firstOne, firstTwo);

        BuildResult second = runner(projectDir, args).build();
        assertCacheReused(second);
        Workspace nextOne = workspace(one, nextPlanId(one, firstOne.id()));
        Workspace nextTwo = workspace(two, nextPlanId(two, firstTwo.id()));
        assertIsolatedInvocation(second, nextOne, nextTwo);
        firstOne.assertStateFiles(List.of(OLDER));
        firstTwo.assertStateFiles(List.of(NEWER));
        assertTrue(planIds(projectDir).isEmpty(), "根项目不应代写子项目的计划");
        assertTrue(regularFiles(projectDir.resolve(EXECUTION_DIR)).isEmpty(), "根项目不应代写子项目的演练状态");
    }

    private static void writeProject(Path projectDir, String fixture, List<String> versions, String extra) throws IOException {
        writeSettings(projectDir, "");
        writeBuild(projectDir, fixture, versions, extra);
    }

    private static String conditionalFixture() throws IOException {
        String fixture = withBackend(validFixture(), OLDER, backend(true, RESOLVE_MINECRAFT_ARTIFACTS,
                PREPARE_DEVELOPMENT_CLASSPATH, COMPILE, PROCESS_RESOURCES, REMAP, PACKAGE, VERIFY));
        return withBackend(fixture, NEWER, backend(false, RESOLVE_LOADER_ARTIFACTS,
                PREPARE_DEVELOPMENT_CLASSPATH, COMPILE, PROCESS_MIXINS, REMAP, PACKAGE, VERIFY));
    }

    private static String backend(boolean remapRequired, NodeType... planned) {
        return JsonOutput.toJson(Map.of("backendId", "fixture-backend", "profileVersion", "fixture-v1",
                "capabilities", List.of("compile"), "plannedNodeTypes", Arrays.stream(planned).map(Enum::name).toList(),
                "remapRequired", remapRequired));
    }

    private static String withBackend(String fixture, String version, String backend) {
        int target = uniqueIndex(fixture, "\"recordId\": \"fixture-fabric-" + version + "\",");
        int backendStart = fixture.indexOf("\n      \"backend\": ", target);
        int targetEnd = fixture.indexOf("\n    }", target);
        assertTrue(backendStart > target && targetEnd > backendStart, "应在该版本目标输入的末尾定位到后端");
        return fixture.substring(0, backendStart) + "\n      \"backend\": " + backend + fixture.substring(targetEnd);
    }

    private static String withRequests(String fixture, List<String> versions) {
        int start = uniqueIndex(fixture, "    \"targets\": [");
        int end = fixture.indexOf("    \"execution\": {", start);
        assertTrue(end > start, "应能以快照执行段为目标声明的结束锚点");
        String targets = JsonOutput.toJson(versions.stream().map(v -> Map.of("minecraftVersion", v, "loader", "fabric")).toList());
        return fixture.substring(0, start) + "    \"targets\": " + targets + ",\n" + fixture.substring(end);
    }

    private static String changeHostRequirement(String fixture, String version) {
        int start = uniqueIndex(fixture, "\"id\": \"fixture-fabric-" + version + "\",");
        int end = fixture.indexOf("\n      }", start);
        assertTrue(end > start, "应能定位该版本的数据库记录边界");
        return fixture.substring(0, start) + replaceOnce(fixture.substring(start, end), "\"hostMin\": 17", "\"hostMin\": 22")
                + fixture.substring(end);
    }

    private static int uniqueIndex(String text, String marker) {
        int index = text.indexOf(marker);
        assertTrue(index >= 0 && index == text.lastIndexOf(marker), "fixture 变异应命中唯一锚点：" + marker);
        return index;
    }

    private static String replaceOnce(String fixture, String oldText, String newText) {
        uniqueIndex(fixture, oldText);
        return fixture.replace(oldText, newText);
    }

    private static String injectFailure(String version, NodeType type) {
        return "tasks.named('" + nodeTask(version, type) + "') { getFixtureFailure().set(true) }\n";
    }

    private static void assertInactiveTargets(Path projectDir, String fixture, String group, String otherGroup,
            boolean all) throws IOException {
        writeProject(projectDir, fixture, BOTH_VERSIONS, "");
        runner(projectDir, BUILD_TASK).build();

        Workspace run = onlyWorkspace(projectDir);
        assertEquals(all ? 2 : 1, run.planItems(group).size(), "应在对应计划分组记录目标，分组：" + group);
        assertTrue(run.planItems(otherGroup).isEmpty(), "不应误写到另一种计划分组：" + otherGroup);
        run.assertStateFiles(BOTH_VERSIONS);
        assertSuccessfulTarget(run, OLDER, Map.of());
        assertSuccessfulTarget(run, NEWER, all ? Map.of() : DIRECT_EDGES);
    }

    private static Map<NodeType, List<NodeType>> withBaseEdges(Map<NodeType, List<NodeType>> extra) {
        Map<NodeType, List<NodeType>> expected = new EnumMap<>(BASE_EDGES);
        expected.putAll(extra);
        return Map.copyOf(expected);
    }

    private static String referenceDigest(Workspace run, String version, NodeType type,
            Map<NodeType, List<NodeType>> expectedEdges) {
        // 用测试手写的边递归计算，只从受检计划取节点 ID，不读取状态摘要或计划的边列表。
        Map<String, String> inputs = new TreeMap<>();
        for (NodeType predecessor : expectedEdges.get(type)) {
            inputs.put(run.nodeId(version, predecessor), referenceDigest(run, version, predecessor, expectedEdges));
        }
        StringBuilder input = new StringBuilder("AICL-FIXTURE-NODE-v1\n").append(run.nodeId(version, type)).append('\n');
        inputs.forEach((id, hash) -> input.append(id).append('=').append(hash).append('\n'));
        return sha256(input.toString().getBytes(UTF_8));
    }

    private static void assertSuccessfulTarget(Workspace run, String version, Map<NodeType, List<NodeType>> expectedEdges)
            throws IOException {
        for (NodeType type : NodeType.values()) {
            if (expectedEdges.containsKey(type)) {
                assertState(run, version, type, "SUCCEEDED", List.of(), referenceDigest(run, version, type, expectedEdges));
            } else {
                assertState(run, version, type, "NOT_PLANNED", List.of(), null);
            }
        }
    }

    private static void assertBlocked(Workspace run, String version, NodeType type, NodeType... actualBlockers)
            throws IOException {
        List<String> ids = Arrays.stream(actualBlockers).map(blocker -> run.nodeId(version, blocker)).sorted().toList();
        assertState(run, version, type, "BLOCKED", ids, null);
    }

    private static void assertState(Workspace run, String version, NodeType type, String status, List<String> blockers,
            String digest) throws IOException {
        NodeState actual = run.state(version, type);
        String target = "：" + version + " / " + type;
        assertEquals(status, actual.status(), "节点应发布预期业务状态" + target);
        assertEquals(blockers, actual.blockedBy(), "只应按标识排序列出实际直接阻断者" + target);
        assertEquals(digest, actual.fixtureResultSha256(), "仅成功节点应有由实际直接前置计算的摘要" + target);
    }

    private static void assertCompletedInvocation(BuildResult result, String pathPrefix, Workspace run, String version,
            Map<NodeType, List<NodeType>> expectedEdges) throws IOException {
        assertOutcome(result, pathPrefix + ":" + BUILD_TASK, TaskOutcome.SUCCESS);
        assertOutcome(result, pathPrefix + ":" + nodeTask(version, VERIFY), TaskOutcome.SUCCESS);
        run.assertStateFiles(List.of(version));
        assertSuccessfulTarget(run, version, expectedEdges);
    }

    private static void assertIsolatedInvocation(BuildResult result, Workspace one, Workspace two) throws IOException {
        assertEquals(one.id(), two.id(), "同一次调用的子项目应共享调用级标识");
        assertNotEquals(one.directory(), two.directory(), "两个项目不应写同一工作区路径");
        assertNotEquals(one.planSha256(), two.planSha256(), "各项目只应消费自身请求生成的计划");
        assertCompletedInvocation(result, ":one", one, OLDER, REMAP_EDGES);
        assertCompletedInvocation(result, ":two", two, NEWER, DIRECT_EDGES);
    }

    private static String nextPlanId(Path projectDir, String previous) throws IOException {
        List<String> ids = planIds(projectDir);
        assertEquals(2, ids.size(), "两次调用应各自生成一份计划");
        assertTrue(ids.contains(previous), "第二次调用应保留首跑工作区");
        return ids.stream().filter(id -> !id.equals(previous)).findFirst().orElseThrow();
    }

    private static void assertCacheStored(BuildResult result) {
        assertTrue(result.getOutput().contains("Configuration cache entry stored."), "首次执行应保存配置缓存");
    }

    private static void assertCacheReused(BuildResult result) {
        assertTrue(result.getOutput().contains("Reusing configuration cache.")
                        || result.getOutput().contains("Configuration cache entry reused."),
                "第二次执行应明确复用配置缓存");
    }

    private static void assertOutcome(BuildResult result, String path, TaskOutcome outcome) {
        BuildTask task = result.task(path);
        assertNotNull(task, "应出现在 Gradle 实际任务结果中：" + path);
        assertEquals(outcome, task.getOutcome(), "Gradle 任务结果应符合预期：" + path);
    }

    private static void assertNotExecuted(BuildResult result, String path) {
        BuildTask task = result.task(path);
        assertTrue(task == null || task.getOutcome() == TaskOutcome.SKIPPED, "Gradle 原生依赖应阻断任务执行：" + path);
    }
}
