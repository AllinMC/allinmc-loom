package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 仅执行本地合成 Java 主类，不需要游戏或对外网络。 */
@EnabledOnOs(OS.LINUX)
@Timeout(20)
final class FabricServerRunnerTest {
    private static final String INVOCATION = "invocation-synthetic";
    private static final String TARGET = "fabric-1.21.11-0.20.1";
    private static final String MOD_ID = "smoke_probe";
    private static final String SUCCESS_FILE = "server-smoke.json";
    private static final String FAILURE_FILE = "server-smoke-failure.json";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int TEST_LOG_LIMIT = 256 * 1024;
    private static final Path LAUNCHER = Path.of(System.getProperty("java.home"), "bin", "java");
    private static final int JAVA_FEATURE = Runtime.version().feature();
    private static final FabricServerRunner.JavaIdentity JAVA = new FabricServerRunner.JavaIdentity(
            JAVA_FEATURE, System.getProperty("java.vendor"), System.getProperty("java.runtime.version"));

    @TempDir
    Path temporary;

    @Test
    @DisplayName("并行排空两路输出后验证双信号和回环握手，正常停机才原子发布带摘要的报告")
    void publishesOnlyAfterVerifiedStopAndDrainedLogs() throws Exception {
        FabricServerInputs inputs = inputs("success");
        Path run = inputs.gameDirectory().getParent();
        runner().run(inputs, LAUNCHER, JAVA, INVOCATION, TARGET);

        Path reportPath = run.resolve(SUCCESS_FILE);
        JsonNode report = JSON.readTree(reportPath.toFile());
        assertEquals("PASSED", report.path("status").asText());
        assertEquals(INVOCATION, report.path("invocationId").asText());
        assertEquals(TARGET, report.path("targetToken").asText());
        assertEquals(JAVA_FEATURE, report.path("runtimeJava").path("feature").asInt());
        assertEquals("stdin", report.path("stop").path("method").asText());
        assertEquals(0, report.path("stop").path("exitCode").asInt(-1));
        assertEquals(MOD_ID, report.path("signals").path("modInitialized").path("modId").asText());
        assertTrue(report.path("signals").path("loopbackConnected").asBoolean());
        assertEquals("verified-by-inputs", report.path("provenance").path("server").asText());
        assertFalse(Files.readString(reportPath).contains(temporary.toString()));
        assertFalse(Files.exists(run.resolve(FAILURE_FILE)));
        verifyLog(run, report, "stdout");
        verifyLog(run, report, "stderr");
        assertTrue(Files.readString(run.resolve("stdout.log")).contains("受控停机已收到"));
        assertTrue(Files.readString(run.resolve("stderr.log")).contains("标准错误排空完成"));
        verifyNoLiveProcess(inputs.gameDirectory().resolve("root.pid"));

        byte[] original = Files.readAllBytes(reportPath);
        FabricServerException existing = assertThrows(FabricServerException.class,
                () -> runner().run(inputs, LAUNCHER, JAVA, INVOCATION, TARGET));
        assertEquals("AICL-FABRIC-SERVER-WORKSPACE", existing.code());
        assertArrayEquals(original, Files.readAllBytes(reportPath));
        assertFalse(Files.exists(run.resolve(FAILURE_FILE)));
    }

    @ParameterizedTest(name = "[{index}] {2}")
    @CsvSource({
        "wrongNonce,START_TIMEOUT,旧探针 nonce 不计入本次初始化",
        "stderrProbe,START_TIMEOUT,标准错误中的探针不计为初始化",
        "partialReady,START_TIMEOUT,不完整就绪行不能触发停机",
        "noSocket,START_TIMEOUT,没有同端口回环握手不算就绪",
        "missingSignals,START_TIMEOUT,持续存活但缺少两类信号必须超时",
        "earlyZero,EARLY_EXIT,发送停机前即退出零也不能成功",
        "earlyNonZero,EARLY_EXIT,非零早退失败且无成功报告",
        "stopTimeout,STOP_TIMEOUT,收到停机但还运行必须清理",
        "nonZero,EXIT_NONZERO,受控停机后的非零退出必须失败",
        "stderrFlood,OUTPUT_LIMIT,标准错误总量超限时保留有界日志",
        "longLine,OUTPUT_LIMIT,单行超限时保留有界日志"
    })
    @DisplayName("进程未满足完整生命周期合同就失败且不发布成功报告")
    void rejectsInvalidAttempt(String mode, String code, String scenario) throws Exception {
        FabricServerInputs inputs = inputs(mode);
        FabricServerException failure = assertThrows(FabricServerException.class,
                () -> runner().run(inputs, LAUNCHER, JAVA, INVOCATION, TARGET), scenario);
        verifyFailure(inputs, failure, code);
        if ("stopTimeout".equals(mode) || "nonZero".equals(mode)) {
            assertTrue(Files.readString(inputs.gameDirectory().getParent().resolve("stdout.log"))
                    .contains("受控停机已收到"));
        }
    }

    @Test
    @DisplayName("两类日志均匹配但端口被其他进程占用时不向服务端发送停机命令")
    void refusesListenerOwnedByDifferentProcess() throws Exception {
        FabricServerInputs inputs = inputs("foreignListener");
        Path game = inputs.gameDirectory();
        AtomicReference<Throwable> result = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                new FabricServerRunner(Duration.ofSeconds(12), Duration.ofSeconds(1), TEST_LOG_LIMIT, 4096,
                        JAVA_FEATURE).run(inputs, LAUNCHER, JAVA, INVOCATION, TARGET);
            } catch (Throwable failure) {
                result.set(failure);
            }
        });
        thread.start();
        try {
            awaitFile(game.resolve("awaiting-listener"));
            Properties properties = new Properties();
            try (var input = Files.newInputStream(game.resolve("server.properties"))) {
                properties.load(input);
            }
            int port = Integer.parseInt(properties.getProperty("server-port"));
            try (ServerSocketChannel foreign = ServerSocketChannel.open(StandardProtocolFamily.INET)) {
                foreign.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port), 1);
                Files.createFile(game.resolve("foreign-port-ready"));
                thread.join(Duration.ofSeconds(5).toMillis());
                assertFalse(thread.isAlive(), "回环连接不应等到启动超时才拒绝外部端口");
                assertTrue(foreign.isOpen(), "不得停止其他服务");
            }
        } finally {
            thread.interrupt();
            thread.join(Duration.ofSeconds(5).toMillis());
        }
        verifyFailure(inputs, assertInstanceOf(FabricServerException.class, result.get()), "PORT");
        assertFalse(Files.readString(game.getParent().resolve("stdout.log")).contains("受控停机已收到"));
    }

    @Test
    @DisplayName("主进程受控退出后仍有已观察子进程则失败并强制清理该子进程")
    void rejectsAndCleansResidualDescendant() throws Exception {
        FabricServerInputs inputs = inputs("descendant");
        FabricServerException failure = assertThrows(FabricServerException.class,
                () -> runner().run(inputs, LAUNCHER, JAVA, INVOCATION, TARGET));
        verifyFailure(inputs, failure, "DESCENDANTS");
        verifyNoLiveProcess(inputs.gameDirectory().resolve("descendant.pid"));
    }

    @Test
    @DisplayName("取消任务会杀死进程、收敛输出、保留中断标志且仅写失败记录")
    void interruptionCancelsProcessAndPreservesInterrupt() throws Exception {
        FabricServerInputs inputs = inputs("missingSignals");
        AtomicReference<Throwable> result = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread thread = new Thread(() -> {
            try {
                new FabricServerRunner(Duration.ofSeconds(12), Duration.ofSeconds(1), TEST_LOG_LIMIT, 4096,
                        JAVA_FEATURE).run(inputs, LAUNCHER, JAVA, INVOCATION, TARGET);
            } catch (Throwable failure) {
                result.set(failure);
                interrupted.set(Thread.currentThread().isInterrupted());
            }
        });
        thread.start();
        try {
            awaitFile(inputs.gameDirectory().resolve("root.pid"));
        } finally {
            thread.interrupt();
            thread.join(Duration.ofSeconds(8).toMillis());
        }
        assertFalse(thread.isAlive(), "任务线程不得在取消后继续运行");
        assertTrue(interrupted.get(), "清理后必须恢复中断标志");
        verifyFailure(inputs, assertInstanceOf(FabricServerException.class, result.get()), "CANCELLED");
    }

    @Test
    @DisplayName("无法启动显式 Java 启动器保留稳定诊断，不回退宿主 JVM")
    void launchFailureDoesNotFallBack() throws Exception {
        FabricServerInputs inputs = inputs("success");
        FabricServerException failure = assertThrows(FabricServerException.class,
                () -> runner().run(inputs, temporary.resolve("not-a-launcher"), JAVA, INVOCATION, TARGET));
        assertEquals("AICL-FABRIC-SERVER-LAUNCH", failure.code());
        assertFalse(Files.exists(inputs.gameDirectory().resolve("root.pid")));
        assertFalse(Files.exists(inputs.gameDirectory().getParent().resolve(SUCCESS_FILE)));
        assertTrue(Files.exists(inputs.gameDirectory().getParent().resolve(FAILURE_FILE)));
    }

    @Test
    @DisplayName("服务端拒绝非法工作区标识且不认领目录")
    void validatesWorkspaceTokensBeforeClaim() throws Exception {
        FabricServerInputs inputs = inputs("success");
        Path run = inputs.gameDirectory().getParent();
        Path launcher = temporary.resolve("not-a-launcher");
        for (String token : List.of("", "..", "_first", "编号", "draft/1", "draft\\1", "a".repeat(129))) {
            FabricServerException badInvocation = assertThrows(FabricServerException.class,
                    () -> runner().run(inputs, launcher, JAVA, token, TARGET));
            FabricServerException badTarget = assertThrows(FabricServerException.class,
                    () -> runner().run(inputs, launcher, JAVA, INVOCATION, token));
            assertEquals("AICL-FABRIC-SERVER-WORKSPACE", badInvocation.code());
            assertEquals("AICL-FABRIC-SERVER-WORKSPACE", badTarget.code());
        }
        assertFalse(Files.exists(run.resolve(".runner-claimed")), "非法标识不得认领工作区");
        assertFalse(Files.exists(run.resolve(FAILURE_FILE)), "非法标识不得写失败报告");
        String maximumLength = "a" + "9".repeat(124) + "._-";
        FabricServerException accepted = assertThrows(FabricServerException.class,
                () -> runner().run(inputs, launcher, JAVA, maximumLength, maximumLength));
        assertEquals("AICL-FABRIC-SERVER-LAUNCH", accepted.code(), "合规边界标识通过认领并到达启动检查");
    }

    private FabricServerInputs inputs(String mode) throws Exception {
        Path game = Files.createDirectories(temporary.resolve("运行目录 含空格/server-smoke/game"));
        Files.writeString(game.resolve("scenario.txt"), mode);
        Path inputs = Files.createDirectory(game.getParent().resolve("inputs"));
        Path mappings = Files.createFile(inputs.resolve("mappings.tiny"));
        Path server = Files.createFile(inputs.resolve("server.jar"));
        Path classes = Path.of(FabricServerRunnerProcessHelper.class.getProtectionDomain().getCodeSource().getLocation()
                .toURI());
        return new FabricServerInputs(game, server, mappings, List.of(classes),
                FabricServerRunnerProcessHelper.class.getName(), MOD_ID, Map.of("server", "verified-by-inputs"));
    }

    private static FabricServerRunner runner() {
        return new FabricServerRunner(Duration.ofSeconds(2), Duration.ofMillis(800), TEST_LOG_LIMIT, 4096, JAVA_FEATURE);
    }

    private static void verifyLog(Path run, JsonNode report, String stream) throws Exception {
        JsonNode log = report.path("logs").path(stream);
        assertEquals(stream + ".log", log.path("path").asText());
        byte[] bytes = Files.readAllBytes(run.resolve(stream + ".log"));
        assertTrue(bytes.length > 64 * 1024, "输出必须足以使未并行排空的管道阻塞");
        assertEquals(bytes.length, log.path("bytes").asLong(-1));
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
                log.path("sha256").asText());
    }

    private static void verifyFailure(FabricServerInputs inputs, FabricServerException failure, String code)
            throws Exception {
        Path run = inputs.gameDirectory().getParent();
        assertEquals("AICL-FABRIC-SERVER-" + code, failure.code());
        assertFalse(Files.exists(run.resolve(SUCCESS_FILE)));
        JsonNode report = JSON.readTree(run.resolve(FAILURE_FILE).toFile());
        assertEquals("FAILED", report.path("status").asText());
        assertEquals(failure.code(), report.path("diagnostic").path("code").asText());
        assertEquals(failure.field(), report.path("diagnostic").path("field").asText());
        assertFalse(Files.readString(run.resolve(FAILURE_FILE)).contains(run.toString()));
        assertTrue(Files.size(run.resolve("stdout.log")) <= TEST_LOG_LIMIT);
        assertTrue(Files.size(run.resolve("stderr.log")) <= TEST_LOG_LIMIT);
        verifyNoLiveProcess(inputs.gameDirectory().resolve("root.pid"));
    }

    private static void awaitFile(Path path) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (!Files.exists(path) && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(Files.exists(path), "合成进程未到达预期同步点");
    }

    private static void verifyNoLiveProcess(Path pidFile) throws Exception {
        long pid = Long.parseLong(Files.readString(pidFile));
        Path stat = Path.of("/proc", Long.toString(pid), "stat");
        if (Files.exists(stat)) {
            try {
                String value = Files.readString(stat);
                char state = value.charAt(value.lastIndexOf(')') + 2);
                assertTrue(state == 'Z' || state == 'X', "已观察进程不得仍可运行");
            } catch (java.nio.file.NoSuchFileException gone) {
                // 进程刚被回收，亦已收敛。
            }
        }
    }
}
