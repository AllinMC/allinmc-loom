package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("Fabric 官方来源任务边界与 FR-45 WCPE 接线")
class FabricOfficialSourcesTest {
    private static final String PREPARE_TASK = ":loomFabricPrepare";
    private static final String BUILD_TASK = ":loomBuildFabric";
    private static final String UPDATE_TASK = ":loomUpdateFabricMappingLock";
    private static final String SERVER_TASK = ":loomFabricRunServer";
    private static final String WCPE_OPT_IN = "-PloomWcpeCacheReuse=true";
    private static final String WCPE_PROBE = "FR45-TESTKIT-";
    private static final String UNSET = "<未设置>";
    private static final List<String> DOWNSTREAM_TASKS = List.of(
            ":loomFabricCompile", ":loomFabricRemap", ":loomFabricPackage", ":loomFabricPublish", BUILD_TASK);
    private static final String LEGACY_LOCK_CONTENT = "旧 fixture 锁边界探针\n";

    @Test
    @DisplayName("正式模式的帮助和校验在离线和项目隔离下不准备构件或写锁，并复用配置缓存")
    void helpAndValidationReuseConfigurationCacheWithoutPreparing(@TempDir Path projectDir) throws IOException {
        writeRealProject(projectDir, "1.21.11");
        GradleRunner runner = runner(projectDir, "loomValidate", "help", "--task", UPDATE_TASK);

        BuildResult first = runner.build();
        assertTaskOutcome(first, ":loomValidate", TaskOutcome.SUCCESS);
        assertTaskOutcome(first, ":help", TaskOutcome.SUCCESS);
        assertTrue(first.getOutput().contains(UPDATE_TASK), "帮助应列出独立的 Fabric 映射锁更新任务");
        assertTrue(first.getOutput().contains("Configuration cache entry stored."), "首次运行应写入配置缓存");
        assertNoPreparation(first, projectDir);

        BuildResult second = runner.build();
        assertTrue(second.getOutput().contains("Configuration cache entry reused."), "二次运行应复用配置缓存");
        assertNoPreparation(second, projectDir);
    }

    @Test
    @DisplayName("正式模式构建的离线预演应先排入准备，再排入编译和发布，不隐式更新映射锁")
    void buildGraphWiresPreparationWithoutUpdatingLocks(@TempDir Path projectDir) throws IOException {
        writeRealProject(projectDir, "1.21.11");

        BuildResult result = runner(projectDir, BUILD_TASK, "--dry-run").build();
        List<String> scheduled = result.getOutput().lines()
                .filter(line -> line.startsWith(":"))
                .map(line -> line.split("\\s+", 2)[0])
                .toList();
        List<String> fabricTasks = new ArrayList<>();
        fabricTasks.add(PREPARE_TASK);
        fabricTasks.addAll(DOWNSTREAM_TASKS);
        assertEquals(fabricTasks, scheduled.stream().filter(fabricTasks::contains).toList(),
                "准备节点必须排在整个 Fabric 构建链之前");
        assertFalse(scheduled.contains(UPDATE_TASK), "普通构建不能隐式更新 Fabric 映射锁");
        assertFalse(scheduled.contains(":loomUpdateLock"), "普通构建不能隐式更新旧映射锁");
        assertNoGeneratedFiles(projectDir);
    }

    @Test
    @DisplayName("即使启用 WCPE 复用，显式离线准备也不接收候选并保持稳定拒绝，旧映射锁不变")
    void explicitPreparationFailsOfflineWithoutChangingLegacyLock(@TempDir Path projectDir) throws IOException {
        writeWcpeProject(projectDir, "real", "");
        writeLegacyLock(projectDir);
        writeWcpeProperties(projectDir, projectDir.resolve("unused-wcpe").toString());

        BuildResult result = runner(projectDir, PREPARE_TASK, WCPE_OPT_IN).buildAndFail();

        assertPreparationFailure(result, projectDir, "AICL-FABRIC-OFFLINE");
        assertNoWcpeSelection(result);
        assertEquals(UNSET, probeValue(result, "OUTPUT"), "正式离线准备不得声明输出目录");
        assertEquals(LEGACY_LOCK_CONTENT, Files.readString(projectDir.resolve("gradle/allinmc-loom.lock")),
                "旧映射锁必须保持原样");
    }

    @Test
    @DisplayName("正式模式离线构建应在准备失败后停止，不能编译、重映射、打包或发布")
    void offlineBuildStopsBeforeDownstreamTasks(@TempDir Path projectDir) throws IOException {
        writeRealProject(projectDir, "1.21.11");

        BuildResult result = runner(projectDir, BUILD_TASK).buildAndFail();

        assertPreparationFailure(result, projectDir, "AICL-FABRIC-OFFLINE");
        assertFalse(Files.exists(projectDir.resolve("gradle/allinmc-loom.lock")), "构建失败不得创建旧映射锁");
    }

    @Test
    @DisplayName("非目标版本应先于离线来源守卫报不支持，且不进入下游构建或发布")
    void unsupportedVersionFailsBeforeOfflineSourceGuard(@TempDir Path projectDir) throws IOException {
        writeRealProject(projectDir, "1.21.10");

        BuildResult result = runner(projectDir, BUILD_TASK).buildAndFail();

        assertPreparationFailure(result, projectDir, "AICL-BACKEND-UNSUPPORTED");
        assertFalse(result.getOutput().contains("AICL-FABRIC-OFFLINE"), "不支持诊断必须先于离线来源守卫");
    }

    @Test
    @DisplayName("未启用 Fabric 时即使禁止项目仓库也可执行构建入口并跳过，不产生构件或锁")
    void defaultDisabledSkipsBuildWithoutRepositories(@TempDir Path projectDir) throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle"), """
                rootProject.name = 'fabric-disabled'
                dependencyResolutionManagement {
                    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                }
                """);
        Files.writeString(projectDir.resolve("build.gradle"), """
                plugins { id 'cn.allinmc.loom' }
                loom {
                    minecraft { version = '1.21.11' }
                    loaders { fabric() }
                }
                """);

        BuildResult result = runner(projectDir, BUILD_TASK).build();

        assertTaskOutcome(result, BUILD_TASK, TaskOutcome.SKIPPED);
        assertNull(result.task(PREPARE_TASK), "默认关闭的构建不得调度正式准备任务");
        assertNoGeneratedFiles(projectDir);
    }

    @Test
    @DisplayName("只有正式在线准备收到字面 true 时才传入 gradle.properties 指定的 WCPE 目录")
    void onlinePrepareSelectsExplicitWcpeDirectoryOnlyWithOptIn(@TempDir Path projectDir) throws IOException {
        writeWcpeProject(projectDir, "real", "");
        Path explicit = projectDir.resolve("external WCPE cache");
        writeWcpeProperties(projectDir, explicit.toString());

        assertNoWcpeSelection(prepareWithoutLock(projectDir, onlineRunner(projectDir, PREPARE_TASK)));
        assertNoWcpeSelection(prepareWithoutLock(projectDir,
                onlineRunner(projectDir, PREPARE_TASK, "-PloomWcpeCacheReuse=TRUE")));
        BuildResult enabled = prepareWithoutLock(projectDir, onlineRunner(projectDir, PREPARE_TASK, WCPE_OPT_IN));
        assertExplicitWcpeDirectory(enabled, explicit.toString());
        assertFalse(Files.exists(explicit), "声明外部候选根不得创建该目录");
    }

    @Test
    @DisplayName("在线准备实际执行 Worker 并在查询 WCPE 缓存前拒绝非法 v2 映射锁")
    void onlinePrepareWorkerRejectsInvalidMappingLockBeforeWcpeLookup(@TempDir Path projectDir) throws IOException {
        writeWcpeProject(projectDir, "real", "");
        Path cache = projectDir.resolve("unused-wcpe");
        writeWcpeProperties(projectDir, cache.toString());
        Path lock = Files.createDirectories(projectDir.resolve("gradle")).resolve("allinmc-loom.fabric-mapping.lock");
        String invalidLock = "{}\n";
        Files.writeString(lock, invalidLock);

        BuildResult result = onlineRunner(projectDir, PREPARE_TASK, WCPE_OPT_IN, "--info").buildAndFail();
        String output = result.getOutput();

        assertTaskOutcome(result, PREPARE_TASK, TaskOutcome.FAILED);
        assertExplicitWcpeDirectory(result, cache.toString());
        assertTrue(output.contains("FabricSourceWorkAction$Prepare"), () -> "应执行正式准备 Worker：\n" + output);
        // Gradle 打印异常消息，不打印引擎异常的独立错误码字段。
        assertTrue(output.contains("正式映射锁不符合精确目标、来源、摘要或命名空间约束"),
                () -> "应由 Worker 本地拒绝非法映射锁（AICL-FABRIC-MAPPING-LOCK）：\n" + output);
        assertFalse(output.contains("AICL-FABRIC-WCPE-CACHE-"), () -> "非法锁不得触发 WCPE 缓存诊断：\n" + output);
        assertEquals(invalidLock, Files.readString(lock), "准备失败不得改写正式映射锁");
        assertFalse(Files.exists(prepareOutput(result).resolve("sources.json")), "非法锁不得产生正式来源清单");
    }

    @Test
    @DisplayName("在线准备使用 TestKit 实际 Gradle User Home，隔离项目下配置缓存复用不覆盖首跑输出路径")
    void onlinePrepareUsesActualGradleUserHomeAcrossConfigurationCacheReuse(@TempDir Path projectDir)
            throws IOException {
        writeWcpeProject(projectDir, "real", "");
        GradleRunner runner = onlineRunner(projectDir, PREPARE_TASK, WCPE_OPT_IN);

        BuildResult first = prepareWithoutLock(projectDir, runner);
        assertTrue(first.getOutput().contains("Configuration cache entry stored."), "隔离项目首跑应保存配置缓存");
        Path firstOutput = assertDefaultWcpeHome(first);
        // 标记首跑声明的私有路径，不写正式准备清单或构件。
        Path firstMarker = Files.createDirectories(firstOutput).resolve("wcpe-testkit-marker.txt");
        Files.writeString(firstMarker, "首跑私有输出", StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);

        BuildResult second = prepareWithoutLock(projectDir, runner);
        assertTrue(second.getOutput().contains("Configuration cache entry reused."), "隔离项目二跑应复用配置缓存");
        Path secondOutput = assertDefaultWcpeHome(second);
        assertNotEquals(firstOutput, secondOutput, "配置缓存复用不能复用首跑的准备输出路径");
        assertEquals("首跑私有输出", Files.readString(firstMarker), "二跑不得清理或改写首跑私有输出");
        assertFalse(Files.exists(secondOutput.resolve(firstMarker.getFileName())), "二跑不得带入首跑探针文件");
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @DisplayName("显式指定 Gradle 用户目录时，在线准备以该次实际目录为默认根的基准")
    void onlinePrepareUsesExplicitGradleUserHomeArgument(@TempDir Path projectDir, @TempDir Path explicitHome)
            throws IOException {
        writeWcpeProject(projectDir, "real", "");

        BuildResult result = prepareWithoutLock(projectDir,
                onlineRunner(projectDir, PREPARE_TASK, WCPE_OPT_IN, "-g", explicitHome.toString()));

        assertDefaultWcpeHome(result);
        assertEquals(explicitHome.toRealPath(), Path.of(probeValue(result, "HOME")).toRealPath(),
                "默认根必须采用 -g 选择的实际用户目录，而不是 TestKit 通常使用的目录");
        assertFalse(Files.exists(explicitHome.resolve("caches/fabric-loom")), "在线接线不得创建 WCPE 缓存根");
    }

    @Test
    @DisplayName("WCPE 空覆盖使用实际用户目录，非空相对覆盖原样传递且不回选默认目录")
    void onlinePrepareDistinguishesEmptyAndRelativeWcpeOverrides(@TempDir Path projectDir) throws IOException {
        writeWcpeProject(projectDir, "real", "");
        GradleRunner runner = onlineRunner(projectDir, PREPARE_TASK, WCPE_OPT_IN);

        writeWcpeProperties(projectDir, "");
        assertDefaultWcpeHome(prepareWithoutLock(projectDir, runner));

        String relative = "relative cache";
        writeWcpeProperties(projectDir, relative);
        assertExplicitWcpeDirectory(prepareWithoutLock(projectDir, runner), relative);
    }

    @Test
    @DisplayName("在线本地预览实跑不安排正式准备，直接运行准备也不接收 WCPE 候选")
    void onlinePreviewDoesNotSelectWcpeDirectory(@TempDir Path projectDir) throws IOException {
        writeWcpeProject(projectDir, "local", """
                loom.fabricBuild.targetNamespace = 'named'
                loom.fabricBuild.mappingFile = file('preview.tiny')
                """ + FabricTestToolchain.offlineDependenciesScript());
        Files.writeString(projectDir.resolve("src/main/java/Example.java"), "package preview; final class Example {}\n");
        Files.writeString(projectDir.resolve("preview.tiny"),
                "tiny\t2\t0\tofficial\tnamed\nc\tpreview/Example\tpreview/Renamed\n");
        Path cache = projectDir.resolve("unused-wcpe");
        writeWcpeProperties(projectDir, cache.toString());

        BuildResult direct = onlineRunner(projectDir, PREPARE_TASK, WCPE_OPT_IN).buildAndFail();
        assertPreparationFailure(direct, projectDir, "AICL-BACKEND-UNSUPPORTED");
        assertNoWcpeSelection(direct);

        BuildResult preview = onlineRunner(projectDir, BUILD_TASK, WCPE_OPT_IN).build();
        assertTaskOutcome(preview, BUILD_TASK, TaskOutcome.SUCCESS);
        assertNull(preview.task(PREPARE_TASK), "预览实跑不得安排正式准备");
        assertNull(preview.task(UPDATE_TASK), "预览实跑不得更新正式映射锁");
        assertNoRemoteLock(projectDir);
        assertFalse(Files.exists(cache), "本地预览不得创建外部候选目录");
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @DisplayName("启用 WCPE 时在线帮助不执行准备，独立锁更新和缺 EULA 的服务端均不接收候选")
    void onlineHelpLockUpdateAndStandaloneServerKeepWcpeOut(@TempDir Path projectDir) throws IOException {
        writeWcpeProject(projectDir, "real", nonPreparationProbe());
        Path cache = projectDir.resolve("unused-wcpe");
        writeWcpeProperties(projectDir, cache.toString());

        BuildResult help = onlineRunner(projectDir, "help", WCPE_OPT_IN).build();
        assertTaskOutcome(help, ":help", TaskOutcome.SUCCESS);
        assertNoPreparation(help, projectDir);
        assertNull(help.task(SERVER_TASK), "帮助不得运行服务端");
        assertFalse(help.getOutput().contains(WCPE_PROBE), "帮助不得触发执行期探针");

        BuildResult other = onlineRunner(projectDir, UPDATE_TASK, SERVER_TASK, WCPE_OPT_IN, "--continue")
                .buildAndFail();
        assertTaskOutcome(other, UPDATE_TASK, TaskOutcome.FAILED);
        assertTaskOutcome(other, SERVER_TASK, TaskOutcome.FAILED);
        for (String task : List.of(UPDATE_TASK, SERVER_TASK)) {
            assertTrue(other.getOutput().contains(WCPE_PROBE + "NON-PREPARE=" + task),
                    () -> "非准备任务应实际运行探针且不接收 WCPE 输入：" + task + "\n" + other.getOutput());
        }
        assertTrue(other.getOutput().contains(WCPE_PROBE + "LOCK-ABORT"), "测试必须在锁更新联网动作前中止");
        assertTrue(other.getOutput().contains("AICL-FABRIC-SERVER-EULA"), "服务端应由生产 EULA 守卫拒绝");
        assertNull(other.task(PREPARE_TASK), "独立锁更新和未通过守卫的服务端不得调度正式准备");
        assertNoGeneratedFiles(projectDir);
        assertFalse(Files.exists(cache), "非准备入口不得创建外部候选目录");
    }

    private static GradleRunner runner(Path projectDir, String... tasksAndOptions) {
        List<String> arguments = new ArrayList<>(List.of(tasksAndOptions));
        arguments.add("--offline");
        return onlineRunner(projectDir, arguments.toArray(String[]::new));
    }

    private static GradleRunner onlineRunner(Path projectDir, String... tasksAndOptions) {
        List<String> arguments = new ArrayList<>(List.of(tasksAndOptions));
        arguments.addAll(List.of("--configuration-cache", "--no-build-cache", "--console=plain",
                "-Dorg.gradle.unsafe.isolated-projects=true"));
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(arguments);
    }

    private static void writeRealProject(Path projectDir, String version) throws IOException {
        writeProject(projectDir, version, "real", "");
    }

    private static void writeWcpeProject(Path projectDir, String mode, String script) throws IOException {
        // 不提供正式 v2 锁，在线探针之后仍由准备任务自己的缺锁守卫阻止联网。
        writeProject(projectDir, "1.21.11", mode, """

                def actualGradleUserHome = gradle.gradleUserHomeDir.absolutePath
                tasks.named('loomFabricPrepare', cn.allinmc.loom.gradle.internal.fabric.FabricPrepareTask) {
                    doFirst { task ->
                        task.logger.lifecycle('%1$sCACHE=' + task.wcpeCacheDirectory.getOrElse('%2$s'))
                        task.logger.lifecycle('%1$sHOME=' + task.wcpeGradleUserHome.getOrElse('%2$s'))
                        task.logger.lifecycle('%1$sACTUAL-HOME=' + actualGradleUserHome)
                        task.logger.lifecycle('%1$sOUTPUT=' + (task.outputDirectory.orNull?.asFile?.absolutePath ?: '%2$s'))
                    }
                }
                """.formatted(WCPE_PROBE, UNSET) + script);
        writeWcpeProperties(projectDir, null);
    }

    private static String nonPreparationProbe() {
        return """

                loom.fabricBuild.serverSmokeEnabled = true
                ['loomUpdateFabricMappingLock', 'loomFabricRunServer'].each { taskName ->
                    tasks.named(taskName) {
                        doFirst { task ->
                            def inputs = task.inputs.properties
                            if (inputs.containsKey('wcpeCacheDirectory') || inputs.containsKey('wcpeGradleUserHome')) {
                                throw new GradleException('非准备任务不得接收 WCPE 输入')
                            }
                            task.logger.lifecycle('%1$sNON-PREPARE=' + task.path)
                            if (task.name == 'loomUpdateFabricMappingLock') {
                                throw new GradleException('%1$sLOCK-ABORT: 测试在原有锁更新联网动作前中止')
                            }
                        }
                    }
                }
                """.formatted(WCPE_PROBE);
    }

    private static void writeWcpeProperties(Path projectDir, String cacheDirectory) throws IOException {
        Properties properties = new Properties();
        if (cacheDirectory != null) {
            properties.setProperty("systemProp.fabric.loom.cache.dir", cacheDirectory);
        }
        try (var output = Files.newOutputStream(projectDir.resolve("gradle.properties"))) {
            properties.store(output, null);
        }
        // JDK 工具链配置以 APPEND 方式追加：helper 已按 properties 格式手工生成（含路径转义），
        // 若交给 Properties.store 再写一遍会被二次转义破坏，故与上面的 WCPE 属性分两次写入。
        Files.writeString(projectDir.resolve("gradle.properties"),
                FabricTestToolchain.jdk21ToolchainGradleProperties(), StandardOpenOption.APPEND);
    }

    private static BuildResult prepareWithoutLock(Path projectDir, GradleRunner runner) throws IOException {
        BuildResult result = runner.buildAndFail();
        assertPreparationFailure(result, projectDir, "AICL-FABRIC-LOCK-MISSING");
        Path output = prepareOutput(result);
        assertTrue(output.startsWith(projectDir.toRealPath().resolve("build/allinmc-loom/fabric")),
                "准备输出必须声明在测试项目的私有构建目录内");
        assertFalse(Files.exists(output.resolve("sources.json")), "缺锁的准备不得生成正式来源清单");
        return result;
    }

    private static void assertExplicitWcpeDirectory(BuildResult result, String expected) {
        assertEquals(expected, probeValue(result, "CACHE"), "显式 WCPE 路径必须原样传给准备任务");
        assertEquals(UNSET, probeValue(result, "HOME"), "显式目录不得同时传入默认 Gradle User Home");
    }

    private static Path assertDefaultWcpeHome(BuildResult result) {
        assertEquals(UNSET, probeValue(result, "CACHE"), "默认目录不得伪装成显式目录覆盖");
        String actualHome = probeValue(result, "ACTUAL-HOME");
        assertEquals(actualHome, probeValue(result, "HOME"), "默认根必须基于此次构建的实际 Gradle User Home");
        assertTrue(Path.of(actualHome).isAbsolute(), "实际 Gradle User Home 必须是绝对路径");
        return prepareOutput(result);
    }

    private static void assertNoWcpeSelection(BuildResult result) {
        assertEquals(UNSET, probeValue(result, "CACHE"), "当前准备任务不得接收显式 WCPE 目录");
        assertEquals(UNSET, probeValue(result, "HOME"), "当前准备任务不得接收用来选择默认缓存的 Gradle User Home");
    }

    private static Path prepareOutput(BuildResult result) {
        String value = probeValue(result, "OUTPUT");
        assertNotEquals(UNSET, value, "正式在线准备应声明本次调用的输出目录");
        return Path.of(value);
    }

    private static String probeValue(BuildResult result, String key) {
        String prefix = WCPE_PROBE + key + "=";
        List<String> values = result.getOutput().lines()
                .filter(line -> line.startsWith(prefix))
                .map(line -> line.substring(prefix.length()))
                .toList();
        assertEquals(1, values.size(), () -> "执行期探针应只记录一次 " + key + "\n" + result.getOutput());
        return values.get(0);
    }

    private static void writeProject(Path projectDir, String version, String mode, String suffix) throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'fabric-official-sources'\n");
        Files.writeString(projectDir.resolve("gradle.properties"), FabricTestToolchain.jdk21ToolchainGradleProperties());
        Files.writeString(projectDir.resolve("build.gradle"), """
                plugins { id 'cn.allinmc.loom' }
                loom {
                    minecraft { version = '%s' }
                    loaders { fabric() }
                    fabricBuild {
                        enabled = true
                        mode = '%s'
                        compilerRelease = 21
                        targetNamespace = 'intermediary'
                        sourceRoots = ['src/main/java']
                    }
                }
                """.formatted(version, mode) + suffix);
        Path sourceRoot = Files.createDirectories(projectDir.resolve("src/main/java"));
        Files.writeString(sourceRoot.resolve("Example.java"), "final class Example {}\n");
    }

    private static void writeLegacyLock(Path projectDir) throws IOException {
        Path lockDirectory = Files.createDirectories(projectDir.resolve("gradle"));
        Files.writeString(lockDirectory.resolve("allinmc-loom.lock"), LEGACY_LOCK_CONTENT);
    }

    private static void assertNoPreparation(BuildResult result, Path projectDir) {
        assertNull(result.task(PREPARE_TASK), "帮助和校验不得执行准备任务");
        assertNull(result.task(UPDATE_TASK), "帮助和校验不得更新 Fabric 映射锁");
        assertNoGeneratedFiles(projectDir);
    }

    private static void assertNoGeneratedFiles(Path projectDir) {
        assertFalse(Files.exists(projectDir.resolve("build/allinmc-loom")), "不得生成准备或构建输出");
        assertNoRemoteLock(projectDir);
        assertFalse(Files.exists(projectDir.resolve("gradle/allinmc-loom.lock")), "不得创建旧映射锁");
    }

    private static void assertPreparationFailure(BuildResult result, Path projectDir, String diagnostic) {
        assertTrue(result.getOutput().contains(diagnostic),
                () -> "应显示稳定错误码 " + diagnostic + "，实际输出：\n" + result.getOutput());
        assertTaskOutcome(result, PREPARE_TASK, TaskOutcome.FAILED);
        for (String taskPath : DOWNSTREAM_TASKS) {
            assertNull(result.task(taskPath), "准备失败后不能执行下游任务 " + taskPath);
        }
        assertNull(result.task(UPDATE_TASK), "准备失败时不能隐式更新 Fabric 映射锁");
        assertFalse(Files.exists(projectDir.resolve("build/allinmc-loom/fabric-published")), "准备失败不能发布构件");
        assertNoRemoteLock(projectDir);
    }

    private static void assertNoRemoteLock(Path projectDir) {
        assertFalse(Files.exists(projectDir.resolve("gradle/allinmc-loom.fabric-mapping.lock")),
                "不得创建正式 Fabric 映射锁");
    }

    private static void assertTaskOutcome(BuildResult result, String taskPath, TaskOutcome outcome) {
        BuildTask task = result.task(taskPath);
        assertNotNull(task, "应调度任务 " + taskPath);
        assertEquals(outcome, task.getOutcome(), "任务结果不符合预期：" + taskPath);
    }
}
