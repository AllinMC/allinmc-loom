package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import groovy.json.JsonSlurper;
import groovy.lang.GroovyClassLoader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import javax.tools.ToolProvider;
import org.codehaus.groovy.control.CompilationUnit;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.Phases;
import org.codehaus.groovy.tools.GroovyClass;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(OS.LINUX)
@DisplayName("正式 Fabric 服务端任务的纯合成 Java 21 TestKit")
class FabricServerSmokeSyntheticTest {
    private static final String EULA = "# synthetic test input\neula=true\n";
    private static final String WORKSPACES = "build/synthetic";
    private static final String SUCCESS = "server-smoke.json";
    private static final String FAILURE = "server-smoke-failure.json";

    @Test
    @DisplayName("配置缓存首存再复用，在开启构建缓存时两次仍实际运行 Java 21")
    void reusesConfigurationCacheWhileRunningEachInvocation(@TempDir Path project) throws Exception {
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'synthetic-server-cache'\n");
        writeProject(project);
        GradleRunner runner = runner(project, "runSyntheticServer", "--configuration-cache", "--build-cache");

        BuildResult first = runner.build();
        assertSuccessTask(first, ":");
        assertTrue(first.getOutput().contains("Configuration cache entry stored"), first::getOutput);
        Path firstRun = only(runs(project));
        assertSuccess(firstRun, "success");
        byte[] firstResult = Files.readAllBytes(firstRun.resolve(SUCCESS));
        byte[] firstStdout = Files.readAllBytes(firstRun.resolve("stdout.log"));

        BuildResult second = runner.build();
        assertSuccessTask(second, ":");
        assertTrue(second.getOutput().contains("Reusing configuration cache"), second::getOutput);
        List<Path> allRuns = runs(project);
        assertEquals(2, allRuns.size(), "配置缓存复用时也应为本次调用选取新目录");
        Path secondRun = only(allRuns.stream().filter(path -> !path.equals(firstRun)).toList());
        assertSuccess(secondRun, "success");
        assertNotEquals(initialization(firstRun), initialization(secondRun), "每个实际子进程必须收到本次 nonce");
        assertArrayEquals(firstResult, Files.readAllBytes(firstRun.resolve(SUCCESS)), "复用后不应修改旧结果");
        assertArrayEquals(firstStdout, Files.readAllBytes(firstRun.resolve("stdout.log")), "复用后不应修改旧日志");
        assertEquals(EULA, Files.readString(project.resolve("user-eula.txt")), "用户同意文件保持原样");
    }

    @Test
    @DisplayName("隔离项目模式下两个项目独立运行并复用配置缓存")
    void isolatedProjectsRunBothSyntheticServers(@TempDir Path project) throws Exception {
        Files.writeString(project.resolve("settings.gradle"), """
                rootProject.name = 'synthetic-server-isolation'
                include('first', 'second')
                """);
        writeProperties(project);
        Path first = Files.createDirectory(project.resolve("first"));
        Path second = Files.createDirectory(project.resolve("second"));
        writeProject(first);
        writeProject(second);
        GradleRunner runner = runner(project, ":first:runSyntheticServer", ":second:runSyntheticServer",
                "--configuration-cache", "--isolated-projects", "--parallel", "--build-cache");

        BuildResult stored = runner.build();
        assertTrue(stored.getOutput().contains("Configuration cache entry stored"), stored::getOutput);
        assertSuccessTask(stored, ":first:");
        assertSuccessTask(stored, ":second:");
        Path firstOld = only(runs(first));
        Path secondOld = only(runs(second));
        assertSuccess(firstOld, "success");
        assertSuccess(secondOld, "success");

        BuildResult reused = runner.build();
        assertTrue(reused.getOutput().contains("Reusing configuration cache"), reused::getOutput);
        assertSuccessTask(reused, ":first:");
        assertSuccessTask(reused, ":second:");
        assertEquals(2, runs(first).size(), "首个项目的两次实际运行应各自留档");
        assertEquals(2, runs(second).size(), "第二个项目的两次实际运行应各自留档");
        assertSuccess(only(runs(first).stream().filter(path -> !path.equals(firstOld)).toList()), "success");
        assertSuccess(only(runs(second).stream().filter(path -> !path.equals(secondOld)).toList()), "success");
    }

    @Test
    @DisplayName("EULA 内容无效时构件仍已发布，但不进入准备运行或伪造成功")
    void invalidEulaCannotStartAChild(@TempDir Path project) throws Exception {
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'synthetic-eula-rejection'\n");
        writeProject(project);
        Files.writeString(project.resolve("user-eula.txt"), "eula=false\n");
        BuildResult result = runner(project, "runSyntheticServer", "--configuration-cache").buildAndFail();

        assertSyntheticOutcome(result, ":", TaskOutcome.FAILED);
        assertTrue(result.getOutput().contains("AICL-FABRIC-SERVER-EULA"), result::getOutput);
        Path work = only(workspaces(project));
        assertCommitted(work);
        Path run = work.resolve("server-smoke");
        assertFalse(Files.exists(run.resolve(SUCCESS)), "未同意 EULA 不得生成成功结果");
        assertFalse(Files.exists(run.resolve("game")), "未同意 EULA 不得准备游戏目录");
        assertFalse(Files.exists(run.resolve("stdout.log")), "未同意 EULA 不得启动子进程");
        assertEquals("eula=false\n", Files.readString(project.resolve("user-eula.txt")));
    }

    @Test
    @DisplayName("并发调用同时监听独立端口，无 nonce 的零退出不能冒充成功且不影响对端")
    void independentCallsRejectForgedMarkerWithoutAffectingPeer(@TempDir Path project) throws Exception {
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'synthetic-parallel-server'\n");
        writeProject(project);
        GradleRunner good = concurrentRunner(project, "pair-success");
        GradleRunner forged = concurrentRunner(project, "pair-forged");
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            Future<BuildResult> success = callers.submit(good::build);
            Future<BuildResult> failure = callers.submit(forged::buildAndFail);
            assertSuccessTask(success.get(4, TimeUnit.MINUTES), ":");
            BuildResult failureResult = failure.get(4, TimeUnit.MINUTES);
            assertSyntheticOutcome(failureResult, ":", TaskOutcome.FAILED);
            assertTrue(failureResult.getOutput().contains("AICL-FABRIC-SERVER-"), failureResult::getOutput);
        } finally {
            callers.shutdownNow();
            assertTrue(callers.awaitTermination(30, TimeUnit.SECONDS), "等待两个 TestKit 调用结束");
        }

        List<Path> all = runs(project);
        assertEquals(2, all.size(), "两个 Gradle 构建必须拥有独立工作区");
        Path goodRun = only(all.stream().filter(run -> Files.isRegularFile(run.resolve(SUCCESS))).toList());
        Path badRun = only(all.stream().filter(run -> !run.equals(goodRun)).toList());
        assertSuccess(goodRun, "pair-success");
        assertCommitted(badRun.getParent());
        String badStdout = Files.readString(badRun.resolve("stdout.log"));
        assertTrue(badStdout.contains("[Server thread/INFO]: Done (0.123s)!"), badStdout);
        assertTrue(badStdout.lines().anyMatch(line -> line.equals("AICL_SERVER_MOD_INITIALIZED:synthetic_probe")), badStdout);
        assertTrue(badStdout.contains("SYNTHETIC_FORGED_ZERO"), badStdout);
        assertFalse(badStdout.contains("AICL_SERVER_MOD_INITIALIZED:synthetic_probe:"), badStdout);
        assertTrue(Files.readString(badRun.resolve("stderr.log")).contains("SYNTHETIC_STDERR:pair-forged"));
        Map<?, ?> failure = json(badRun.resolve(FAILURE));
        assertEquals("FAILED", failure.get("status"));
        assertEquals(badRun.getParent().getFileName().toString(), failure.get("invocationId"));
        assertEquals("AICL-FABRIC-SERVER-EARLY_EXIT", object(failure, "diagnostic").get("code"));
        assertFalse(Files.exists(badRun.resolve(SUCCESS)), "缺少 nonce 不得发布成功报告");
        assertNotEquals(port(goodRun), port(badRun), "已同时绑定的两个实际进程必须用不同回环端口");
        assertNotEquals(goodRun.resolve("game"), badRun.resolve("game"));
    }

    private static GradleRunner concurrentRunner(Path project, String behavior) throws IOException {
        Path testKitDir = Files.createDirectory(project.resolve("testkit-" + behavior));
        Path cacheDir = Files.createDirectory(project.resolve("cache-" + behavior));
        return runner(project, "runSyntheticServer", "--no-configuration-cache",
                "--project-cache-dir", cacheDir.toString(), "-PsyntheticBehavior=" + behavior)
                .withTestKitDir(testKitDir.toFile());
    }

    private static GradleRunner runner(Path project, String... arguments) {
        List<String> tasks = new ArrayList<>(List.of(arguments));
        tasks.addAll(List.of("--console=plain", "--max-workers=2"));
        // 这里只执行测试子类。在这些临时工程内没有远端仓库、工具链下载或真实 Fabric 准备节点。
        return GradleRunner.create().withProjectDir(project.toFile()).withArguments(tasks).forwardOutput();
    }

    private static void assertSuccessTask(BuildResult result, String prefix) {
        assertSyntheticOutcome(result, prefix, TaskOutcome.SUCCESS);
    }

    private static void assertSyntheticOutcome(BuildResult result, String prefix, TaskOutcome expected) {
        BuildTask publish = result.task(prefix + "publishSyntheticMod");
        BuildTask smoke = result.task(prefix + "runSyntheticServer");
        assertNotNull(publish, result::getOutput);
        assertEquals(TaskOutcome.SUCCESS, publish.getOutcome(), result::getOutput);
        assertNotNull(smoke, result::getOutput);
        assertEquals(expected, smoke.getOutcome(), result::getOutput);
        for (String task : List.of("loomFabricRunServer", "loomFabricPrepare", "loomFabricCompile", "loomFabricRemap",
                "loomFabricPackage", "loomFabricPublish", "loomUpdateFabricMappingLock")) {
            assertNull(result.task(prefix + task), result::getOutput);
        }
    }

    private static void assertSuccess(Path run, String behavior) throws IOException {
        assertCommitted(run.getParent());
        assertEquals("17", Files.readString(run.getParent().resolve("host-java.txt")), "Gradle 宿主必须为 Java 17");
        assertFalse(Files.exists(run.resolve(FAILURE)), "成功任务不应生成失败结果");
        Map<?, ?> report = json(run.resolve(SUCCESS));
        assertFalse(Files.readString(run.resolve(SUCCESS)).contains(run.toString()), "报告不得含机器绝对路径");
        assertEquals(1, report.get("schemaVersion"));
        assertEquals("PASSED", report.get("status"));
        assertEquals(run.getParent().getFileName().toString(), report.get("invocationId"));
        assertEquals("fabric-1-21-11", report.get("targetToken"));
        Map<?, ?> startup = object(report, "startup");
        assertEquals("synthetic.SyntheticLoader", startup.get("mainClass"));
        assertEquals("127.0.0.1", startup.get("address"));
        assertEquals(port(run), startup.get("port"));
        Map<?, ?> runtime = object(report, "runtimeJava");
        assertEquals(21, runtime.get("feature"));
        assertFalse(runtime.get("vendor").toString().isBlank());
        assertFalse(runtime.get("runtimeVersion").toString().isBlank());
        Map<?, ?> signals = object(report, "signals");
        assertEquals(true, signals.get("loopbackConnected"));
        assertEquals(Map.of("modId", "synthetic_probe", "nonceMatched", true, "stream", "stdout"),
                object(signals, "modInitialized"));
        assertEquals(Map.of("method", "stdin", "exitCode", 0, "cleanupComplete", true), object(report, "stop"));
        assertLogDigest(run, object(report, "logs"), "stdout");
        assertLogDigest(run, object(report, "logs"), "stderr");
        String stdout = Files.readString(run.resolve("stdout.log"));
        assertTrue(stdout.contains("SYNTHETIC_RUNTIME_JAVA:21"), stdout);
        assertTrue(stdout.contains("[Server thread/INFO]: Done (0.123s)!"), stdout);
        assertTrue(stdout.contains("SYNTHETIC_STOP:stdin"), stdout);
        assertTrue(Files.readString(run.resolve("stderr.log")).contains("SYNTHETIC_STDERR:" + behavior));
        assertTrue(initialization(run).matches("AICL_SERVER_MOD_INITIALIZED:synthetic_probe:[^: \\t]+"), stdout);
        assertEquals(EULA, Files.readString(run.resolve("game/eula.txt")), "EULA 必须按原始字节复制");
        try (var mods = Files.list(run.resolve("game/mods"))) {
            assertEquals(1, mods.count(), "游戏目录只应含本次验证的模组");
        }
    }

    private static void assertCommitted(Path work) throws IOException {
        Map<?, ?> publish = json(work.resolve("publish.json"));
        assertEquals("COMMITTED", publish.get("status"));
        Path expected = work.resolve("publication/manifests").resolve(work.getFileName()).resolve("fabric-1-21-11.json");
        assertEquals(expected, Path.of(publish.get("manifest").toString()));
        assertEquals("COMMITTED", json(expected).get("status"), "本调用的正式发布清单应保持原样");
    }

    private static void assertLogDigest(Path run, Map<?, ?> logs, String stream) throws IOException {
        Map<?, ?> log = object(logs, stream);
        String relative = stream + ".log";
        assertEquals(relative, log.get("path"));
        byte[] bytes = Files.readAllBytes(run.resolve(relative));
        assertEquals(bytes.length, ((Number) log.get("bytes")).intValue());
        try {
            assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), log.get("sha256"));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 缺少 SHA-256", exception);
        }
    }

    private static Map<?, ?> object(Map<?, ?> value, String field) {
        Object child = value.get(field);
        assertTrue(child instanceof Map<?, ?>, () -> "报告字段必须是对象：" + field);
        return (Map<?, ?>) child;
    }

    private static Map<?, ?> json(Path path) throws IOException {
        return (Map<?, ?>) new JsonSlurper().parseText(Files.readString(path));
    }

    private static String initialization(Path run) throws IOException {
        return only(Files.readAllLines(run.resolve("stdout.log")).stream()
                .filter(line -> line.startsWith("AICL_SERVER_MOD_INITIALIZED:")).toList());
    }

    private static int port(Path run) throws IOException {
        String marker = only(Files.readAllLines(run.resolve("stdout.log")).stream()
                .filter(line -> line.startsWith("SYNTHETIC_PORT:")).toList());
        return Integer.parseInt(marker.substring("SYNTHETIC_PORT:".length()));
    }

    private static List<Path> runs(Path project) throws IOException {
        return workspaces(project).stream().map(work -> work.resolve("server-smoke")).filter(Files::isDirectory).toList();
    }

    private static List<Path> workspaces(Path project) throws IOException {
        try (var paths = Files.list(project.resolve(WORKSPACES))) {
            return paths.filter(Files::isDirectory).toList();
        }
    }

    private static <T> T only(List<T> values) {
        assertEquals(1, values.size(), () -> "期待仅一项，得到 " + values);
        return values.get(0);
    }

    private static void writeProject(Path project) throws Exception {
        writeProperties(project);
        Files.writeString(project.resolve("user-eula.txt"), EULA);
        writeBuildLogic(project);
        Path fixture = Files.createDirectory(project.resolve("fixture"));
        Path source = Files.createDirectory(project.resolve("fixture-source"));
        Path loader = copyResource("fabric-server-smoke-loader.java.txt", source.resolve("SyntheticLoader.java"));
        Path interfaceSource = Files.writeString(source.resolve("DedicatedServerModInitializer.java"), """
                package net.fabricmc.api;
                public interface DedicatedServerModInitializer { void onInitializeServer(); }
                """);
        Path bundler = Files.writeString(source.resolve("Main.java"), """
                package net.minecraft.bundler;
                public final class Main {}
                """);
        Path probe = Files.writeString(source.resolve("Probe.java"), """
                package synthetic;
                import net.fabricmc.api.DedicatedServerModInitializer;
                public final class Probe implements DedicatedServerModInitializer {
                    public void onInitializeServer() {
                        String nonce = System.getProperty("aicl.fabric.smoke.nonce");
                        if (nonce == null || nonce.isBlank()) {
                            throw new IllegalStateException("缺少本次运行的 nonce");
                        }
                        System.out.println("AICL_SERVER_MOD_INITIALIZED:synthetic_probe:" + nonce);
                    }
                }
                """);
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "离线合成类需要 TestKit 宿主 JDK 的 javac");
        Set<String> expected = Set.of("synthetic/SyntheticLoader.class", "synthetic/Probe.class",
                "net/fabricmc/api/DedicatedServerModInitializer.class", "net/minecraft/bundler/Main.class");
        assertEquals(0, compiler.run(null, null, null, "--release", "17", "-proc:none",
                "-encoding", "UTF-8", "-d", fixture.toString(), loader.toString(), interfaceSource.toString(),
                bundler.toString(), probe.toString()), "合成输入类必须能由 Java 17 编译");
        try (var paths = Files.walk(fixture)) {
            assertEquals(expected, paths.filter(Files::isRegularFile).map(fixture::relativize).map(Path::toString)
                    .collect(Collectors.toSet()));
        }
    }

    private static void writeBuildLogic(Path project) throws IOException {
        Properties metadata = new Properties();
        try (InputStream bytes = resource("plugin-under-test-metadata.properties")) {
            metadata.load(bytes);
        }
        String implementation = metadata.getProperty("implementation-classpath");
        assertNotNull(implementation, "插件测试元数据必须声明实现类路径");
        List<Path> pluginClasspath = FabricTestToolchain.classpathEntries(implementation).map(Path::toAbsolutePath).toList();
        assertTrue(pluginClasspath.stream().allMatch(Files::exists), "插件实现必须来自已有本地路径");

        // 将任务类型和生产父类放到同一可重放的普通构建脚本类路径。
        Path fixturePlugin = project.resolve("synthetic-build-logic.jar");
        CompilerConfiguration config = new CompilerConfiguration();
        config.setTargetBytecode("17");
        try (GroovyClassLoader compiler = new GroovyClassLoader(FabricServerSmokeSyntheticTest.class.getClassLoader(), config);
                InputStream source = resource("fabric-server-smoke-synthetic.gradle");
                JarOutputStream jar = new JarOutputStream(Files.newOutputStream(fixturePlugin))) {
            for (Path path : pluginClasspath) {
                compiler.addURL(path.toUri().toURL());
            }
            CompilationUnit unit = new CompilationUnit(config, null, compiler);
            unit.addSource("SyntheticServerPlugin.groovy", new String(source.readAllBytes(), StandardCharsets.UTF_8));
            unit.compile(Phases.CLASS_GENERATION);
            for (GroovyClass compiled : unit.getClasses()) {
                JarEntry entry = new JarEntry(compiled.getName().replace('.', '/') + ".class");
                entry.setTime(0L);
                jar.putNextEntry(entry);
                jar.write(compiled.getBytes());
                jar.closeEntry();
            }
        }
        List<Path> classpath = new ArrayList<>(pluginClasspath);
        classpath.add(fixturePlugin.toAbsolutePath());
        String files = classpath.stream().map(path -> "'" + path.toString().replace("\\", "\\\\").replace("'", "\\'") + "'")
                .collect(Collectors.joining(", "));
        Files.writeString(project.resolve("build.gradle"), """
                buildscript { dependencies { classpath files(%s) } }
                apply plugin: cn.allinmc.loom.gradle.smokefixture.SyntheticServerPlugin
                """.formatted(files));
    }

    private static InputStream resource(String name) {
        InputStream bytes = FabricServerSmokeSyntheticTest.class.getResourceAsStream("/" + name);
        assertNotNull(bytes, () -> "找不到测试资源：" + name);
        return bytes;
    }

    private static void writeProperties(Path project) throws IOException {
        Files.writeString(project.resolve("gradle.properties"), "org.gradle.java.installations.auto-download=false\n");
    }

    private static Path copyResource(String name, Path path) throws IOException {
        try (InputStream bytes = FabricServerSmokeSyntheticTest.class.getResourceAsStream("/" + name)) {
            assertNotNull(bytes, () -> "找不到测试资源：" + name);
            Files.copy(bytes, path);
        }
        return path;
    }
}
