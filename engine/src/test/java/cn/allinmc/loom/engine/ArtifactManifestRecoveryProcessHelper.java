package cn.allinmc.loom.engine;

import java.io.IOException;
import java.io.OutputStream;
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
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 由测试启动的受控进程，用于验证清单发布竞争和中断残留。 */
final class ArtifactManifestRecoveryProcessHelper {
    private static final String VALID_JAR_BASE64 =
            "UEsDBBQAAAAAAAAAIQCyfwLuGQAAABkAAAAUAAAATUVUQS1JTkYvTUFOSUZFU1QuTUZNYW5pZmVzdC1WZXJzaW9uOiAxLjANCg0KUEsBAhQAFAAAAAAAAAAhALJ/Au4ZAAAAGQAAABQAAAAAAAAAAAAAAIABAAAAAE1FVEEtSU5GL01BTklGRVNULk1GUEsFBgAAAAABAAEAQgAAAEsAAAAAAA==";
    private static final byte[] VALID_JAR = Base64.getDecoder().decode(VALID_JAR_BASE64);
    private static final Duration EVENT_TIMEOUT = Duration.ofSeconds(60);

    private ArtifactManifestRecoveryProcessHelper() {
        // 仅通过 main 提供测试进程入口。
    }

    public static void main(String[] arguments) throws Throwable {
        if (arguments.length != 7) {
            throw new IllegalArgumentException("进程参数数量必须为七个");
        }
        Path storageRoot = Path.of(arguments[0]);
        String invocationId = arguments[1];
        String targetToken = arguments[2];
        Path rendezvous = Path.of(arguments[3]);
        String digest = arguments[4];
        String workerId = arguments[5];
        String action = arguments[6];
        InterruptedPending interrupted = null;
        try {
            Path pending;
            if ("BEFORE_FLUSH".equals(action)) {
                interrupted = openInterruptedPending(storageRoot, invocationId, targetToken, digest);
                pending = interrupted.path();
                Files.writeString(
                        rendezvous.resolve("pending-" + workerId),
                        pending.toString() + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
                Files.writeString(
                        rendezvous.resolve("started-" + workerId),
                        "STARTED\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
                awaitRelease(rendezvous);
                interrupted.output().write(interrupted.bytes());
                interrupted.output().flush();
            } else if ("INTERRUPTED_WRITE".equals(action)) {
                interrupted = openInterruptedPending(storageRoot, invocationId, targetToken, digest);
                pending = interrupted.path();
                Files.writeString(
                        rendezvous.resolve("pending-" + workerId),
                        pending.toString() + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
                Files.writeString(
                        rendezvous.resolve("started-" + workerId),
                        "STARTED\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
                interrupted.output().write(interrupted.bytes(), 0, Math.max(1, interrupted.bytes().length / 2));
                interrupted.output().flush();
            } else {
                pending = switch (action) {
                    case "COMPETE", "VALID_PENDING" -> writeValidPending(storageRoot, invocationId, targetToken, digest);
                    default -> throw new IllegalArgumentException("未知进程动作：" + action);
                };
                Files.writeString(
                        rendezvous.resolve("pending-" + workerId),
                        pending.toString() + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
            }
            Files.writeString(
                    rendezvous.resolve("ready-" + workerId),
                    "READY\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
            awaitRelease(rendezvous);
            if (interrupted != null) {
                interrupted.output().close();
                interrupted = null;
                return;
            }
            Object result = ArtifactManifestPublisher.finalizeManifest(
                    storageRoot,
                    invocationId,
                    targetToken,
                    pending,
                    new ArtifactPublicationRequest.Limits(1_048_576L, 32, 256));
            Files.writeString(
                    rendezvous.resolve("result-" + workerId),
                    String.valueOf(result) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
        } catch (Throwable exception) {
            Files.writeString(
                    rendezvous.resolve("error-" + workerId),
                    exception.getClass().getName() + "|" + String.valueOf(exception.getMessage()) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
            throw exception;
        } finally {
            if (interrupted != null) {
                interrupted.output().close();
            }
        }
    }

    private static Path writeValidPending(Path storageRoot, String invocationId, String targetToken, String digest)
            throws IOException {
        return ArtifactManifestPublisher.writePending(storageRoot, validManifest(invocationId, targetToken, digest));
    }

    private static InterruptedPending openInterruptedPending(
            Path storageRoot, String invocationId, String targetToken, String digest) throws IOException {
        Path directory = storageRoot.resolve("manifests").resolve(invocationId);
        Files.createDirectories(directory);
        Path pending = directory.resolve("." + targetToken + "." + UUID.randomUUID() + ".interrupted-write.json.tmp");
        byte[] bytes = ArtifactManifestCodec.write(validManifest(invocationId, targetToken, digest));
        OutputStream output = Files.newOutputStream(pending, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return new InterruptedPending(pending, output, bytes);
    }

    private static ArtifactInvocationManifest validManifest(String invocationId, String targetToken, String digest) {
        return new ArtifactInvocationManifest(
                1,
                invocationId,
                targetToken,
                ArtifactInvocationManifest.Status.VERIFIED,
                new ArtifactInvocationManifest.Artifact(
                        ArtifactPublicationResult.StorageKind.SHARED,
                        "objects/sha256/" + digest.substring(0, 2) + "/" + digest + ".jar",
                        digest,
                        VALID_JAR.length),
                new ArtifactInvocationManifest.Inputs(null, null, targetToken),
                null);
    }

    private record InterruptedPending(Path path, OutputStream output, byte[] bytes) {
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
                    throw new IOException("等待清单发布放行事件超时");
                }
                WatchKey key = watcher.poll(nanos, TimeUnit.NANOSECONDS);
                if (key == null) {
                    throw new IOException("等待清单发布放行事件超时");
                }
                for (WatchEvent<?> event : key.pollEvents()) {
                    if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                        continue;
                    }
                }
                if (!key.reset()) {
                    throw new IOException("清单发布放行事件监听器失效");
                }
            }
        }
    }
}
