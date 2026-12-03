package cn.allinmc.loom.engine.internal.fabric.server;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;

/** 单个任务线程以有界轮询交替排空两路管道，避免排空线程被继承管道拖住。 */
final class FabricServerCapture implements AutoCloseable {
    private static final Pattern READY = Pattern.compile(
            "\\[Server thread/INFO]: Done \\(\\d+\\.\\d{3}s\\)! For help, type \"help\"");
    private static final String BIND_FAILURE = "**** FAILED TO BIND TO PORT!";
    private static final int BUCKET_BYTES = 64 * 1024;

    private final byte[] buffer = new byte[8192];
    private final Log stdout;
    private final Log stderr;
    private final String marker;
    private String readyLine;
    private boolean initialized;
    private boolean bindFailed;

    FabricServerCapture(Path directory, String modId, String nonce, int logLimit, int lineLimit) throws IOException {
        marker = "AICL_SERVER_MOD_INITIALIZED:" + modId + ":" + nonce;
        stdout = new Log(directory.resolve("stdout.log"), true, logLimit, lineLimit);
        try {
            stderr = new Log(directory.resolve("stderr.log"), false, logLimit, lineLimit);
        } catch (IOException failure) {
            stdout.close();
            throw failure;
        }
    }

    private void observe(String line, boolean standardOut) {
        if (line.equals("[Server thread/WARN]: " + BIND_FAILURE)
                || line.equals("[Server thread/ERROR]: " + BIND_FAILURE)) {
            bindFailed = true;
        }
        if (!standardOut) {
            return;
        }
        if (readyLine == null && READY.matcher(line).matches()) {
            readyLine = line;
        }
        initialized |= line.equals(marker) || line.equals("[main/INFO]: [STDOUT]: " + marker)
                || line.equals("[Server thread/INFO]: [STDOUT]: " + marker);
    }

    int drain(Process process) throws IOException {
        return stdout.drain(process.getInputStream()) + stderr.drain(process.getErrorStream());
    }

    boolean outputLimited() {
        return stdout.exceeded || stderr.exceeded;
    }

    boolean bindFailed() {
        return bindFailed;
    }

    boolean signalsComplete() {
        return initialized && readyLine != null;
    }

    String readyLine() {
        return readyLine;
    }

    Map<String, Object> report() {
        return Map.of("stdout", stdout.report(), "stderr", stderr.report());
    }

    @Override
    public void close() throws IOException {
        try (stdout; stderr) {
            // 两路日志均需要成功关闭才能发布成功结果。
        }
    }

    private final class Log implements AutoCloseable {
        private final String relativePath;
        private final OutputStream output;
        private final boolean standardOut;
        private final int logLimit;
        private final int lineLimit;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();
        private final MessageDigest digest;
        private int bytes;
        private boolean exceeded;

        private Log(Path path, boolean standardOut, int logLimit, int lineLimit) throws IOException {
            this.standardOut = standardOut;
            this.logLimit = logLimit;
            this.lineLimit = lineLimit;
            this.relativePath = path.getFileName().toString();
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException exception) {
                throw new IllegalStateException("缺少 SHA-256 摘要实现", exception);
            }
            output = new BufferedOutputStream(Files.newOutputStream(path, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE));
        }

        private int drain(InputStream input) throws IOException {
            int total = 0;
            int available;
            while (total < BUCKET_BYTES && (available = input.available()) > 0) {
                int count = input.read(buffer, 0, Math.min(BUCKET_BYTES - total, Math.min(available, buffer.length)));
                if (count <= 0) {
                    break;
                }
                total += count;
                accept(count);
            }
            return total;
        }

        private void accept(int count) throws IOException {
            if (exceeded) {
                return;
            }
            int retained = Math.min(logLimit - bytes, count);
            output.write(buffer, 0, retained);
            digest.update(buffer, 0, retained);
            bytes += retained;
            for (int index = 0; index < retained; index++) {
                if (buffer[index] == '\n') {
                    String value = line.toString(StandardCharsets.UTF_8);
                    observe(value.endsWith("\r") ? value.substring(0, value.length() - 1) : value, standardOut);
                    line.reset();
                } else if (line.size() == lineLimit) {
                    exceeded = true;
                    return;
                } else {
                    line.write(buffer[index]);
                }
            }
            exceeded = count > retained;
        }

        private Map<String, Object> report() {
            return Map.of("path", relativePath, "bytes", bytes, "sha256", HexFormat.of().formatHex(digest.digest()));
        }

        @Override
        public void close() throws IOException {
            output.close();
        }
    }
}
