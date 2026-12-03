package cn.allinmc.loom.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

/** 由测试启动的受控进程，用于验证暂存验证后的跨 JVM 内容竞争。 */
final class ArtifactPublisherProcessHelper {
    private static final String VALID_JAR_BASE64 =
            "UEsDBBQAAAAAAAAAIQCyfwLuGQAAABkAAAAUAAAATUVUQS1JTkYvTUFOSUZFU1QuTUZNYW5pZmVzdC1WZXJzaW9uOiAxLjANCg0KUEsBAhQAFAAAAAAAAAAhALJ/Au4ZAAAAGQAAABQAAAAAAAAAAAAAAIABAAAAAE1FVEEtSU5GL01BTklGRVNULk1GUEsFBgAAAAABAAEAQgAAAEsAAAAAAA==";
    private static final byte[] VALID_JAR = Base64.getDecoder().decode(VALID_JAR_BASE64);
    private static final String VALID_JAR_DIGEST = "893b9d9c907c53e9da0423d955e1a20294a1c4ac1431331836397a7efee45da3";
    private static final String OWNER_MARKER_NAME = "owner.marker";
    private static final String OWNER_MARKER_PREFIX = "allinmc-loom-artifact-v1\n";
    private static final long MAX_BYTES = 1_048_576L;
    private static final int MAX_ENTRIES = 32;
    private static final int MAX_ENTRY_NAME_LENGTH = 256;
    private static final Duration EVENT_TIMEOUT = Duration.ofSeconds(60);

    private ArtifactPublisherProcessHelper() {
        // 仅通过 main 提供测试进程入口。
    }

    public static void main(String[] arguments) throws Throwable {
        if (arguments.length != 6) {
            throw new IllegalArgumentException("进程参数数量必须为六个");
        }
        Path storageRoot = Path.of(arguments[0]);
        String invocationId = arguments[1];
        String targetToken = arguments[2];
        Path rendezvous = Path.of(arguments[3]);
        ArtifactPublicationRequest.Mode mode = ArtifactPublicationRequest.Mode.valueOf(arguments[4]);
        String expectedDigest = arguments[5];
        try {
            Path staged = createValidatedStaging(storageRoot, invocationId, targetToken, rendezvous);
            awaitRelease(rendezvous);
            ArtifactPublicationRequest request = new ArtifactPublicationRequest(
                    storageRoot,
                    invocationId,
                    targetToken,
                    expectedDigest,
                    mode,
                    new ArtifactPublicationRequest.Limits(MAX_BYTES, MAX_ENTRIES, MAX_ENTRY_NAME_LENGTH));
            ArtifactPublicationResult result = new ArtifactPublisher().publish(request, staged);
            Path resultFile = rendezvous.resolve("result-" + invocationId);
            String value = result.storageKind().name()
                    + "|"
                    + result.relativePath()
                    + "|"
                    + result.length()
                    + "|"
                    + result.artifactDigest();
            Files.writeString(resultFile, value + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (Throwable exception) {
            Path errorFile = rendezvous.resolve("error-" + invocationId);
            try {
                Files.writeString(
                        errorFile,
                        exception.getClass().getName() + "|" + String.valueOf(exception.getMessage()) + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
            } catch (IOException ignored) {
                // 进程失败时尽力保留错误标记，不覆盖原始异常。
            }
            throw exception;
        }
    }

    private static Path createValidatedStaging(Path storageRoot, String invocationId, String targetToken, Path rendezvous)
            throws IOException {
        Path invocation = storageRoot.resolve("invocations").resolve(invocationId);
        Files.createDirectories(invocation);
        Files.writeString(
                invocation.resolve(OWNER_MARKER_NAME),
                OWNER_MARKER_PREFIX + invocationId + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
        Path work = invocation.resolve("targets").resolve(targetToken).resolve("work");
        Files.createDirectories(work);
        Path staged = work.resolve(invocationId + ".jar");
        Files.write(staged, VALID_JAR, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        validateStaging(staged);
        Files.writeString(
                rendezvous.resolve("validated-" + invocationId),
                VALID_JAR_DIGEST + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
        return staged;
    }

    private static void validateStaging(Path staged) throws IOException {
        if (!Files.isRegularFile(staged, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("暂存路径必须是普通文件");
        }
        byte[] bytes = Files.readAllBytes(staged);
        if (bytes.length != VALID_JAR.length || !VALID_JAR_DIGEST.equals(independentSha256(bytes))) {
            throw new IOException("暂存摘要与固定金样不一致");
        }
        try (ZipFile zip = new ZipFile(staged.toFile())) {
            if (zip.size() == 0 || zip.getEntry("META-INF/MANIFEST.MF") == null) {
                throw new IOException("暂存 JAR 必须包含可读 manifest");
            }
        }
    }

    private static void awaitRelease(Path rendezvous) throws IOException, InterruptedException {
        Path release = rendezvous.resolve("release");
        try (WatchService watcher = FileSystems.getDefault().newWatchService()) {
            rendezvous.register(watcher, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
            if (Files.exists(release, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            long deadline = System.nanoTime() + EVENT_TIMEOUT.toNanos();
            while (!Files.exists(release, LinkOption.NOFOLLOW_LINKS)) {
                long nanos = deadline - System.nanoTime();
                if (nanos <= 0) {
                    throw new IOException("等待发布放行事件超时");
                }
                WatchKey key = watcher.poll(nanos, TimeUnit.NANOSECONDS);
                if (key == null) {
                    throw new IOException("等待发布放行事件超时");
                }
                for (WatchEvent<?> event : key.pollEvents()) {
                    if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                        continue;
                    }
                }
                if (!key.reset()) {
                    throw new IOException("发布放行事件监听器失效");
                }
            }
        }
    }

    private static String independentSha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行时必须提供 SHA-256", exception);
        }
    }
}
