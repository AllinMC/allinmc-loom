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
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/** 由压力测试启动的受控进程，用于验证共享构件和调用清单的并发发布。 */
final class ArtifactManifestStressProcessHelper {
    private static final byte[] VALID_JAR = Base64.getDecoder().decode(
            "UEsDBBQAAAAAAAAAIQCyfwLuGQAAABkAAAAUAAAATUVUQS1JTkYvTUFOSUZFU1QuTUZNYW5pZmVzdC1WZXJzaW9uOiAxLjANCg0KUEsBAhQAFAAAAAAAAAAhALJ/Au4ZAAAAGQAAABQAAAAAAAAAAAAAAIABAAAAAE1FVEEtSU5GL01BTklGRVNULk1GUEsFBgAAAAABAAEAQgAAAEsAAAAAAA==");
    private static final byte[] SECOND_JAR = Base64.getDecoder().decode(
            "UEsDBBQAAAAAAAAAIQB02M64LgAAAC4AAAAUAAAATUVUQS1JTkYvTUFOSUZFU1QuTUZNYW5pZmVzdC1WZXJzaW9uOiAxLjANCkNyZWF0ZWRfQnk6IGZpeHR1cmUNCg0KUEsBAhQAFAAAAAAAAAAhAHTYzrguAAAALgAAABQAAAAAAAAAAAAAAIABAAAAAE1FVEEtSU5GL01BTklGRVNULk1GUEsFBgAAAAABAAEAQgAAAGAAAAAAAA==");
    private static final String VALID_JAR_DIGEST = "893b9d9c907c53e9da0423d955e1a20294a1c4ac1431331836397a7efee45da3";
    private static final String SECOND_JAR_DIGEST = "4920088f41cdc6bf979c816b517fe80a423331ef7b09a3b6193ec94d8e532ef9";
    private static final Duration EVENT_TIMEOUT = Duration.ofSeconds(120);

    private ArtifactManifestStressProcessHelper() {
        // 仅通过 main 提供测试进程入口。
    }

    public static void main(String[] arguments) throws Throwable {
        if (arguments.length != 6) {
            throw new IllegalArgumentException("压力进程参数数量必须为六个");
        }
        Variant variant = Variant.valueOf(arguments[0]);
        Path storageRoot = Path.of(arguments[1]);
        String invocationId = arguments[2];
        String targetToken = arguments[3];
        Path rendezvous = Path.of(arguments[4]);
        String workerId = arguments[5];
        try {
            byte[] bytes = variant.bytes();
            String digest = variant.digest();
            ArtifactPublicationResult result = new ArtifactPublisher().publish(
                    new ArtifactPublicationRequest(
                            storageRoot,
                            invocationId,
                            targetToken,
                            digest,
                            ArtifactPublicationRequest.Mode.SHARED,
                            new ArtifactPublicationRequest.Limits(1_048_576L, 32, 256)),
                    bytes);
            ArtifactInvocationManifest manifest = new ArtifactInvocationManifest(
                    1,
                    invocationId,
                    targetToken,
                    ArtifactInvocationManifest.Status.VERIFIED,
                    new ArtifactInvocationManifest.Artifact(
                            result.storageKind(), result.relativePath(), result.artifactDigest(), result.length()),
                    new ArtifactInvocationManifest.Inputs(null, null, targetToken),
                    null);
            Path pending = ArtifactManifestPublisher.writePending(storageRoot, manifest);
            Files.writeString(
                    rendezvous.resolve("pending-" + workerId),
                    pending.toString() + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
            Files.writeString(
                    rendezvous.resolve("ready-" + workerId),
                    variant.name() + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
            awaitRelease(rendezvous);
            Object status = ArtifactManifestPublisher.finalizeManifest(
                    storageRoot,
                    invocationId,
                    targetToken,
                    pending,
                    new ArtifactPublicationRequest.Limits(1_048_576L, 32, 256));
            Files.writeString(
                    rendezvous.resolve("result-" + workerId),
                    String.valueOf(status) + "|" + variant.name() + "|" + digest + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
        } catch (Throwable exception) {
            try {
                Files.writeString(
                        rendezvous.resolve("error-" + workerId),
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
                    throw new IOException("等待压力测试放行事件超时");
                }
                WatchKey key = watcher.poll(nanos, TimeUnit.NANOSECONDS);
                if (key == null) {
                    throw new IOException("等待压力测试放行事件超时");
                }
                for (WatchEvent<?> event : key.pollEvents()) {
                    if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                        continue;
                    }
                }
                if (!key.reset()) {
                    throw new IOException("压力测试放行事件监听器失效");
                }
            }
        }
    }

    private enum Variant {
        FIRST(VALID_JAR, VALID_JAR_DIGEST),
        SECOND(SECOND_JAR, SECOND_JAR_DIGEST);

        private final byte[] bytes;
        private final String digest;

        Variant(byte[] bytes, String digest) {
            this.bytes = bytes;
            this.digest = digest;
        }

        private byte[] bytes() {
            return bytes;
        }

        private String digest() {
            return digest;
        }
    }
}
