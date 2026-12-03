package cn.allinmc.loom.gradle;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("FR-08A loomPlan 任务")
class LoomPlanTaskTest {
    private static final String VALID_FIXTURE = "/fixtures/planner-input-valid.json";
    private static final String INVALID_FIXTURE = "/fixtures/planner-input-invalid.json";
    private static final String GOLDEN_CONTENT = "/golden/loom-plan-fixture-v1.content.json";
    private static final String GOLDEN_SHA256 = "0873fe24460ab346ec96e52a1e0874f813b80d7c31510c8fadbaa318cc5c1854";
    private static final String DEFAULT_INPUT = "fixtures/allinmc-loom.planner.json";
    private static final String CONTENT_PREFIX = "{\"content\":";
    private static final String PLAN_ID_PREFIX = ",\"planId\":";

    @Test
    @DisplayName("tasks --all 应列出 loomPlan 任务")
    void tasksAllListsLoomPlanTask(@TempDir Path projectDir) throws IOException {
        writeProject(projectDir, "planner-tasks-fixture");

        BuildResult result = run(projectDir, "tasks", "--all");

        assertTrue(result.getOutput().contains("loomPlan"), "任务列表应包含 loomPlan");
    }

    @Test
    @DisplayName("help 和 dry-run 不应读取 fixture 或创建计划输出")
    void helpAndDryRunDoNotCreatePlan(@TempDir Path projectDir) throws IOException {
        writeProject(projectDir, "planner-lazy-fixture");
        copyResource(INVALID_FIXTURE, projectDir.resolve(DEFAULT_INPUT));

        run(projectDir, "help");
        run(projectDir, "loomPlan", "--dry-run");

        assertTrue(planFiles(projectDir).isEmpty(), "help 和 dry-run 不应创建计划文件");
    }

    @Test
    @DisplayName("公开 DSL 选择的双目标 fixture 应生成与独立黄金逐字节一致的计划")
    void validFixtureWritesBuildPlanJson(@TempDir Path projectDir) throws IOException, NoSuchAlgorithmException {
        writeSettings(projectDir, "planner-valid-fixture", "");
        Files.writeString(projectDir.resolve("build.gradle"), """
                plugins { id 'cn.allinmc.loom' }
                loom {
                    planner { input.set(layout.projectDirectory.file('fixtures/custom-planner.json')) }
                }
                """);
        copyResource(VALID_FIXTURE, projectDir.resolve("fixtures/custom-planner.json"));

        BuildResult result = run(projectDir, "loomPlan", "--isolated-projects");
        List<Path> files = planFiles(projectDir);

        assertEquals(TaskOutcome.SUCCESS, result.task(":loomPlan").getOutcome(), "合法 fixture 应成功生成计划");
        assertEquals(1, files.size(), "一次调用应只发布一个计划文件");
        Path file = files.get(0);
        String planId = workspaceId(file);
        assertTrue(isPlanId(planId), "目录名应是合法的调用级计划标识");
        byte[] prefix = CONTENT_PREFIX.getBytes(UTF_8);
        byte[] goldenContent = readResource(GOLDEN_CONTENT);
        byte[] suffix = (PLAN_ID_PREFIX + "\"" + planId + "\",\"planSha256\":\"" + GOLDEN_SHA256 + "\"}")
                .getBytes(UTF_8);
        // 黄金正文独立于生产序列化器，信封只带入实际工作区目录名。
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        expected.writeBytes(prefix);
        expected.writeBytes(goldenContent);
        expected.writeBytes(suffix);
        byte[] actual = Files.readAllBytes(file);
        assertArrayEquals(expected.toByteArray(), actual, "完整信封应与独立黄金逐字节一致，无 BOM 或结尾换行");
        byte[] actualContent = Arrays.copyOfRange(actual, prefix.length, actual.length - suffix.length);
        assertEquals(GOLDEN_SHA256, sha256(actualContent), "应直接用已发布的正文字节重算固定 SHA-256");
    }

    @Test
    @DisplayName("失败 fixture 应指出稳定的输入诊断和未知字段路径且不留下部分计划")
    void invalidFixtureLeavesNoPlanOutput(@TempDir Path projectDir) throws IOException {
        writeProject(projectDir, "planner-invalid-fixture");
        copyResource(INVALID_FIXTURE, projectDir.resolve(DEFAULT_INPUT));

        BuildResult result = runAndFail(projectDir, "loomPlan");

        assertTrue(result.getOutput().contains("code=AICL-PLANNER-INPUT-INVALID field=planner.input"),
                "失败应包含稳定的规划输入诊断码和任务字段");
        assertTrue(result.getOutput().contains("/unknownField"), "失败应定位到 fixture 的未知字段");
        assertTrue(planFiles(projectDir).isEmpty(), "失败前不得留下部分计划文件");
    }

    @Test
    @DisplayName("不允许未验证目标时应发布全部跳过的成功空图")
    void allTargetsSkippedWritesEmptySuccessfulPlan(@TempDir Path projectDir)
            throws IOException, NoSuchAlgorithmException {
        writeProject(projectDir, "planner-all-skipped-fixture");
        String fixture = new String(readResource(VALID_FIXTURE), UTF_8);
        String denyUnverified = fixture.replace("\"allowUnverified\": true", "\"allowUnverified\": false");
        assertNotEquals(fixture, denyUnverified, "测试输入应只把允许未验证目标的策略改为关闭");
        Path input = projectDir.resolve(DEFAULT_INPUT);
        Files.createDirectories(input.getParent());
        Files.writeString(input, denyUnverified);

        BuildResult result = run(projectDir, "loomPlan");
        List<Path> files = planFiles(projectDir);

        assertEquals(TaskOutcome.SUCCESS, result.task(":loomPlan").getOutcome(), "全部跳过不是规划任务失败");
        assertEquals(1, files.size(), "成功空图也应发布完整计划");
        String plan = Files.readString(files.get(0));
        String content = planContent(plan);
        for (String field : List.of("resolvedTargets", "excludedTargets", "nodes", "edges", "topologicalOrder")) {
            assertTrue(content.contains("\"" + field + "\":[]"), "全部跳过时应为空的字段：" + field);
        }
        assertTrue(content.contains("\"skippedTargets\":[{"), "计划应保留被跳过的目标");
        for (String target : List.of("fabric-1.20.1", "fabric-1.21.1")) {
            String recordId = "fixture-" + target;
            assertTrue(content.contains("\"recordId\":\"" + recordId + "\",\"targetId\":\"" + target + "\""),
                    "跳过项应保留明确的目标和绑定记录：" + target);
            assertTrue(content.contains("\"code\":\"AICL-TARGET-STATUS-NOT-ALLOWED\",\"fieldPath\":\"/database/records/"
                            + recordId + "/status\""),
                    "计划应指出每个目标因其未经验证的状态而被策略拒绝：" + target);
        }
        assertEquals(sha256(content.getBytes(UTF_8)), planSha256(plan), "空图计划仍应携带有效的正文摘要");
    }

    @Test
    @DisplayName("计划发布目标为非空目录时应报告写出失败并清理同目录临时文件")
    void blockedOutputPreservesDirectoryAndCleansTemporaryFile(@TempDir Path projectDir) throws IOException {
        writeSettings(projectDir, "planner-blocked-output-fixture", "");
        Files.writeString(projectDir.resolve("build.gradle"), """
                import java.nio.file.Files
                import org.gradle.api.Action
                import org.gradle.api.Task

                plugins { id 'cn.allinmc.loom' }

                class BlockPlanOutput implements Action<Task> {
                    @Override
                    void execute(Task task) {
                        def directory = task.output.get().asFile.toPath()
                        Files.createDirectories(directory)
                        Files.writeString(directory.resolve('sentinel.txt'), '保留哨兵')
                    }
                }

                tasks.named('loomPlan') {
                    output.set(layout.buildDirectory.file('allinmc-loom/plans/blocked/build-plan.json'))
                    // 在 Gradle 校验输出路径后建立冲突，确保失败来自插件的发布动作。
                    doFirst(new BlockPlanOutput())
                }
                """);
        copyResource(VALID_FIXTURE, projectDir.resolve(DEFAULT_INPUT));
        Path output = projectDir.resolve("build/allinmc-loom/plans/blocked/build-plan.json");
        Path sentinel = output.resolve("sentinel.txt");

        BuildResult result = runAndFail(projectDir, "loomPlan");

        assertTrue(result.getOutput().contains("code=AICL-PLANNER-OUTPUT-WRITE-FAILED field=planner.output"),
                "写出失败应包含稳定的计划输出诊断");
        assertTrue(Files.isDirectory(output), "写出失败不得替换原有目录");
        assertEquals("保留哨兵", Files.readString(sentinel), "写出失败不得修改目录中的哨兵");
        try (Stream<Path> entries = Files.list(output.getParent())) {
            assertEquals(List.of(output), entries.toList(), "写出失败不得留下同目录的临时文件");
        }
        assertTrue(planFiles(projectDir).isEmpty(), "写出失败不得留下任何计划文件");
    }

    @Test
    @DisplayName("同一输入重复执行应保持正文和摘要相同但使用不同调用目录")
    void repeatedInputKeepsBodyDigestAndChangesWorkspace(@TempDir Path projectDir) throws IOException {
        writeProject(projectDir, "planner-repeat-fixture");
        copyResource(VALID_FIXTURE, projectDir.resolve(DEFAULT_INPUT));

        run(projectDir, "loomPlan");
        run(projectDir, "loomPlan");
        List<Path> files = planFiles(projectDir);

        assertEquals(2, files.size(), "两次调用应各自产生一个计划文件");
        String first = Files.readString(files.get(0));
        String second = Files.readString(files.get(1));
        assertEquals(planContent(first), planContent(second), "相同输入的计划正文应逐字节相同");
        assertEquals(planSha256(first), planSha256(second), "相同输入的正文摘要应相同");
        assertNotEquals(files.get(0).getParent(), files.get(1).getParent(), "两次调用应使用不同工作区目录");
    }

    @Test
    @DisplayName("loomPlan 第二次执行应复用配置缓存并继续写入新计划")
    void loomPlanReusesConfigurationCache(@TempDir Path projectDir) throws IOException {
        writeProject(projectDir, "planner-cache-fixture");
        copyResource(VALID_FIXTURE, projectDir.resolve(DEFAULT_INPUT));

        run(projectDir, "loomPlan");
        BuildResult second = run(projectDir, "loomPlan");

        assertConfigurationCacheReused(second);
        assertEquals(2, planFiles(projectDir).size(), "配置缓存复用不应复用调用级计划输出目录");
    }

    @Test
    @DisplayName("隔离项目应先保存再复用配置缓存，子项目共享调用标识但分别写入工作区")
    void isolatedProjectsWriteOwnPlans(@TempDir Path projectDir) throws IOException {
        writeSettings(projectDir, "isolated-planner-fixture", "include ':one', ':two'\n");
        Files.writeString(projectDir.resolve("build.gradle"), "");
        Path one = projectDir.resolve("one");
        Path two = projectDir.resolve("two");
        for (Path child : List.of(one, two)) {
            writeBuild(child);
            copyResource(VALID_FIXTURE, child.resolve(DEFAULT_INPUT));
        }
        String[] arguments = {":one:loomPlan", ":two:loomPlan", "--isolated-projects"};

        BuildResult first = run(projectDir, arguments);
        assertTrue(first.getOutput().contains("Configuration cache entry stored."), "隔离项目首跑应保存配置缓存");
        List<String> firstIds = workspacePlanIds(one);
        assertEquals(1, firstIds.size(), "子项目首跑应各自发布一份计划");
        assertEquals(firstIds, workspacePlanIds(two), "首跑两个子项目应共享同一调用级 planId");

        BuildResult second = run(projectDir, arguments);
        assertConfigurationCacheReused(second);
        List<String> secondIds = workspacePlanIds(one);
        assertEquals(2, secondIds.size(), "复用配置缓存的次跑仍应使用不同工作区发布新计划");
        assertEquals(secondIds, workspacePlanIds(two), "次跑两个子项目仍应共享同一调用级 planId");
        assertTrue(secondIds.containsAll(firstIds), "次跑不得替换或清理首跑计划");
        assertTrue(planFiles(projectDir).isEmpty(), "根项目不应代写子项目计划");
    }

    private static void assertConfigurationCacheReused(BuildResult result) {
        assertTrue(
                result.getOutput().contains("Reusing configuration cache.")
                        || result.getOutput().contains("Configuration cache entry reused."),
                "第二次执行应明确复用配置缓存");
    }

    private static void writeProject(Path projectDir, String name) throws IOException {
        writeSettings(projectDir, name, "");
        writeBuild(projectDir);
    }

    private static void writeSettings(Path projectDir, String name, String includes) throws IOException {
        Files.createDirectories(projectDir);
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                "pluginManagement { repositories { gradlePluginPortal() } }\n"
                        + "rootProject.name = '" + name + "'\n"
                        + includes);
    }

    private static void writeBuild(Path projectDir) throws IOException {
        Files.createDirectories(projectDir);
        Files.writeString(projectDir.resolve("build.gradle"), "plugins { id 'cn.allinmc.loom' }\n");
    }

    private static BuildResult run(Path projectDir, String... arguments) {
        return runner(projectDir, arguments).build();
    }

    private static BuildResult runAndFail(Path projectDir, String... arguments) {
        return runner(projectDir, arguments).buildAndFail();
    }

    private static GradleRunner runner(Path projectDir, String... arguments) {
        List<String> fullArguments = new ArrayList<>(List.of(arguments));
        fullArguments.addAll(List.of("--offline", "--configuration-cache", "--stacktrace"));
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(fullArguments)
                .withPluginClasspath();
    }

    private static List<Path> planFiles(Path projectDir) throws IOException {
        Path root = projectDir.resolve("build/allinmc-loom/plans");
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().equals("build-plan.json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        }
    }

    private static boolean isPlanId(String value) {
        return !value.isEmpty() && value.length() <= 128 && isAsciiAlphanumeric(value.charAt(0))
                && value.chars().skip(1).allMatch(c -> isAsciiAlphanumeric(c) || c == '.' || c == '_' || c == '-');
    }

    private static boolean isAsciiAlphanumeric(int c) {
        return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9';
    }

    private static String workspaceId(Path planFile) {
        return planFile.getParent().getFileName().toString();
    }

    private static List<String> workspacePlanIds(Path projectDir) throws IOException {
        List<String> ids = new ArrayList<>();
        for (Path planFile : planFiles(projectDir)) {
            String id = workspaceId(planFile);
            assertTrue(Files.readString(planFile).contains(PLAN_ID_PREFIX + "\"" + id + "\",\"planSha256\":"),
                    "信封中的 planId 应等于该计划的工作区目录名");
            ids.add(id);
        }
        return ids;
    }

    private static String planContent(String plan) {
        assertTrue(plan.startsWith(CONTENT_PREFIX), "计划应使用以正文开头的完整 JSON 信封");
        int start = CONTENT_PREFIX.length();
        int end = plan.indexOf(PLAN_ID_PREFIX, start);
        if (end < 0) {
            throw new AssertionError("计划信封缺少 planId 字段");
        }
        return plan.substring(start, end);
    }

    private static String planSha256(String plan) {
        String marker = "\"planSha256\":\"";
        int start = plan.indexOf(marker);
        if (start < 0) {
            throw new AssertionError("计划缺少 planSha256 字段");
        }
        int valueStart = start + marker.length();
        int valueEnd = plan.indexOf('"', valueStart);
        if (valueEnd < 0) {
            throw new AssertionError("计划摘要字段未闭合");
        }
        return plan.substring(valueStart, valueEnd);
    }

    private static String sha256(byte[] content) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static void copyResource(String resource, Path target) throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        Files.write(target, readResource(resource));
    }

    private static byte[] readResource(String resource) throws IOException {
        try (InputStream input = LoomPlanTaskTest.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("找不到测试资源：" + resource);
            }
            return input.readAllBytes();
        }
    }
}
