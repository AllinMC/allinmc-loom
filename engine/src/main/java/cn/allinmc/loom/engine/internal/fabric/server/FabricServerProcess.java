package cn.allinmc.loom.engine.internal.fabric.server;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** 监督当前服务端进程，并确认回环端口确实属于该进程。 */
final class FabricServerProcess {
    private static final int POLL_MILLIS = 10;
    private static final int CONNECT_MILLIS = 100;
    private static final long GRACE_NANOS = Duration.ofMillis(250).toNanos();
    private static final long CLEANUP_NANOS = Duration.ofSeconds(3).toNanos();
    private static final byte[] STOP = "stop\n".getBytes(StandardCharsets.US_ASCII);
    private static final Path PROC = Path.of("/proc");

    private final Process process;
    private final ProcessHandle root;
    private final FabricServerCapture capture;
    private final Set<ProcessHandle> descendants = new LinkedHashSet<>();

    FabricServerProcess(Process process, FabricServerCapture capture) {
        this.process = process;
        this.root = process.toHandle();
        this.capture = capture;
    }

    static int choosePort() throws IOException {
        try (ServerSocket temporary = new ServerSocket()) {
            temporary.bind(new InetSocketAddress(loopback(), 0));
            return temporary.getLocalPort();
        }
    }

    void awaitReady(int port, Duration timeout) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        long retryAt = System.nanoTime();
        while (true) {
            int read = tick();
            if (!process.isAlive()) {
                drainRemaining();
                throw FabricServerRun.failure("EARLY_EXIT", "process", "服务端未完成就绪、探针和受控停机即退出");
            }
            long now = System.nanoTime();
            if (now - deadline >= 0) {
                throw FabricServerRun.failure("START_TIMEOUT", "startup",
                        "服务端未在启动时限内同时通过就绪日志、模组探针和本次进程的回环连接");
            }
            if (capture.signalsComplete() && now - retryAt >= 0) {
                if (connectOwnListener(port)) {
                    return;
                }
                retryAt = System.nanoTime() + Duration.ofMillis(100).toNanos();
            }
            pauseWhenIdle(read);
        }
    }

    void stop(Duration timeout) throws IOException, InterruptedException {
        tick();
        if (!process.isAlive()) {
            drainRemaining();
            throw FabricServerRun.failure("EARLY_EXIT", "process", "服务端在接收受控停机命令前已退出");
        }
        try {
            process.getOutputStream().write(STOP);
            process.getOutputStream().flush();
        } catch (IOException exception) {
            throw FabricServerRun.failure("STOP_IO", "shutdown", "无法向本次服务端的标准输入发送停机命令");
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            int read = tick();
            if (!process.isAlive()) {
                drainRemaining();
                if (process.exitValue() != 0) {
                    throw FabricServerRun.failure("EXIT_NONZERO", "shutdown", "服务端收到停机命令后以非零状态退出");
                }
                if (!descendants.isEmpty()) {
                    throw FabricServerRun.failure("DESCENDANTS", "shutdown", "服务端退出后仍有本次运行的存活子进程");
                }
                return;
            }
            if (System.nanoTime() - deadline >= 0) {
                throw FabricServerRun.failure("STOP_TIMEOUT", "shutdown", "服务端未在正常停机时限内退出");
            }
            pauseWhenIdle(read);
        }
    }

    private int tick() throws IOException, InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        observeDescendants();
        int read = capture.drain(process);
        checkLogErrors();
        return read;
    }

    private void drainRemaining() throws IOException, InterruptedException {
        while (tick() != 0) {
            // 进程退出后只读取已经留在管道的内容。
        }
    }

    void checkLogErrors() {
        if (capture.outputLimited()) {
            throw FabricServerRun.failure("OUTPUT_LIMIT", "logs", "服务端输出超出总字节数或单行限制");
        }
        if (capture.bindFailed()) {
            throw FabricServerRun.failure("PORT", "startup.port", "服务端未能绑定本次分配的 IPv4 回环端口");
        }
    }

    private void observeDescendants() {
        root.descendants().forEach(descendants::add);
        descendants.removeIf(handle -> !live(handle));
    }

    private static boolean live(ProcessHandle handle) {
        if (!handle.isAlive()) {
            return false;
        }
        try {
            String stat = Files.readString(PROC.resolve(Long.toString(handle.pid())).resolve("stat"));
            int state = stat.lastIndexOf(')') + 2;
            return state >= stat.length() || (stat.charAt(state) != 'Z' && stat.charAt(state) != 'X');
        } catch (IOException exception) {
            return handle.isAlive();
        }
    }

    boolean cleanup() {
        boolean interrupted = Thread.interrupted();
        boolean converged = false;
        long start = System.nanoTime();
        try {
            observeDescendants();
            while (process.isAlive() || !descendants.isEmpty()) {
                long elapsed = System.nanoTime() - start;
                if (elapsed >= CLEANUP_NANOS) {
                    break;
                }
                for (ProcessHandle child : descendants) {
                    if (elapsed >= GRACE_NANOS) {
                        child.destroyForcibly();
                    } else {
                        child.destroy();
                    }
                }
                if (process.isAlive()) {
                    // 直接向进程句柄发信号，保留 Process 的输出管道供最后一次排空。
                    if (elapsed >= GRACE_NANOS) {
                        root.destroyForcibly();
                    } else {
                        root.destroy();
                    }
                }
                try {
                    capture.drain(process);
                } catch (IOException ignored) {
                    // 管道关闭和日志写入失败不能中止进程清理。
                }
                try {
                    Thread.sleep(POLL_MILLIS);
                } catch (InterruptedException exception) {
                    interrupted = true;
                }
                observeDescendants();
            }
            if (!process.isAlive() && descendants.isEmpty()) {
                while (System.nanoTime() - start < CLEANUP_NANOS) {
                    if (capture.drain(process) == 0) {
                        converged = true;
                        break;
                    }
                }
            }
        } catch (IOException | SecurityException exception) {
            converged = false;
        } finally {
            converged &= closePipes();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return converged;
    }

    private boolean closePipes() {
        try (var stdin = process.getOutputStream(); var stdout = process.getInputStream();
                var stderr = process.getErrorStream()) {
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private boolean connectOwnListener(int port) {
        try {
            String listener = listenerInode(port);
            if (listener == null) {
                return false;
            }
            if (!ownsListener(listener)) {
                if (process.isAlive()) {
                    throw FabricServerRun.failure("PORT", "startup.port", "本次分配的回环端口已由其他进程监听");
                }
                return false;
            }
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(loopback(), port), CONNECT_MILLIS);
                return ownsListener(listener) && process.isAlive();
            }
        } catch (IOException exception) {
            return false;
        }
    }

    private String listenerInode(int port) throws IOException {
        String address = String.format(Locale.ROOT, "0100007F:%04X", port);
        Path table = PROC.resolve(Long.toString(root.pid())).resolve("net/tcp");
        try (var lines = Files.newBufferedReader(table, StandardCharsets.US_ASCII)) {
            for (String line; (line = lines.readLine()) != null;) {
                String[] parts = line.trim().split("\\s+", 11);
                if (parts.length >= 10 && address.equals(parts[1]) && "0A".equals(parts[3])) {
                    return parts[9];
                }
            }
        }
        return null;
    }

    private boolean ownsListener(String inode) throws IOException {
        Path socket = Path.of("socket:[" + inode + "]");
        try (DirectoryStream<Path> files = Files.newDirectoryStream(PROC.resolve(Long.toString(root.pid())).resolve("fd"))) {
            for (Path file : files) {
                try {
                    if (Files.readSymbolicLink(file).equals(socket)) {
                        return true;
                    }
                } catch (java.nio.file.NoSuchFileException ignored) {
                    // 服务端可以同时关闭其他文件描述符。
                }
            }
        }
        return false;
    }

    private static InetAddress loopback() throws IOException {
        return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
    }

    private static void pauseWhenIdle(int read) throws InterruptedException {
        if (read == 0) {
            Thread.sleep(POLL_MILLIS);
        }
    }
}
