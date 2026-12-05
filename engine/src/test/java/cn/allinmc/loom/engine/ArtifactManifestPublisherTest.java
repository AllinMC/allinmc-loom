package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("构件调用清单发布与恢复协议")
class ArtifactManifestPublisherTest {
    private static final String VALID_JAR_BASE64 =
            "UEsDBBQAAAAAAAAAIQCyfwLuGQAAABkAAAAUAAAATUVUQS1JTkYvTUFOSUZFU1QuTUZNYW5pZmVzdC1WZXJzaW9uOiAxLjANCg0KUEsBAhQAFAAAAAAAAAAhALJ/Au4ZAAAAGQAAABQAAAAAAAAAAAAAAIABAAAAAE1FVEEtSU5GL01BTklGRVNULk1GUEsFBgAAAAABAAEAQgAAAEsAAAAAAA==";
    private static final String SECOND_JAR_BASE64 =
            "UEsDBBQAAAAAAAAAIQB02M64LgAAAC4AAAAUAAAATUVUQS1JTkYvTUFOSUZFU1QuTUZNYW5pZmVzdC1WZXJzaW9uOiAxLjANCkNyZWF0ZWRfQnk6IGZpeHR1cmUNCg0KUEsBAhQAFAAAAAAAAAAhAHTYzrguAAAALgAAABQAAAAAAAAAAAAAAIABAAAAAE1FVEEtSU5GL01BTklGRVNULk1GUEsFBgAAAAABAAEAQgAAAGAAAAAAAA==";
    private static final byte[] VALID_JAR = Base64.getDecoder().decode(VALID_JAR_BASE64);
    private static final byte[] SECOND_JAR = Base64.getDecoder().decode(SECOND_JAR_BASE64);
    private static final String VALID_JAR_DIGEST = "893b9d9c907c53e9da0423d955e1a20294a1c4ac1431331836397a7efee45da3";
    private static final String SECOND_JAR_DIGEST = "4920088f41cdc6bf979c816b517fe80a423331ef7b09a3b6193ec94d8e532ef9";
    private static final String OWNER_MARKER_NAME = "owner.marker";
    private static final String OWNER_MARKER_PREFIX = "allinmc-loom-artifact-v1\n";
    private static final long MAX_BYTES = 1_048_576L;
    private static final int MAX_ENTRIES = 32;
    private static final int MAX_ENTRY_NAME_LENGTH = 256;
    private static final Duration EVENT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration STRESS_EVENT_TIMEOUT = Duration.ofSeconds(120);
    private static final int STRESS_WORKERS = 32;

    @TempDir
    Path storageRoot;

    @Test
    @DisplayName("写入待发布清单应使用同目录唯一临时文件，完成后发布提交清单并删除当前临时文件")
    void pendingUsesUniqueSiblingAndFinalizePublishesCommittedManifest() throws Exception {
        ArtifactPublicationResult result = publish("pending-basic", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        ArtifactInvocationManifest manifest = verifiedManifest("pending-basic", "target", result);

        Path firstPending = ArtifactManifestPublisher.writePending(storageRoot, manifest);
        Path secondPending = ArtifactManifestPublisher.writePending(storageRoot, manifest);

        assertNotEquals(firstPending, secondPending, "同一调用的临时清单路径必须唯一");
        assertEquals(firstPending.getParent(), secondPending.getParent(), "临时清单必须与最终清单同目录");
        assertTrue(firstPending.getFileName().toString().startsWith(".target."), "临时清单必须绑定目标 token");
        assertTrue(firstPending.getFileName().toString().endsWith(".json.tmp"), "临时清单必须使用协议后缀");

        assertStatus(
                ArtifactManifestPublisher.finalizeManifest(storageRoot, "pending-basic", "target", firstPending, limits()),
                "COMMITTED");
        assertTrue(Files.isRegularFile(finalManifest("pending-basic", "target"), LinkOption.NOFOLLOW_LINKS), "最终清单必须是普通文件");
        assertFalse(Files.exists(firstPending, LinkOption.NOFOLLOW_LINKS), "当前尝试完成后必须删除其临时清单");
        assertTrue(Files.exists(secondPending, LinkOption.NOFOLLOW_LINKS), "其他尝试的临时清单不得被误删");
    }

    @Test
    @DisplayName("穿过系统符号链接祖先的存储根应正常写入待发布清单并提交")
    void writePendingAndFinalizeThroughSystemSymlinkedStorageRoot() throws Exception {
        assumeTrue(supportsSymlinks(), "当前文件系统不支持符号链接时跳过本例");
        Path realBase = Files.createTempDirectory("allinmc-manifest-realbase-");
        try {
            Path link = realBase.getParent().resolve("link-" + realBase.getFileName());
            Files.createSymbolicLink(link, realBase);
            try {
                Path symlinkedRoot = link.resolve("storage");
                ArtifactPublicationResult result = new ArtifactPublisher().publish(
                        new ArtifactPublicationRequest(
                                symlinkedRoot, "symlinked-invocation", "target", independentSha256(VALID_JAR),
                                ArtifactPublicationRequest.Mode.SHARED, limits()),
                        VALID_JAR);
                ArtifactInvocationManifest manifest = verifiedManifest("symlinked-invocation", "target", result);

                Path pending = ArtifactManifestPublisher.writePending(symlinkedRoot, manifest);
                assertTrue(Files.isRegularFile(pending, LinkOption.NOFOLLOW_LINKS), "穿符号链接的存储根必须能写入待发布清单");

                assertStatus(
                        ArtifactManifestPublisher.finalizeManifest(symlinkedRoot, "symlinked-invocation", "target", pending, limits()),
                        "COMMITTED");
                Path committed = realBase.resolve("storage/manifests/symlinked-invocation/target.json");
                assertTrue(Files.isRegularFile(committed, LinkOption.NOFOLLOW_LINKS), "最终清单必须落在符号链接指向的真实位置");
                assertFalse(Files.exists(pending, LinkOption.NOFOLLOW_LINKS), "提交后必须删除当前待发布清单");
            } finally {
                Files.deleteIfExists(link);
            }
        } finally {
            deleteRecursively(realBase);
        }
    }

    @Test
    @DisplayName("finalize 不得为缺失调用或目标目录自动创建恢复现场")
    void finalizeDoesNotCreateMissingContext() {
        Path pending = storageRoot.resolve("manifests/missing-invocation/.target.pending.json.tmp");

        assertThrows(
                ArtifactManifestException.class,
                () -> ArtifactManifestPublisher.finalizeManifest(
                        storageRoot, "missing-invocation", "target", pending, limits()),
                "缺失恢复现场必须失败");
        assertFalse(Files.exists(storageRoot.resolve("invocations"), LinkOption.NOFOLLOW_LINKS),
                "finalize 不得自动创建 invocations 目录");
        assertFalse(Files.exists(storageRoot.resolve("manifests"), LinkOption.NOFOLLOW_LINKS),
                "finalize 不得自动创建 manifests 目录");
    }

    @Test
    @DisplayName("已有一致最终清单应幂等复用且保持字节和修改时间")
    void matchingFinalManifestIsIdempotentWithoutReplacement() throws Exception {
        ArtifactPublicationResult result = publish("manifest-idempotent", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path firstPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("manifest-idempotent", "target", result));
        ArtifactManifestPublisher.finalizeManifest(storageRoot, "manifest-idempotent", "target", firstPending, limits());
        Path finalPath = finalManifest("manifest-idempotent", "target");
        byte[] original = Files.readAllBytes(finalPath);
        FileTime originalTime = Files.getLastModifiedTime(finalPath, LinkOption.NOFOLLOW_LINKS);

        Path secondPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("manifest-idempotent", "target", result));
        assertStatus(
                ArtifactManifestPublisher.finalizeManifest(storageRoot, "manifest-idempotent", "target", secondPending, limits()),
                "COMMITTED");

        assertArrayEquals(original, Files.readAllBytes(finalPath), "幂等发布不得覆盖最终清单字节");
        assertEquals(originalTime, Files.getLastModifiedTime(finalPath, LinkOption.NOFOLLOW_LINKS), "幂等发布不得改变最终清单修改时间");
    }

    @Test
    @DisplayName("冲突、目录、符号链接和损坏最终清单均不得覆盖既有现场")
    void finalManifestConflictsAndWrongTypesFailClosed() throws Exception {
        ArtifactPublicationResult first = publish("manifest-conflict", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path firstPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("manifest-conflict", "target", first));
        ArtifactManifestPublisher.finalizeManifest(storageRoot, "manifest-conflict", "target", firstPending, limits());
        Path finalPath = finalManifest("manifest-conflict", "target");
        byte[] committedBytes = Files.readAllBytes(finalPath);
        FileTime committedTime = Files.getLastModifiedTime(finalPath, LinkOption.NOFOLLOW_LINKS);

        ArtifactPublicationResult second = publish("manifest-conflict", "other-target", SECOND_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path conflictPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("manifest-conflict", "target", second));
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-conflict", "target", conflictPending, limits()), "不同清单不得覆盖已提交清单");
        assertArrayEquals(committedBytes, Files.readAllBytes(finalPath), "冲突发布不得覆盖最终字节");
        assertEquals(committedTime, Files.getLastModifiedTime(finalPath, LinkOption.NOFOLLOW_LINKS), "冲突发布不得改变最终修改时间");

        Files.delete(finalPath);
        Files.createDirectory(finalPath);
        Path directoryPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("manifest-conflict", "target", first));
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-conflict", "target", directoryPending, limits()), "最终清单目录不得被替换");
        assertTrue(Files.isDirectory(finalPath, LinkOption.NOFOLLOW_LINKS), "最终清单目录现场必须保留");
        Files.delete(finalPath);

        assumeTrue(supportsSymlinks(), "当前文件系统不支持符号链接时跳过符号链接分支");
        Path outside = Files.createTempFile("allinmc-manifest-final-outside-", ".json");
        try {
            Files.writeString(outside, "外部现场", StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
            Files.createSymbolicLink(finalPath, outside);
            Path symlinkPending = ArtifactManifestPublisher.writePending(
                    storageRoot, verifiedManifest("manifest-conflict", "target", first));
            assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                    storageRoot, "manifest-conflict", "target", symlinkPending, limits()), "符号链接最终清单不得被跟随");
            assertArrayEquals("外部现场".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(outside), "符号链接拒绝不得修改外部文件");
        } finally {
            Files.deleteIfExists(finalPath);
            Files.deleteIfExists(outside);
        }

        Path corruptedPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("manifest-conflict", "target", first));
        Files.writeString(finalPath, "截断清单", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        FileTime corruptTime = Files.getLastModifiedTime(finalPath, LinkOption.NOFOLLOW_LINKS);
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-conflict", "target", corruptedPending, limits()), "损坏最终清单不得被覆盖");
        assertEquals("截断清单", Files.readString(finalPath, StandardCharsets.UTF_8), "损坏最终清单现场必须保留");
        assertEquals(corruptTime, Files.getLastModifiedTime(finalPath, LinkOption.NOFOLLOW_LINKS), "损坏最终清单修改时间必须保留");
    }

    @Test
    @DisplayName("截断、未知字段、owner 不匹配和调用目标不匹配的待发布清单均应闭锁")
    void malformedPendingOwnerAndIdentityMismatchFailClosed() throws Exception {
        ArtifactPublicationResult result = publish("manifest-malformed", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        ArtifactInvocationManifest manifest = verifiedManifest("manifest-malformed", "target", result);

        Path truncated = ArtifactManifestPublisher.writePending(storageRoot, manifest);
        Files.writeString(truncated, "{\"schema\":1", StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-malformed", "target", truncated, limits()), "截断清单不得成为最终清单");
        assertFalse(Files.exists(finalManifest("manifest-malformed", "target"), LinkOption.NOFOLLOW_LINKS), "截断清单不得生成最终文件");

        Path unknown = ArtifactManifestPublisher.writePending(storageRoot, manifest);
        String unknownJson = ArtifactManifestCodec.canonicalJson(manifest).replaceFirst("}$", ",\"unknown\":true}");
        Files.writeString(unknown, unknownJson, StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-malformed", "target", unknown, limits()), "未知字段不得被静默接受");

        Path ownerMismatch = ArtifactManifestPublisher.writePending(storageRoot, manifest);
        Files.writeString(
                invocationRoot("manifest-malformed").resolve(OWNER_MARKER_NAME),
                OWNER_MARKER_PREFIX + "other-invocation\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING);
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-malformed", "target", ownerMismatch, limits()), "owner marker 不匹配不得接管调用");
        Files.writeString(
                invocationRoot("manifest-malformed").resolve(OWNER_MARKER_NAME),
                OWNER_MARKER_PREFIX + "manifest-malformed\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING);

        Path identityMismatch = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("manifest-malformed", "other-target", result));
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-malformed", "target", identityMismatch, limits()), "调用或目标不匹配不得发布");
    }

    @Test
    @DisplayName("构件路径、摘要、长度和 JAR 内容损坏时 finalize 必须失败闭锁")
    void invalidArtifactFactsFailClosedDuringFinalize() throws Exception {
        ArtifactPublicationResult result = publish("manifest-artifact", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        ArtifactInvocationManifest manifest = verifiedManifest("manifest-artifact", "target", result);

        Path wrongPath = ArtifactManifestPublisher.writePending(storageRoot, manifest);
        Files.writeString(
                wrongPath,
                ArtifactManifestCodec.canonicalJson(manifest).replace(
                        result.relativePath(), "objects/sha256/ff/" + result.artifactDigest() + ".jar"),
                StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING);
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-artifact", "target", wrongPath, limits()), "构件路径不匹配不得发布");

        Path wrongDigest = ArtifactManifestPublisher.writePending(storageRoot, manifest);
        Files.writeString(
                wrongDigest,
                ArtifactManifestCodec.canonicalJson(manifest).replace(result.artifactDigest(), "0".repeat(64)),
                StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING);
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-artifact", "target", wrongDigest, limits()), "构件摘要不匹配不得发布");

        Path wrongLength = ArtifactManifestPublisher.writePending(storageRoot, manifest);
        Files.writeString(
                wrongLength,
                ArtifactManifestCodec.canonicalJson(manifest).replace("\"size\":" + VALID_JAR.length, "\"size\":1"),
                StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING);
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-artifact", "target", wrongLength, limits()), "构件长度不匹配不得发布");

        Path damagedObject = storageRoot.resolve(result.relativePath());
        Files.write(damagedObject, Arrays.copyOf(VALID_JAR, VALID_JAR.length - 1), StandardOpenOption.TRUNCATE_EXISTING);
        Path damagedJar = ArtifactManifestPublisher.writePending(storageRoot, manifest);
        assertThrows(RuntimeException.class, () -> ArtifactManifestPublisher.finalizeManifest(
                storageRoot, "manifest-artifact", "target", damagedJar, limits()), "损坏 JAR 不得发布");
        assertFalse(Files.exists(finalManifest("manifest-artifact", "target"), LinkOption.NOFOLLOW_LINKS), "构件复验失败不得生成最终清单");
    }

    @Test
    @DisplayName("classify 应只读返回 COMMITTED、INCOMPLETE 和 CORRUPT")
    void classifyReturnsFourRecoveryStatusesWithoutSideEffects() throws Exception {
        ArtifactPublicationResult committed = publish("classify-committed", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path committedPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("classify-committed", "target", committed));
        ArtifactManifestPublisher.finalizeManifest(storageRoot, "classify-committed", "target", committedPending, limits());
        assertStatus(
                ArtifactManifestPublisher.classify(
                        storageRoot, "classify-committed", "target", committedPending, limits()),
                "COMMITTED");

        ArtifactPublicationResult incomplete = publish("classify-incomplete", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path incompletePending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("classify-incomplete", "target", incomplete));
        byte[] before = Files.readAllBytes(incompletePending);
        FileTime beforeTime = Files.getLastModifiedTime(incompletePending, LinkOption.NOFOLLOW_LINKS);
        assertStatus(
                ArtifactManifestPublisher.classify(
                        storageRoot, "classify-incomplete", "target", incompletePending, limits()),
                "INCOMPLETE");
        assertArrayEquals(before, Files.readAllBytes(incompletePending), "classify 不得修改待发布清单字节");
        assertEquals(beforeTime, Files.getLastModifiedTime(incompletePending, LinkOption.NOFOLLOW_LINKS), "classify 不得修改待发布清单时间");

        ArtifactPublicationResult corrupt = publish("classify-corrupt", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path corruptPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("classify-corrupt", "target", corrupt));
        Files.writeString(corruptPending, "{\"schema\":1", StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
        assertStatus(
                ArtifactManifestPublisher.classify(
                        storageRoot, "classify-corrupt", "target", corruptPending, limits()),
                "CORRUPT");
    }

    @Test
    @DisplayName("classify 应在目录权限不可读时返回 UNKNOWN")
    void classifyReturnsUnknownWhenDirectoryNotReadable() throws Exception {
        ArtifactPublicationResult unknown = publish("classify-unknown", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path unknownPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("classify-unknown", "target", unknown));
        Path unknownRoot = unknownPending.getParent();
        assumeTrue(
                Files.getFileStore(unknownRoot).supportsFileAttributeView(PosixFileAttributeView.class),
                "当前文件系统不支持 POSIX 权限，跳过 UNKNOWN 权限证据");
        Set<PosixFilePermission> originalPermissions = Files.getPosixFilePermissions(unknownRoot);
        try {
            Files.setPosixFilePermissions(unknownRoot, EnumSet.of(PosixFilePermission.OWNER_WRITE));
            assumeTrue(!Files.isReadable(unknownRoot), "当前运行用户可绕过目录权限时跳过 UNKNOWN 证据");
            assertStatus(
                    ArtifactManifestPublisher.classify(
                            storageRoot, "classify-unknown", "target", unknownPending, limits()),
                    "UNKNOWN");
        } finally {
            Files.setPosixFilePermissions(unknownRoot, originalPermissions);
        }
    }

    @Test
    @DisplayName("abandon 只清理当前调用绑定路径并保留共享对象、其他调用和最终清单")
    void abandonCleansOnlyExplicitCurrentInvocationPaths() throws Exception {
        ArtifactPublicationResult current = publish("abandon-current", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        ArtifactPublicationResult other = publish("abandon-other", "target", SECOND_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path otherPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("abandon-other", "target", other));
        ArtifactManifestPublisher.finalizeManifest(storageRoot, "abandon-other", "target", otherPending, limits());

        Path currentPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("abandon-current", "target", current));
        Path currentTemp = targetRoot("abandon-current", "target").resolve("work/current.tmp");
        Files.writeString(currentTemp, "当前调用暂存", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        Path unrelated = targetRoot("abandon-other", "target").resolve("work/unrelated.tmp");
        Files.writeString(unrelated, "其他调用暂存", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);

        ArtifactManifestPublisher.abandon(
                storageRoot, "abandon-current", "target", List.of(currentPending, currentTemp));

        assertFalse(Files.exists(currentPending, LinkOption.NOFOLLOW_LINKS), "abandon 必须删除当前临时清单");
        assertFalse(Files.exists(currentTemp, LinkOption.NOFOLLOW_LINKS), "abandon 必须删除当前调用显式暂存路径");
        assertTrue(Files.isRegularFile(storageRoot.resolve(current.relativePath()), LinkOption.NOFOLLOW_LINKS), "abandon 不得删除共享对象");
        assertTrue(Files.isRegularFile(finalManifest("abandon-other", "target"), LinkOption.NOFOLLOW_LINKS), "abandon 不得删除其他调用最终清单");
        assertFalse(Files.exists(otherPending, LinkOption.NOFOLLOW_LINKS), "其他调用已完成的临时清单应由其 finalize 清理");
        assertTrue(Files.exists(unrelated, LinkOption.NOFOLLOW_LINKS), "abandon 不得按目录遍历删除其他调用路径");
    }

    @Test
    @DisplayName("abandon 的 outputs 绑定仅允许当前调用的私有临时副本")
    void abandonRejectsArbitraryOutputsFiles() throws Exception {
        ArtifactPublicationResult current = publish("abandon-output-boundary", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path pending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("abandon-output-boundary", "target", current));
        Path outputs = targetRoot("abandon-output-boundary", "target").resolve("outputs");
        Path privateTemporary = outputs.resolve(".artifact-current.tmp");
        Path arbitrary = outputs.resolve("arbitrary.tmp");
        Files.writeString(privateTemporary, "私有临时副本", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        Files.writeString(arbitrary, "任意输出文件", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);

        ArtifactManifestException error = assertThrows(
                ArtifactManifestException.class,
                () -> ArtifactManifestPublisher.abandon(
                        storageRoot, "abandon-output-boundary", "target", List.of(arbitrary)),
                "abandon 不得删除 outputs 下任意文件");
        assertEquals(ArtifactManifestException.PATH_CODE, error.code(), "越界 outputs 路径必须报告路径错误");
        assertTrue(Files.exists(arbitrary, LinkOption.NOFOLLOW_LINKS), "被拒绝的任意输出文件必须保留");

        ArtifactManifestPublisher.abandon(
                storageRoot, "abandon-output-boundary", "target", List.of(pending, privateTemporary));
        assertFalse(Files.exists(pending, LinkOption.NOFOLLOW_LINKS), "合法待发布清单必须可清理");
        assertFalse(Files.exists(privateTemporary, LinkOption.NOFOLLOW_LINKS), "合法私有临时副本必须可清理");
        assertTrue(Files.exists(arbitrary, LinkOption.NOFOLLOW_LINKS), "abandon 不得误删任意输出文件");
    }

    @Test
    @DisplayName("清理删除失败必须报告 RECOVERY_CLEANUP 并保留已提交事实和残留路径")
    void cleanupFailureIsObservableWithoutFalseSuccess() throws Exception {
        ArtifactPublicationResult finalized = publish("cleanup-finalize", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path finalizePending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("cleanup-finalize", "target", finalized));
        ArtifactManifestException finalizeError = assertThrows(
                ArtifactManifestException.class,
                () -> ArtifactManifestPublisher.finalizeManifestForTest(
                        storageRoot,
                        "cleanup-finalize",
                        "target",
                        finalizePending,
                        limits(),
                        path -> { throw new IOException("测试注入删除失败"); }),
                "finalize 清理失败不得伪装成完全成功");
        assertEquals(ArtifactManifestException.RECOVERY_CLEANUP_CODE, finalizeError.code(), "finalize 清理失败必须报告稳定错误码");
        assertTrue(Files.isRegularFile(finalManifest("cleanup-finalize", "target"), LinkOption.NOFOLLOW_LINKS), "清理失败时已提交最终清单必须可观察");
        assertTrue(Files.exists(finalizePending, LinkOption.NOFOLLOW_LINKS), "清理失败时待发布清单残留必须可观察");
        assertTrue(Files.isRegularFile(storageRoot.resolve(finalized.relativePath()), LinkOption.NOFOLLOW_LINKS), "清理失败不得删除共享对象");

        ArtifactPublicationResult abandoned = publish("cleanup-abandon", "target", SECOND_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path abandonPending = ArtifactManifestPublisher.writePending(
                storageRoot, verifiedManifest("cleanup-abandon", "target", abandoned));
        ArtifactManifestException abandonError = assertThrows(
                ArtifactManifestException.class,
                () -> ArtifactManifestPublisher.abandonForTest(
                        storageRoot,
                        "cleanup-abandon",
                        "target",
                        List.of(abandonPending),
                        path -> { throw new IOException("测试注入删除失败"); }),
                "abandon 清理失败不得伪装成完全成功");
        assertEquals(ArtifactManifestException.RECOVERY_CLEANUP_CODE, abandonError.code(), "abandon 清理失败必须报告稳定错误码");
        assertTrue(Files.exists(abandonPending, LinkOption.NOFOLLOW_LINKS), "abandon 清理失败时待发布清单残留必须可观察");
        assertTrue(Files.isRegularFile(storageRoot.resolve(abandoned.relativePath()), LinkOption.NOFOLLOW_LINKS), "abandon 清理失败不得删除共享对象");
    }

    @Test
    @DisplayName("独立 JVM 收到 started 后中断应保留无最终清单的可分类残留")
    void interruptedLinuxProcessBeforeFlushLeavesStableRecoveryClassification() throws Exception {
        assumeTrue(System.getProperty("os.name", "").toLowerCase().contains("linux"), "C3 进程证据仅在 Linux 执行");
        ArtifactPublicationResult result = publish("interrupted-before-flush", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path rendezvous = storageRoot.resolve("interrupted-before-flush-rendezvous");
        Files.createDirectories(rendezvous);
        Process process = startRecoveryProcess(
                rendezvous, "worker-before-flush", "BEFORE_FLUSH", "interrupted-before-flush", "target", result.artifactDigest());
        Path pending;
        try {
            awaitFiles(rendezvous, Set.of("started-worker-before-flush"));
            pending = Path.of(Files.readString(rendezvous.resolve("pending-worker-before-flush"), StandardCharsets.UTF_8).trim());
            assertFalse(Files.exists(rendezvous.resolve("release"), LinkOption.NOFOLLOW_LINKS), "测试必须保持发布放行文件不存在");
            assertEquals(0L, Files.size(pending), "放行前不得写入任何 JSON 字节");
            process.destroyForcibly();
            assertTrue(process.waitFor(EVENT_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "被中断进程必须退出");
        } finally {
            process.destroyForcibly();
        }
        assertFalse(Files.exists(rendezvous.resolve("ready-worker-before-flush"), LinkOption.NOFOLLOW_LINKS), "放行前中断不得写入 ready 标记");
        assertFalse(Files.exists(finalManifest("interrupted-before-flush", "target"), LinkOption.NOFOLLOW_LINKS), "中断进程不得生成最终清单");
        ArtifactManifestPublisher.RecoveryStatus first = ArtifactManifestPublisher.classify(
                storageRoot, "interrupted-before-flush", "target", pending, limits());
        ArtifactManifestPublisher.RecoveryStatus second = ArtifactManifestPublisher.classify(
                storageRoot, "interrupted-before-flush", "target", pending, limits());
        assertTrue(first == ArtifactManifestPublisher.RecoveryStatus.CORRUPT
                        || first == ArtifactManifestPublisher.RecoveryStatus.INCOMPLETE,
                "started 后中断结果必须落在 CORRUPT 或 INCOMPLETE");
        assertEquals(first, second, "中断残留分类结果必须稳定");
        assertTrue(Files.isRegularFile(storageRoot.resolve(result.relativePath()), LinkOption.NOFOLLOW_LINKS), "中断恢复分类不得删除共享对象");
    }

    @Test
    @DisplayName("未知独立 JVM 动作必须非零退出并写入不泄露绝对路径的错误证据")
    void invalidRecoveryActionExitsNonZeroWithBoundedErrorEvidence() throws Exception {
        Path rendezvous = storageRoot.resolve("invalid-action-rendezvous");
        Files.createDirectories(rendezvous);
        Process process = startRecoveryProcess(
                rendezvous, "worker-invalid", "INVALID_ACTION", "invalid-action", "target", VALID_JAR_DIGEST);
        try {
            awaitFiles(rendezvous, Set.of("error-worker-invalid"));
            assertTrue(process.waitFor(EVENT_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "无效动作进程必须退出");
            assertNotEquals(0, process.exitValue(), "无效动作进程必须非零退出");
            String error = Files.readString(rendezvous.resolve("error-worker-invalid"), StandardCharsets.UTF_8);
            assertTrue(error.contains("未知进程动作：INVALID_ACTION"), "错误证据必须说明动作无效");
            assertFalse(error.contains(storageRoot.toAbsolutePath().toString()), "错误证据不得泄露绝对路径");
        } finally {
            process.destroyForcibly();
        }
    }

    @Test
    @DisplayName("两个独立 JVM 竞争同一最终清单时最多一次发布且一致竞争方仅幂等成功")
    void twoJvmCompetitionPublishesAtMostOnceAndAllowsOnlyMatchingIdempotency() throws Exception {
        ArtifactPublicationResult result = publish("manifest-race", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path rendezvous = storageRoot.resolve("rendezvous");
        Files.createDirectories(rendezvous);
        Process first = startRecoveryProcess(rendezvous, "worker-a", "COMPETE", "manifest-race", "target", result.artifactDigest());
        Process second = startRecoveryProcess(rendezvous, "worker-b", "COMPETE", "manifest-race", "target", result.artifactDigest());
        try {
            awaitFiles(rendezvous, Set.of("ready-worker-a", "ready-worker-b"));
            Files.writeString(rendezvous.resolve("release"), "放行\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            awaitFiles(rendezvous, Set.of("result-worker-a", "result-worker-b"));
            assertTrue(first.waitFor(EVENT_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "第一个 JVM 必须退出");
            assertTrue(second.waitFor(EVENT_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "第二个 JVM 必须退出");
            assertEquals(0, first.exitValue(), "第一个竞争 JVM 只能成功或幂等成功");
            assertEquals(0, second.exitValue(), "第二个竞争 JVM 只能成功或幂等成功");
            assertEquals("COMMITTED", Files.readString(rendezvous.resolve("result-worker-a"), StandardCharsets.UTF_8).trim(), "第一个竞争结果必须为 COMMITTED");
            assertEquals("COMMITTED", Files.readString(rendezvous.resolve("result-worker-b"), StandardCharsets.UTF_8).trim(), "第二个竞争结果必须为 COMMITTED");
            assertFalse(Files.exists(rendezvous.resolve("error-worker-a"), LinkOption.NOFOLLOW_LINKS), "第一个竞争 JVM 不得产生错误证据");
            assertFalse(Files.exists(rendezvous.resolve("error-worker-b"), LinkOption.NOFOLLOW_LINKS), "第二个竞争 JVM 不得产生错误证据");
            assertTrue(Files.isRegularFile(finalManifest("manifest-race", "target"), LinkOption.NOFOLLOW_LINKS), "竞争后只能存在完整最终清单");
            assertEquals(1, manifestFiles("manifest-race", "target").stream().filter(path -> path.getFileName().toString().endsWith(".json")).count(), "竞争最多只能发布一份最终清单");
            assertEquals(VALID_JAR_DIGEST, manifestArtifactDigest(finalManifest("manifest-race", "target")), "竞争最终清单摘要必须一致");
        } finally {
            first.destroyForcibly();
            second.destroyForcibly();
        }
    }

    @Test
    @DisplayName("Linux 进程中断后应只读分类并允许显式 finalize 或 abandon")
    void interruptedLinuxProcessLeavesObservableRecoveryResidue() throws Exception {
        assumeTrue(System.getProperty("os.name", "").toLowerCase().contains("linux"), "C3 进程证据仅在 Linux 执行");
        ArtifactPublicationResult result = publish("interrupted-valid", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Path rendezvous = storageRoot.resolve("interrupted-rendezvous");
        Files.createDirectories(rendezvous);
        Process process = startRecoveryProcess(
                rendezvous, "worker-valid", "VALID_PENDING", "interrupted-valid", "target", result.artifactDigest());
        Path pending;
        try {
            awaitFiles(rendezvous, Set.of("ready-worker-valid"));
            pending = Path.of(Files.readString(rendezvous.resolve("pending-worker-valid"), StandardCharsets.UTF_8).trim());
            process.destroyForcibly();
            assertTrue(process.waitFor(EVENT_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "被中断进程必须退出");
        } finally {
            process.destroyForcibly();
        }
        assertFalse(Files.exists(rendezvous.resolve("error-worker-valid"), LinkOption.NOFOLLOW_LINKS), "被中断的完整清单进程不得产生错误证据");
        assertStatus(
                ArtifactManifestPublisher.classify(storageRoot, "interrupted-valid", "target", pending, limits()),
                "INCOMPLETE");
        assertStatus(
                ArtifactManifestPublisher.finalizeManifest(storageRoot, "interrupted-valid", "target", pending, limits()),
                "COMMITTED");
        assertTrue(Files.isRegularFile(finalManifest("interrupted-valid", "target"), LinkOption.NOFOLLOW_LINKS), "显式 finalize 必须完成清单");

        ArtifactPublicationResult interruptedResult = publish("interrupted-write", "target", VALID_JAR, ArtifactPublicationRequest.Mode.SHARED);
        Process interruptedWrite = startRecoveryProcess(
                rendezvous, "worker-interrupted-write", "INTERRUPTED_WRITE", "interrupted-write", "target", interruptedResult.artifactDigest());
        Path interruptedPending;
        try {
            awaitFiles(rendezvous, Set.of("ready-worker-interrupted-write"));
            interruptedPending = Path.of(Files.readString(
                    rendezvous.resolve("pending-worker-interrupted-write"), StandardCharsets.UTF_8).trim());
            interruptedWrite.destroyForcibly();
            assertTrue(interruptedWrite.waitFor(EVENT_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "中途写入进程必须退出");
        } finally {
            interruptedWrite.destroyForcibly();
        }
        assertFalse(
                Files.exists(rendezvous.resolve("error-worker-interrupted-write"), LinkOption.NOFOLLOW_LINKS),
                "被强制中断的中途写入进程不得产生错误证据");
        assertStatus(
                ArtifactManifestPublisher.classify(storageRoot, "interrupted-write", "target", interruptedPending, limits()),
                "CORRUPT");
        ArtifactManifestPublisher.abandon(
                storageRoot, "interrupted-write", "target", List.of(interruptedPending));
        assertFalse(Files.exists(interruptedPending, LinkOption.NOFOLLOW_LINKS), "显式 abandon 必须清理当前中途写入清单");
        assertTrue(Files.isRegularFile(storageRoot.resolve(interruptedResult.relativePath()), LinkOption.NOFOLLOW_LINKS), "abandon 不得删除共享对象");
    }

    @Test
    @DisplayName("Linux 32 个独立 JVM 同输入并发发布共享构件和调用清单")
    void linuxStressSameInputUsesIndependentJvmProcesses() throws Exception {
        assumeTrue(System.getProperty("os.name", "").toLowerCase().contains("linux"), "压力证据仅在 Linux 执行");
        runStressScenario(false);
    }

    @Test
    @DisplayName("Linux 32 个独立 JVM 交替输入并发发布共享构件和调用清单")
    void linuxStressAlternatingInputsRemainSeparated() throws Exception {
        assumeTrue(System.getProperty("os.name", "").toLowerCase().contains("linux"), "压力证据仅在 Linux 执行");
        runStressScenario(true);
    }

    private void runStressScenario(boolean alternating) throws Exception {
        String prefix = alternating ? "manifest-stress-different" : "manifest-stress-same";
        Path rendezvous = storageRoot.resolve(prefix + "-rendezvous");
        Files.createDirectories(rendezvous);
        List<Process> processes = new ArrayList<>(STRESS_WORKERS);
        Map<String, String> expectedDigests = new HashMap<>();
        Map<String, String> expectedVariants = new HashMap<>();
        Set<String> workers = new HashSet<>();
        try {
            for (int index = 0; index < STRESS_WORKERS; index++) {
                String workerId = "worker-" + index;
                String invocationId = prefix + "-invocation-" + index;
                String variant = alternating && index % 2 == 1 ? "SECOND" : "FIRST";
                workers.add(workerId);
                expectedVariants.put(workerId, variant);
                expectedDigests.put(workerId, "SECOND".equals(variant) ? SECOND_JAR_DIGEST : VALID_JAR_DIGEST);
                processes.add(startStressProcess(
                        variant, invocationId, "target", rendezvous, workerId));
            }
            Set<String> ready = workers.stream().map(worker -> "ready-" + worker).collect(java.util.stream.Collectors.toSet());
            awaitFiles(rendezvous, ready, STRESS_EVENT_TIMEOUT);
            Files.writeString(
                    rendezvous.resolve("release"),
                    "放行\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
            awaitStressTerminals(rendezvous, workers, STRESS_EVENT_TIMEOUT);
            for (Process process : processes) {
                assertTrue(process.waitFor(STRESS_EVENT_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "压力进程必须退出");
                assertEquals(0, process.exitValue(), "压力进程必须正常退出");
            }

            long errorCount;
            try (Stream<Path> entries = Files.list(rendezvous)) {
                errorCount = entries.filter(path -> path.getFileName().toString().startsWith("error-")).count();
            }
            assertEquals(0L, errorCount, "压力测试不得产生错误证据");
            long resultCount;
            try (Stream<Path> entries = Files.list(rendezvous)) {
                resultCount = entries.filter(path -> path.getFileName().toString().startsWith("result-")).count();
            }
            assertEquals(STRESS_WORKERS, resultCount, "压力测试必须产生全部结果证据");
            for (String worker : workers) {
                String[] fields = Files.readString(rendezvous.resolve("result-" + worker), StandardCharsets.UTF_8)
                        .trim()
                        .split("\\|", -1);
                assertEquals(3, fields.length, "结果证据字段必须完整");
                assertEquals("COMMITTED", fields[0], "结果必须完成清单提交");
                assertEquals(expectedVariants.get(worker), fields[1], "结果输入变体必须与 worker 映射一致");
                assertEquals(expectedDigests.get(worker), fields[2], "结果摘要必须与输入变体一致");
            }

            Path manifests = storageRoot.resolve("manifests");
            long committedManifestCount = countRegularFiles(manifests, path -> path.getFileName().toString().endsWith(".json"));
            assertEquals(STRESS_WORKERS, committedManifestCount, "最终清单必须每个调用各有一份");
            for (int index = 0; index < STRESS_WORKERS; index++) {
                String invocationId = prefix + "-invocation-" + index;
                Path finalPath = finalManifest(invocationId, "target");
                assertTrue(Files.isRegularFile(finalPath, LinkOption.NOFOLLOW_LINKS), "每个调用必须有完整最终清单");
                ArtifactInvocationManifest manifest = ArtifactManifestCodec.read(Files.readAllBytes(finalPath));
                String expectedDigest = alternating && index % 2 == 1 ? SECOND_JAR_DIGEST : VALID_JAR_DIGEST;
                assertEquals(ArtifactInvocationManifest.Status.COMMITTED, manifest.status(), "最终清单必须为 COMMITTED");
                assertEquals(expectedDigest, manifest.artifact().sha256(), "最终清单摘要不得交叉串线");
            }
            Path objects = storageRoot.resolve("objects").resolve("sha256");
            long objectCount = countRegularFiles(objects, path -> path.getFileName().toString().endsWith(".jar"));
            assertEquals(alternating ? 2L : 1L, objectCount, "共享对象数量必须按输入去重");
            assertSharedObject(VALID_JAR_DIGEST, VALID_JAR);
            if (alternating) {
                assertSharedObject(SECOND_JAR_DIGEST, SECOND_JAR);
            }
            assertEquals(0L, countRegularFiles(storageRoot, path -> {
                String name = path.getFileName().toString();
                return name.endsWith(".json.tmp") || name.endsWith(".json.committed.tmp");
            }), "不得残留 pending 或 committed.tmp");
            Path invocations = storageRoot.resolve("invocations");
            assertEquals(STRESS_WORKERS, countDirectories(invocations), "调用工作区必须各自唯一");
            for (int index = 0; index < STRESS_WORKERS; index++) {
                Path target = invocations.resolve(prefix + "-invocation-" + index).resolve("targets").resolve("target");
                assertTrue(Files.isDirectory(target.resolve("work"), LinkOption.NOFOLLOW_LINKS), "调用工作区必须独立");
                assertTrue(Files.isDirectory(target.resolve("outputs"), LinkOption.NOFOLLOW_LINKS), "调用输出目录必须独立");
            }
        } finally {
            for (Process process : processes) {
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
            }
        }
    }

    private Process startStressProcess(
            String variant, String invocationId, String targetToken, Path rendezvous, String workerId) throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // 每个 worker 的 stderr 落到独立文件，崩溃时可查文件诊断，避免并发写同一文件与污染 CI 日志
        Path stderr = rendezvous.resolve("stderr-" + workerId + ".log");
        return new ProcessBuilder(
                        java,
                        "-cp",
                        System.getProperty("java.class.path"),
                        ArtifactManifestStressProcessHelper.class.getName(),
                        variant,
                        storageRoot.toString(),
                        invocationId,
                        targetToken,
                        rendezvous.toString(),
                        workerId)
                .redirectError(stderr.toFile())
                .start();
    }

    private void assertSharedObject(String digest, byte[] expectedBytes) throws IOException {
        Path object = storageRoot.resolve("objects/sha256").resolve(digest.substring(0, 2)).resolve(digest + ".jar");
        assertTrue(Files.isRegularFile(object, LinkOption.NOFOLLOW_LINKS), "共享对象必须是完整普通文件");
        assertArrayEquals(expectedBytes, Files.readAllBytes(object), "共享对象字节必须与固定 fixture 一致");
        assertEquals(digest, independentSha256(Files.readAllBytes(object)), "共享对象摘要必须正确");
    }

    private static long countRegularFiles(Path root, java.util.function.Predicate<Path> predicate) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return 0L;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).filter(predicate).count();
        }
    }

    private static long countDirectories(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return 0L;
        }
        try (Stream<Path> paths = Files.list(root)) {
            return paths.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).count();
        }
    }

    private static void awaitStressTerminals(Path directory, Set<String> workers, Duration timeout)
            throws IOException, InterruptedException {
        Set<String> remaining = new HashSet<>(workers);
        try (WatchService watcher = FileSystems.getDefault().newWatchService()) {
            directory.register(watcher, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
            try (Stream<Path> existing = Files.list(directory)) {
                existing.map(path -> path.getFileName().toString()).forEach(name -> removeTerminalWorker(remaining, name));
            }
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!remaining.isEmpty()) {
                long nanos = deadline - System.nanoTime();
                if (nanos <= 0) {
                    throw new AssertionError("等待结果或错误事件超时，仍缺少：" + remaining);
                }
                WatchKey key = watcher.poll(nanos, TimeUnit.NANOSECONDS);
                if (key == null) {
                    throw new AssertionError("等待结果或错误事件超时，仍缺少：" + remaining);
                }
                for (WatchEvent<?> event : key.pollEvents()) {
                    if (event.kind() != StandardWatchEventKinds.OVERFLOW) {
                        removeTerminalWorker(remaining, ((Path) event.context()).getFileName().toString());
                    }
                }
                assertTrue(key.reset(), "结果事件监听器必须保持有效");
            }
        }
    }

    private static void removeTerminalWorker(Set<String> remaining, String name) {
        if (name.startsWith("result-")) {
            remaining.remove(name.substring("result-".length()));
        } else if (name.startsWith("error-")) {
            remaining.remove(name.substring("error-".length()));
        }
    }

    private ArtifactPublicationResult publish(
            String invocationId, String targetToken, byte[] bytes, ArtifactPublicationRequest.Mode mode) throws IOException {
        return new ArtifactPublisher().publish(new ArtifactPublicationRequest(
                storageRoot, invocationId, targetToken, independentSha256(bytes), mode, limits()), bytes);
    }

    private ArtifactInvocationManifest verifiedManifest(
            String invocationId, String targetToken, ArtifactPublicationResult result) {
        return new ArtifactInvocationManifest(
                1,
                invocationId,
                targetToken,
                ArtifactInvocationManifest.Status.VERIFIED,
                new ArtifactInvocationManifest.Artifact(
                        result.storageKind(), result.relativePath(), result.artifactDigest(), result.length()),
                new ArtifactInvocationManifest.Inputs(null, null, targetToken),
                null);
    }

    private ArtifactPublicationRequest.Limits limits() {
        return new ArtifactPublicationRequest.Limits(MAX_BYTES, MAX_ENTRIES, MAX_ENTRY_NAME_LENGTH);
    }

    private Path invocationRoot(String invocationId) {
        return storageRoot.resolve("invocations").resolve(invocationId);
    }

    private Path targetRoot(String invocationId, String targetToken) {
        return invocationRoot(invocationId).resolve("targets").resolve(targetToken);
    }

    private Path finalManifest(String invocationId, String targetToken) {
        return storageRoot.resolve("manifests").resolve(invocationId).resolve(targetToken + ".json");
    }

    private List<Path> manifestFiles(String invocationId, String targetToken) throws IOException {
        Path parent = finalManifest(invocationId, targetToken).getParent();
        try (Stream<Path> paths = Files.list(parent)) {
            return paths.toList();
        }
    }

    private String manifestArtifactDigest(Path path) throws IOException {
        return ArtifactManifestCodec.read(Files.readAllBytes(path)).artifact().sha256();
    }

    private void assertStatus(Object actual, String expected) {
        assertEquals(expected, String.valueOf(actual), "恢复状态必须稳定");
    }

    private Process startRecoveryProcess(
            Path rendezvous, String workerId, String action, String invocationId, String targetToken, String digest) throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // 每个 worker 的 stderr 落到独立文件，崩溃时可查文件诊断，避免并发写同一文件与污染 CI 日志
        Path stderr = rendezvous.resolve("stderr-" + workerId + ".log");
        return new ProcessBuilder(
                        java,
                        "-cp",
                        System.getProperty("java.class.path"),
                        ArtifactManifestRecoveryProcessHelper.class.getName(),
                        storageRoot.toString(),
                        invocationId,
                        targetToken,
                        rendezvous.toString(),
                        digest,
                        workerId,
                        action)
                .redirectError(stderr.toFile())
                .start();
    }

    private static void awaitFiles(Path directory, Set<String> expectedNames) throws IOException, InterruptedException {
        awaitFiles(directory, expectedNames, EVENT_TIMEOUT);
    }

    private static void awaitFiles(Path directory, Set<String> expectedNames, Duration timeout)
            throws IOException, InterruptedException {
        Set<String> remaining = new HashSet<>(expectedNames);
        try (WatchService watcher = FileSystems.getDefault().newWatchService()) {
            directory.register(watcher, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
            try (Stream<Path> existing = Files.list(directory)) {
                existing.map(path -> path.getFileName().toString()).forEach(remaining::remove);
            }
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!remaining.isEmpty()) {
                long nanos = deadline - System.nanoTime();
                if (nanos <= 0) {
                    throw new AssertionError("等待文件事件超时，仍缺少：" + remaining);
                }
                WatchKey key = watcher.poll(nanos, TimeUnit.NANOSECONDS);
                if (key == null) {
                    throw new AssertionError("等待文件事件超时，仍缺少：" + remaining);
                }
                for (WatchEvent<?> event : key.pollEvents()) {
                    if (event.kind() != StandardWatchEventKinds.OVERFLOW) {
                        remaining.remove(((Path) event.context()).getFileName().toString());
                    }
                }
                assertTrue(key.reset(), "文件事件监听器必须保持有效");
            }
        }
    }

    private static boolean supportsSymlinks() {
        try {
            Path parent = Files.createTempDirectory("allinmc-manifest-link-test-");
            Path target = parent.resolve("target");
            Path link = parent.resolve("link");
            Files.createFile(target);
            Files.createSymbolicLink(link, target);
            Files.deleteIfExists(link);
            Files.deleteIfExists(target);
            Files.deleteIfExists(parent);
            return true;
        } catch (IOException | UnsupportedOperationException exception) {
            return false;
        }
    }

    private static String independentSha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("运行时必须提供 SHA-256", exception);
        }
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted((first, second) -> Integer.compare(second.getNameCount(), first.getNameCount()))
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException exception) {
                            throw new RuntimeException(exception);
                        }
                    });
        } catch (RuntimeException exception) {
            if (exception.getCause() instanceof IOException ioException) {
                throw ioException;
            }
            throw exception;
        }
    }
}
