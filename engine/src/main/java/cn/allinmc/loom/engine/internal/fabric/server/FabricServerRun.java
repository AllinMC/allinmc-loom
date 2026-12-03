package cn.allinmc.loom.engine.internal.fabric.server;

import cn.allinmc.loom.engine.FabricServerException;
import cn.allinmc.loom.engine.FabricServerInputs;
import cn.allinmc.loom.engine.FabricServerRunner.JavaIdentity;
import cn.allinmc.loom.engine.internal.path.PathSyntax;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** 在独占调用目录内监督可信模组的 Linux 服务端验收，不提供通用命令或沙箱。 */
public final class FabricServerRun {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final Pattern JAVA_LABEL = Pattern.compile("[A-Za-z0-9 .+_()\\-]{1,160}");
    private static final Pattern MAIN_CLASS = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+");
    private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_-]{1,63}");
    private static final String REPORT = "server-smoke.json";
    private static final String FAILURE_REPORT = "server-smoke-failure.json";
    private static final String CONSOLE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Configuration status="OFF" shutdownHook="disable">
              <Appenders>
                <Console name="SmokeConsole" target="SYSTEM_OUT">
                  <PatternLayout charset="UTF-8" pattern="[%t/%level]: %msg%n"/>
                </Console>
              </Appenders>
              <Loggers><Root level="info"><AppenderRef ref="SmokeConsole"/></Root></Loggers>
            </Configuration>
            """;
    private final Duration startupTimeout;
    private final Duration stopTimeout;
    private final int logLimit;
    private final int lineLimit;
    private final int requiredJavaFeature;

    public FabricServerRun(Duration startupTimeout, Duration stopTimeout, int logLimit, int lineLimit,
            int requiredJavaFeature) {
        this.startupTimeout = startupTimeout;
        this.stopTimeout = stopTimeout;
        this.logLimit = logLimit;
        this.lineLimit = lineLimit;
        this.requiredJavaFeature = requiredJavaFeature;
    }

    public void run(FabricServerInputs inputs, Path launcher, JavaIdentity java, String invocationId, String targetToken) {
        if (!"linux".equals(System.getProperty("os.name", "").toLowerCase(Locale.ROOT))) {
            throw failure("PLATFORM", "runtime", "服务端运行验证仅支持 Linux");
        }
        if (!isWorkspaceToken(invocationId) || !isWorkspaceToken(targetToken)) {
            throw failure("WORKSPACE", "invocation", "服务端调用身份不合法");
        }
        Path game = inputs.gameDirectory();
        Path directory = claim(game);
        try {
            Map<String, Object> evidence = runAttempt(inputs, launcher, java, directory, invocationId, targetToken);
            try {
                publish(directory, REPORT, evidence, true);
            } catch (IOException | UnsupportedOperationException exception) {
                throw Thread.currentThread().isInterrupted() ? cancelled()
                        : failure("REPORT_IO", "report", "无法原子发布本次服务端的成功报告");
            }
        } catch (FabricServerException exception) {
            publishFailure(directory, invocationId, targetToken, exception);
            if ("AICL-FABRIC-SERVER-CANCELLED".equals(exception.code())) {
                Thread.currentThread().interrupt();
            }
            throw exception;
        } catch (IOException exception) {
            FabricServerException diagnostic = Thread.currentThread().isInterrupted() ? cancelled()
                    : failure("IO", "workspace", "无法完整写入本次服务端的日志、隔离配置或结果");
            publishFailure(directory, invocationId, targetToken, diagnostic);
            throw diagnostic;
        }
    }

    private static Path claim(Path game) {
        try {
            if (game.getParent() == null || !"game".equals(game.getFileName().toString()) || !game.isAbsolute()
                    || !Files.isDirectory(game, LinkOption.NOFOLLOW_LINKS) || !game.toRealPath().equals(game)) {
                throw failure("WORKSPACE", "gameDirectory", "服务端游戏目录必须是本次运行的真实独占目录");
            }
            Path directory = game.getParent();
            for (String name : List.of(REPORT, FAILURE_REPORT, "stdout.log", "stderr.log")) {
                if (!Files.notExists(directory.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
                    throw failure("WORKSPACE", "gameDirectory", "服务端运行目录已存在日志或结果，拒绝接管");
                }
            }
            Files.createFile(directory.resolve(".runner-claimed"));
            return directory;
        } catch (IOException exception) {
            throw failure("WORKSPACE", "gameDirectory", "无法独占本次服务端运行目录");
        }
    }

    private Map<String, Object> runAttempt(FabricServerInputs inputs, Path launcher, JavaIdentity java, Path directory,
            String invocationId, String targetToken) throws IOException {
        String nonce = UUID.randomUUID().toString();
        Map<String, Object> logs;
        String readyLine;
        int port;
        try (FabricServerCapture capture = new FabricServerCapture(directory, inputs.modId(), nonce, logLimit, lineLimit)) {
            checkCancellation();
            if (java == null || java.feature() != requiredJavaFeature || !matches(JAVA_LABEL, java.vendor())
                    || !matches(JAVA_LABEL, java.runtimeVersion())) {
                throw failure("JAVA", "runtimeJava", "必须显式提供符合要求的运行时 Java 工具链和身份");
            }
            if (launcher == null || !launcher.isAbsolute() || launcher.getFileName() == null
                    || !"java".equals(launcher.getFileName().toString()) || !Files.isRegularFile(launcher)
                    || !Files.isExecutable(launcher)) {
                throw failure("LAUNCH", "runtimeJava", "无法启动显式选择的服务端 Java 启动器");
            }
            try {
                port = FabricServerProcess.choosePort();
            } catch (IOException exception) {
                throw failure("PORT", "startup.port", "无法为本次服务端分配 IPv4 回环端口");
            }
            ProcessBuilder builder = command(inputs, launcher, directory, port, nonce);
            supervise(builder, capture, port);
            logs = capture.report();
            readyLine = capture.readyLine();
        }
        return Map.ofEntries(
                Map.entry("schemaVersion", 1),
                Map.entry("status", "PASSED"),
                Map.entry("invocationId", invocationId),
                Map.entry("targetToken", targetToken),
                Map.entry("startup", Map.of("mainClass", inputs.mainClass(), "address", "127.0.0.1", "port", port, "nogui", true)),
                Map.entry("runtimeJava", java),
                Map.entry("provenance", inputs.provenance()),
                Map.entry("logs", logs),
                Map.entry("signals", Map.of("serverReady", Map.of("stream", "stdout", "line", readyLine), "loopbackConnected", true,
                        "modInitialized", Map.of("stream", "stdout", "modId", inputs.modId(), "nonceMatched", true))),
                Map.entry("stop", Map.of("method", "stdin", "exitCode", 0, "cleanupComplete", true)),
                Map.entry("limits", Map.of("startupMillis", startupTimeout.toMillis(), "stopMillis", stopTimeout.toMillis(),
                        "bytesPerStream", logLimit, "bytesPerLine", lineLimit, "maxHeapMiB", 2048)));
    }

    private static ProcessBuilder command(FabricServerInputs inputs, Path launcher, Path directory, int port, String nonce)
            throws IOException {
        if (!matches(MAIN_CLASS, inputs.mainClass()) || !matches(MOD_ID, inputs.modId()) || inputs.classpath().isEmpty()
                || !inputs.serverJar().isAbsolute() || !inputs.mappings().isAbsolute()
                || inputs.classpath().stream().anyMatch(path -> !path.isAbsolute() || path.toString().contains(":"))) {
            throw failure("INPUT", "startup", "服务端启动入口、模组或运行类路径不符合已验证输入合同");
        }
        Path game = inputs.gameDirectory();
        Path home = Files.createDirectory(directory.resolve("home"));
        Path temporary = Files.createDirectory(directory.resolve("tmp"));
        Path config = directory.resolve("log4j2.xml");
        Files.writeString(config, CONSOLE, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        String properties = "server-ip=127.0.0.1\nserver-port=" + port + "\n"
                + "enable-rcon=false\nenable-query=false\nenable-jmx-monitoring=false\nuse-native-transport=false\n";
        Files.writeString(game.resolve("server.properties"), properties, StandardCharsets.US_ASCII,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        String classpath = String.join(":", inputs.classpath().stream().map(Path::toString).toList());
        List<String> command = new ArrayList<>();
        command.add(launcher.toString());
        command.addAll(List.of("-Xmx2G", "-Dfile.encoding=UTF-8", "-Djava.net.preferIPv4Stack=true", "-Duser.home=" + home,
                "-Djava.io.tmpdir=" + temporary, "-DbundlerRepoDir=" + game, "-Dlog4j.configurationFile=" + config.toUri(),
                "-Dlog4j2.disableJmx=true", "-Dfabric.gameJarPath.server=" + inputs.serverJar(),
                "-Dfabric.mappingPath=" + inputs.mappings(), "-Dfabric.gameMappingNamespace=official",
                "-Dfabric.runtimeMappingNamespace=intermediary", "-Dfabric.defaultModDistributionNamespace=intermediary",
                "-Daicl.fabric.smoke.nonce=" + nonce, "-cp", classpath, inputs.mainClass(), "nogui"));
        ProcessBuilder builder = new ProcessBuilder(command).directory(game.toFile());
        Map<String, String> environment = builder.environment();
        environment.clear();
        environment.put("HOME", home.toString());
        environment.put("TMPDIR", temporary.toString());
        environment.put("LANG", "C.UTF-8");
        return builder;
    }

    private void supervise(ProcessBuilder builder, FabricServerCapture capture, int port) {
        checkCancellation();
        Process process;
        try {
            process = builder.start();
        } catch (IOException exception) {
            throw failure("LAUNCH", "runtimeJava", "无法启动显式选择的服务端 Java 启动器");
        }
        FabricServerProcess server = new FabricServerProcess(process, capture);
        FabricServerException diagnostic = null;
        try {
            server.awaitReady(port, startupTimeout);
            server.stop(stopTimeout);
        } catch (InterruptedException exception) {
            diagnostic = cancelled();
        } catch (IOException exception) {
            diagnostic = Thread.currentThread().isInterrupted() ? cancelled()
                    : failure("OUTPUT_IO", "logs", "无法完整读取本次服务端的输出");
        } catch (FabricServerException exception) {
            diagnostic = exception;
        } finally {
            if (!server.cleanup()) {
                FabricServerException cleanupFailure = failure("CLEANUP", "process", "服务端进程、已观察子进程或输出未在限定时间内完成清理");
                if (diagnostic != null) {
                    cleanupFailure.addSuppressed(diagnostic);
                    if ("AICL-FABRIC-SERVER-CANCELLED".equals(diagnostic.code())) {
                        Thread.currentThread().interrupt();
                    }
                }
                throw cleanupFailure;
            }
        }
        if (diagnostic != null) {
            throw diagnostic;
        }
        checkCancellation();
        server.checkLogErrors();
    }

    private static void checkCancellation() {
        if (Thread.currentThread().isInterrupted()) {
            throw cancelled();
        }
    }

    private static FabricServerException cancelled() {
        return failure("CANCELLED", "process", "服务端运行验证已取消");
    }

    static FabricServerException failure(String kind, String field, String description) {
        return new FabricServerException("AICL-FABRIC-SERVER-" + kind, field, description);
    }

    private static void publishFailure(Path directory, String invocationId, String targetToken, FabricServerException diagnostic) {
        boolean interrupted = Thread.interrupted();
        try {
            publish(directory, FAILURE_REPORT, Map.of("schemaVersion", 1, "status", "FAILED", "invocationId", invocationId,
                    "targetToken", targetToken, "diagnostic", Map.of("code", diagnostic.code(), "field", diagnostic.field(),
                            "description", diagnostic.getMessage())), false);
        } catch (IOException | UnsupportedOperationException exception) {
            diagnostic.addSuppressed(failure("REPORT_IO", "report", "无法保留本次服务端的失败记录"));
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void publish(Path directory, String name, Map<String, Object> report, boolean checkCancellation)
            throws IOException {
        byte[] content = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(report);
        Path temporary = Files.createTempFile(directory, ".server-smoke-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer input = ByteBuffer.wrap(content);
                while (input.hasRemaining()) {
                    channel.write(input);
                }
                channel.force(true);
            }
            if (checkCancellation) {
                checkCancellation();
            }
            // 同目录的 Linux 硬链接原子发布完整文件，存在终点或不支持时不降级覆盖。
            Files.createLink(directory.resolve(name), temporary);
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // 不因独占暂存文件清理失败伪报发布失败，亦不删除已原子发布的结果。
            }
        }
    }

    private static boolean isWorkspaceToken(String value) {
        if (value == null || value.isEmpty() || value.length() > 128 || !PathSyntax.isAsciiAlphanumeric(value.charAt(0))) {
            return false;
        }
        for (int index = 1; index < value.length(); index++) {
            char character = value.charAt(index);
            if (!PathSyntax.isAsciiAlphanumeric(character) && character != '.' && character != '_' && character != '-') {
                return false;
            }
        }
        return true;
    }
    private static boolean matches(Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches();
    }
}
