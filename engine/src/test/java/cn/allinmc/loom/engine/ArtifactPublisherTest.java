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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("不可变构件工作区与发布协议")
class ArtifactPublisherTest {
    private static final String VALID_JAR_BASE64 =
            "UEsDBBQAAAAAAAAAIQCyfwLuGQAAABkAAAAUAAAATUVUQS1JTkYvTUFOSUZFU1QuTUZNYW5pZmVzdC1WZXJzaW9uOiAxLjANCg0KUEsBAhQAFAAAAAAAAAAhALJ/Au4ZAAAAGQAAABQAAAAAAAAAAAAAAIABAAAAAE1FVEEtSU5GL01BTklGRVNULk1GUEsFBgAAAAABAAEAQgAAAEsAAAAAAA==";
    private static final String SECOND_JAR_BASE64 =
            "UEsDBBQAAAAAAAAAIQB02M64LgAAAC4AAAAUAAAATUVUQS1JTkYvTUFOSUZFU1QuTUZNYW5pZmVzdC1WZXJzaW9uOiAxLjANCkNyZWF0ZWQtQnk6IGZpeHR1cmUNCg0KUEsBAhQAFAAAAAAAAAAhAHTYzrguAAAALgAAABQAAAAAAAAAAAAAAIABAAAAAE1FVEEtSU5GL01BTklGRVNULk1GUEsFBgAAAAABAAEAQgAAAGAAAAAAAA==";
    private static final byte[] VALID_JAR = Base64.getDecoder().decode(VALID_JAR_BASE64);
    private static final byte[] SECOND_JAR = Base64.getDecoder().decode(SECOND_JAR_BASE64);
    private static final String VALID_JAR_DIGEST = "893b9d9c907c53e9da0423d955e1a20294a1c4ac1431331836397a7efee45da3";
    private static final String SECOND_JAR_DIGEST = "82e09a478b24f3b566394d4fe3e9a636bcea3a7f5d33ed70481c137a6938dc91";
    private static final String OWNER_MARKER_NAME = "owner.marker";
    private static final String OWNER_MARKER_PREFIX = "allinmc-loom-artifact-v1\n";
    private static final String PATH_CODE = "AICL-ARTIFACT-PATH";
    private static final String OWNER_CODE = "AICL-ARTIFACT-OWNER";
    private static final String FORMAT_CODE = "AICL-ARTIFACT-FORMAT";
    private static final String DIGEST_CODE = "AICL-ARTIFACT-DIGEST";
    private static final String CONFLICT_CODE = "AICL-ARTIFACT-CONFLICT";
    private static final long MAX_BYTES = 1_048_576L;
    private static final int MAX_ENTRIES = 32;
    private static final int MAX_ENTRY_NAME_LENGTH = 256;
    private static final Duration EVENT_TIMEOUT = Duration.ofSeconds(30);

    @TempDir
    Path storageRoot;

    @Test
    @DisplayName("固定 JAR 字节应通过独立摘要和中央目录校验")
    void fixedJarFixtureHasIndependentDigestAndZipDirectory() throws IOException {
        assertEquals(VALID_JAR_DIGEST, independentSha256(VALID_JAR), "固定 JAR 的预计算摘要必须保持独立一致");
        assertEquals(SECOND_JAR_DIGEST, independentSha256(SECOND_JAR), "第二个固定 JAR 的预计算摘要必须保持独立一致");
        assertTrue(isReadableZip(VALID_JAR), "固定 JAR 必须包含可读中央目录");
        assertTrue(isReadableZip(SECOND_JAR), "第二个固定 JAR 必须包含可读中央目录");
    }

    @Test
    @DisplayName("显式存储根应生成共享对象和调用目标工作区")
    void explicitStorageRootPublishesSharedObjectUnderRequestRoot() throws IOException {
        ArtifactPublicationResult result = publish(request("invocation-explicit", "target-explicit", VALID_JAR_DIGEST, modeAuto()), VALID_JAR);

        assertEquals(ArtifactPublicationResult.StorageKind.SHARED, result.storageKind(), "同一文件系统的自动模式应优先返回共享对象");
        assertEquals(VALID_JAR.length, result.length(), "结果长度必须等于已验证字节长度");
        assertEquals(VALID_JAR_DIGEST, result.artifactDigest(), "结果摘要必须是实际构件摘要");
        assertEquals(
                "objects/sha256/" + VALID_JAR_DIGEST.substring(0, 2) + "/" + VALID_JAR_DIGEST + ".jar",
                slashPath(result.relativePath()),
                "共享对象引用必须只由摘要路径派生");
        assertCompleteResult(result, VALID_JAR, VALID_JAR_DIGEST);
        assertTrue(
                Files.isDirectory(storageRoot.resolve("invocations/invocation-explicit/targets/target-explicit/work")),
                "当前目标必须拥有独立 work 目录");
        assertTrue(
                Files.isDirectory(storageRoot.resolve("invocations/invocation-explicit/targets/target-explicit/outputs")),
                "当前目标必须拥有独立 outputs 目录");
        assertFalse(Files.exists(storageRoot.resolve("build")), "发布不得偷偷使用项目 build 根");
    }

    @Test
    @DisplayName("调用目录被普通文件占用时应拒绝接管且保留原字节")
    void invocationRegularFileCollisionFailsClosed() throws IOException {
        Path invocations = storageRoot.resolve("invocations");
        Files.createDirectories(invocations);
        Path collision = invocations.resolve("invocation-file");
        byte[] original = "调用目录占位字节".getBytes(StandardCharsets.UTF_8);
        Files.write(collision, original, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(request("invocation-file", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                "普通文件不得被接管为调用目录");

        assertArtifactError(error, OWNER_CODE, "invocationId");
        assertArrayEquals(original, Files.readAllBytes(collision), "调用目录碰撞不得改变原文件字节");
    }

    @Test
    @DisplayName("调用 owner marker 不匹配时应拒绝发布且保留既有对象")
    void invocationMarkerMismatchFailsClosed() throws IOException {
        publish(request("invocation-marker", "seed", VALID_JAR_DIGEST, modeAuto()), VALID_JAR);
        Path invocation = invocationRoot("invocation-marker");
        Path marker = invocation.resolve(OWNER_MARKER_NAME);
        assertTrue(Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS), "调用目录必须有普通 owner marker");
        byte[] originalMarker = Files.readAllBytes(marker);
        Files.writeString(marker, "另一个调用\n", StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(request("invocation-marker", "next", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                "owner marker 不匹配不得接管既有调用目录");

        assertArtifactError(error, OWNER_CODE, "invocationId");
        assertFalse(Arrays.equals(originalMarker, Files.readAllBytes(marker)), "测试必须确实制造 marker 不匹配现场");
        assertTrue(Files.exists(storageRoot.resolve("objects/sha256/" + VALID_JAR_DIGEST.substring(0, 2))), "既有共享对象目录必须保留");
    }

    @Test
    @DisplayName("根、调用、目标和对象目录的普通文件类型均不得冒充目录")
    void regularFilesCannotMasqueradeAsDirectories() throws IOException {
        Path rootFile = storageRoot.resolve("root-file");
        Files.writeString(rootFile, "根文件", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        ArtifactPublicationException rootError = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(request(rootFile, "invocation", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                "存储根普通文件必须失败");
        assertArtifactError(rootError, PATH_CODE, "storageRoot");

        Path invocations = storageRoot.resolve("invocations");
        Files.createDirectories(invocations);
        Path invocationFile = invocations.resolve("invocation-dir-file");
        Files.writeString(invocationFile, "调用文件", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        ArtifactPublicationException invocationError = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(request("invocation-dir-file", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                "调用目录普通文件必须失败");
        assertArtifactError(invocationError, OWNER_CODE, "invocationId");
        assertEquals("调用文件", Files.readString(invocationFile), "调用目录普通文件字节不得改变");

        publish(request("target-dir-file", "seed", VALID_JAR_DIGEST, modeAuto()), VALID_JAR);
        Path targetFile = targetRoot("target-dir-file", "target-file");
        Files.writeString(targetFile, "目标文件", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        ArtifactPublicationException targetError = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(request("target-dir-file", "target-file", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                "目标目录普通文件必须失败");
        assertArtifactError(targetError, PATH_CODE, "targetToken");
        assertEquals("目标文件", Files.readString(targetFile), "目标目录普通文件字节不得改变");

        Path objectsRoot = Files.createTempDirectory(storageRoot, "objects-file-root");
        Path objects = objectsRoot.resolve("objects");
        Files.writeString(objects, "对象文件", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        ArtifactPublicationException objectsError = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(request(objectsRoot, "objects-file", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                "objects 普通文件必须失败");
        assertArtifactError(objectsError, PATH_CODE, "objects");
    }

    @Test
    @DisplayName("符号链接根、调用、目标和对象路径均不得跟随")
    void symlinkedPublicationPathsAreRejectedWithoutFollowing() throws IOException {
        assumeTrue(supportsSymlinks(), "当前文件系统不支持符号链接时跳过本例");
        Path outside = Files.createTempDirectory("allinmc-artifact-outside-");
        try {
            Path rootLink = storageRoot.resolve("root-link");
            Files.createSymbolicLink(rootLink, outside);
            ArtifactPublicationException rootError = assertThrows(
                    ArtifactPublicationException.class,
                    () -> publish(request(rootLink, "invocation", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                    "符号链接存储根不得被跟随");
            assertArtifactError(rootError, PATH_CODE, "storageRoot");
            assertFalse(Files.exists(outside.resolve("invocations")), "根符号链接拒绝不得在外部创建调用目录");
            Files.delete(rootLink);

            Path invocations = storageRoot.resolve("invocations");
            Files.createDirectories(invocations);
            Path invocationLink = invocations.resolve("invocation-link");
            Files.createSymbolicLink(invocationLink, outside);
            ArtifactPublicationException invocationError = assertThrows(
                    ArtifactPublicationException.class,
                    () -> publish(request("invocation-link", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                    "符号链接调用目录不得被跟随");
            assertArtifactError(invocationError, PATH_CODE, "invocationId");
            assertFalse(Files.exists(outside.resolve("targets")), "调用符号链接拒绝不得在外部创建目标目录");
            Files.delete(invocationLink);

            publish(request("target-link", "seed", SECOND_JAR_DIGEST, modeAuto()), SECOND_JAR);
            Path targetLink = targetRoot("target-link", "linked-target");
            Files.createSymbolicLink(targetLink, outside);
            ArtifactPublicationException targetError = assertThrows(
                    ArtifactPublicationException.class,
                    () -> publish(request("target-link", "linked-target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                    "符号链接目标目录不得被跟随");
            assertArtifactError(targetError, PATH_CODE, "targetToken");
            assertFalse(Files.exists(outside.resolve("work")), "目标符号链接拒绝不得在外部创建 work");
            Files.delete(targetLink);

            Path objectPrefix = storageRoot.resolve("objects/sha256");
            Files.createDirectories(objectPrefix);
            Path prefixLink = objectPrefix.resolve(VALID_JAR_DIGEST.substring(0, 2));
            Files.createSymbolicLink(prefixLink, outside);
            ArtifactPublicationException objectError = assertThrows(
                    ArtifactPublicationException.class,
                    () -> publish(request("object-link", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                    "符号链接对象前缀不得被跟随");
            assertArtifactError(objectError, PATH_CODE, "objects");
            assertFalse(Files.exists(outside.resolve(VALID_JAR_DIGEST + ".jar")), "对象符号链接拒绝不得在外部创建对象");
        } finally {
            deleteRecursively(outside);
        }
    }

    @Test
    @DisplayName("穿过系统符号链接祖先的存储根应正常发布且对象落在真实位置")
    void storageRootThroughSystemSymlinkPublishes() throws IOException {
        assumeTrue(supportsSymlinks(), "当前文件系统不支持符号链接时跳过本例");
        Path realBase = Files.createTempDirectory("allinmc-artifact-realbase-");
        try {
            Path link = realBase.getParent().resolve("link-" + realBase.getFileName());
            Files.createSymbolicLink(link, realBase);
            try {
                Path symlinkedRoot = link.resolve("storage");
                ArtifactPublicationResult result = publish(
                        request(symlinkedRoot, "invocation-symlinked", "target-symlinked", VALID_JAR_DIGEST, modeAuto()),
                        VALID_JAR);

                assertEquals(VALID_JAR_DIGEST, result.artifactDigest(), "穿符号链接的存储根必须发布出正确摘要");
                assertEquals(VALID_JAR.length, result.length(), "穿符号链接的存储根必须发布出正确长度");
                Path artifact = realBase.resolve("storage").resolve(result.relativePath()).normalize();
                assertTrue(Files.isRegularFile(artifact, LinkOption.NOFOLLOW_LINKS), "对象必须落在符号链接指向的真实位置");
                assertArrayEquals(VALID_JAR, Files.readAllBytes(artifact), "真实位置的对象必须保留完整构件字节");
                assertEquals(VALID_JAR_DIGEST, independentSha256(Files.readAllBytes(artifact)), "真实位置的对象必须通过独立摘要复验");
            } finally {
                Files.deleteIfExists(link);
            }
        } finally {
            deleteRecursively(realBase);
        }
    }

    @Test
    @DisplayName("穿系统符号链接存储根的显式暂存输入应通过位置校验并正常发布")
    void storageRootThroughSystemSymlinkAcceptsStagedInputWithinWork() throws IOException {
        assumeTrue(supportsSymlinks(), "当前文件系统不支持符号链接时跳过本例");
        Path realBase = Files.createTempDirectory("allinmc-artifact-realbase-");
        try {
            Path link = realBase.getParent().resolve("link-" + realBase.getFileName());
            Files.createSymbolicLink(link, realBase);
            try {
                Path symlinkedRoot = link.resolve("storage");
                ArtifactPublicationRequest request = request(
                        symlinkedRoot, "invocation-staged", "target-staged", VALID_JAR_DIGEST, modeShared());
                Path work = realBase.resolve("storage/invocations/invocation-staged/targets/target-staged/work");
                Files.createDirectories(work);
                Path invocation = realBase.resolve("storage/invocations/invocation-staged");
                Files.writeString(
                        invocation.resolve(OWNER_MARKER_NAME),
                        OWNER_MARKER_PREFIX + "invocation-staged\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
                Path staged = work.resolve("staged.jar");
                Files.write(staged, VALID_JAR, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);

                ArtifactPublicationResult result = publish(request, staged);

                assertEquals(VALID_JAR_DIGEST, result.artifactDigest(), "穿符号链接存储根的显式暂存输入必须发布出正确摘要");
                Path artifact = realBase.resolve("storage").resolve(result.relativePath()).normalize();
                assertTrue(Files.isRegularFile(artifact, LinkOption.NOFOLLOW_LINKS), "对象必须落在符号链接指向的真实位置");
                assertArrayEquals(VALID_JAR, Files.readAllBytes(artifact), "真实位置的对象必须保留完整构件字节");
            } finally {
                Files.deleteIfExists(link);
            }
        } finally {
            deleteRecursively(realBase);
        }
    }

    @Test
    @DisplayName("存储根本体为符号链接时仍必须拒绝跟随")
    void storageRootThatIsItselfSymlinkIsStillRejected() throws IOException {
        assumeTrue(supportsSymlinks(), "当前文件系统不支持符号链接时跳过本例");
        Path outside = Files.createTempDirectory("allinmc-artifact-selflink-");
        try {
            Path link = storageRoot.resolve("self-link-root");
            Files.createSymbolicLink(link, outside);
            ArtifactPublicationException error = assertThrows(
                    ArtifactPublicationException.class,
                    () -> publish(request(link, "invocation-selflink", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                    "存储根本体为符号链接时必须拒绝跟随");
            assertArtifactError(error, PATH_CODE, "storageRoot");
            assertFalse(Files.exists(outside.resolve("invocations")), "存储根本体符号链接拒绝不得在外部创建调用目录");
        } finally {
            deleteRecursively(outside);
        }
    }

    @Test
    @DisplayName("调用 ID、目标 token 和暂存路径越界时应拒绝目录外逃逸")
    void unsafeIdentifiersAndStagedPathEscapeAreRejected() throws IOException {
        ArtifactPublicationException invocationError = assertThrows(
                ArtifactPublicationException.class,
                () -> request("../escape", "target", VALID_JAR_DIGEST, modeAuto()),
                "调用 ID 不得包含目录分隔或父目录片段");
        assertArtifactError(invocationError, PATH_CODE, "invocationId");

        ArtifactPublicationException targetError = assertThrows(
                ArtifactPublicationException.class,
                () -> request("invocation", "target/../escape", VALID_JAR_DIGEST, modeAuto()),
                "目标 token 不得包含路径片段");
        assertArtifactError(targetError, PATH_CODE, "targetToken");

        String maximumLengthToken = "t".repeat(128);
        assertEquals(
                maximumLengthToken,
                request(maximumLengthToken, maximumLengthToken, null, modePrivate()).invocationId(),
                "128 个字符的安全标识必须仍然可用");
        ArtifactPublicationException longInvocationError = assertThrows(
                ArtifactPublicationException.class,
                () -> request("i".repeat(129), "target", VALID_JAR_DIGEST, modeAuto()),
                "超过固定长度上限的调用 ID 必须失败");
        assertArtifactError(longInvocationError, PATH_CODE, "invocationId");
        ArtifactPublicationException longTargetError = assertThrows(
                ArtifactPublicationException.class,
                () -> request("invocation", "t".repeat(129), VALID_JAR_DIGEST, modeAuto()),
                "超过固定长度上限的目标 token 必须失败");
        assertArtifactError(longTargetError, PATH_CODE, "targetToken");

        Path outside = Files.createTempFile("allinmc-artifact-staged-outside-", ".jar");
        try {
            Files.write(outside, VALID_JAR, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            ArtifactPublicationException stagedError = assertThrows(
                    ArtifactPublicationException.class,
                    () -> publish(request("staged-escape", "target", VALID_JAR_DIGEST, modeAuto()), outside),
                    "暂存输入越出显式存储根时必须失败");
            assertArtifactError(stagedError, PATH_CODE, "stagedInput");
            assertArrayEquals(VALID_JAR, Files.readAllBytes(outside), "目录外暂存文件不得被清理或覆盖");
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    @DisplayName("空文件、截断 ZIP 和随机字节均应以格式错误拒绝")
    void emptyTruncatedAndRandomBytesAreRejectedAsInvalidArchives() throws IOException {
        List<byte[]> invalidArchives = List.of(
                new byte[0],
                Arrays.copyOf(VALID_JAR, VALID_JAR.length - 8),
                "not-a-zip".getBytes(StandardCharsets.UTF_8));
        for (byte[] invalid : invalidArchives) {
            ArtifactPublicationException error = assertThrows(
                    ArtifactPublicationException.class,
                    () -> publish(request("format-" + invalid.length, "target", null, modeAuto()), invalid),
                    "空、截断或随机字节不得生成成功引用");
            assertArtifactError(error, FORMAT_CODE, "stagedInput");
        }
        assertNoPublishedObject(VALID_JAR_DIGEST, "格式失败不得留下共享对象");
    }

    @Test
    @DisplayName("错误摘要和超限构件均应拒绝且不产生成功结果")
    void wrongDigestAndOversizedArchiveAreRejected() throws IOException {
        ArtifactPublicationException digestError = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(request("wrong-digest", "target", "0".repeat(64), modeAuto()), VALID_JAR),
                "预期摘要错误必须失败闭锁");
        assertArtifactError(digestError, DIGEST_CODE, "expectedDigest");

        byte[] oversized = oversizedJar();
        ArtifactPublicationException sizeError = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(
                        request("oversized", "target", null, modeAuto(), newLimits(128L, MAX_ENTRIES, MAX_ENTRY_NAME_LENGTH)),
                        oversized),
                "超过协议限制的构件必须失败闭锁");
        assertArtifactError(sizeError, FORMAT_CODE, "stagedInput");
        assertNoPublishedObject(VALID_JAR_DIGEST, "摘要失败和超限失败均不得留下共享对象");
    }

    @Test
    @DisplayName("ZIP 条目名限额恰好容纳清单名时通过，少一个字符时拒绝")
    void zipEntryNameLimitAcceptsExactBoundary() throws IOException {
        int manifestNameLength = "META-INF/MANIFEST.MF".length();
        var exactLimits = newLimits(VALID_JAR.length, 1, manifestNameLength);
        var result = publish(request("entry-name-exact", "target", VALID_JAR_DIGEST, modePrivate(), exactLimits), VALID_JAR);
        assertCompleteResult(result, VALID_JAR, VALID_JAR_DIGEST);

        var shortLimits = newLimits(VALID_JAR.length, 1, manifestNameLength - 1);
        var error = assertThrows(ArtifactPublicationException.class,
                () -> publish(request("entry-name-short", "target", VALID_JAR_DIGEST, modePrivate(), shortLimits), VALID_JAR));
        assertArtifactError(error, FORMAT_CODE, "stagedInput");
        assertEquals("构件条目名称超过限制", error.getMessage(), "诊断应明确指出条目名称超限");
    }

    @Test
    @DisplayName("已有同摘要共享对象应复验后复用且不改变字节和修改时间")
    void existingMatchingSharedObjectIsRevalidatedWithoutReplacement() throws IOException {
        ArtifactPublicationResult first = publish(request("reuse-first", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR);
        Path object = resolveResult(first);
        FileTime before = Files.getLastModifiedTime(object, LinkOption.NOFOLLOW_LINKS);
        byte[] original = Files.readAllBytes(object);

        ArtifactPublicationResult second = publish(request("reuse-second", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR);

        assertEquals(ArtifactPublicationResult.StorageKind.SHARED, second.storageKind(), "同摘要对象复验成功后应返回共享引用");
        assertEquals(first.relativePath(), second.relativePath(), "同摘要对象应返回同一相对引用");
        assertArrayEquals(original, Files.readAllBytes(object), "复用不得覆盖既有对象字节");
        assertEquals(before, Files.getLastModifiedTime(object, LinkOption.NOFOLLOW_LINKS), "复用不得改变既有对象修改时间");
        assertCompleteResult(second, VALID_JAR, VALID_JAR_DIGEST);
    }

    @Test
    @DisplayName("已有错误摘要对象应失败闭锁且不覆盖损坏现场")
    void existingWrongDigestObjectFailsClosedWithoutOverwrite() throws IOException {
        Path object = sharedObjectPath(VALID_JAR_DIGEST);
        Files.createDirectories(object.getParent());
        byte[] corrupted = Arrays.copyOf(SECOND_JAR, SECOND_JAR.length - 1);
        Files.write(object, corrupted, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        FileTime before = Files.getLastModifiedTime(object, LinkOption.NOFOLLOW_LINKS);

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(request("bad-object", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                "已存在的错误摘要对象不得被覆盖或当作命中");

        assertTrue(
                CONFLICT_CODE.equals(error.code()) || DIGEST_CODE.equals(error.code()),
                "错误对象必须归类为冲突或摘要错误");
        assertTrue(error.fieldPath().contains("objects"), "错误对象诊断必须定位到对象路径");
        assertArrayEquals(corrupted, Files.readAllBytes(object), "错误对象现场必须保留");
        assertEquals(before, Files.getLastModifiedTime(object, LinkOption.NOFOLLOW_LINKS), "错误对象现场修改时间不得改变");
    }

    @Test
    @DisplayName("对象路径为目录时应失败闭锁而不删除目录")
    void existingObjectDirectoryFailsClosedWithoutDeletion() throws IOException {
        Path object = sharedObjectPath(VALID_JAR_DIGEST);
        Files.createDirectories(object);

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(request("object-directory", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR),
                "对象终点目录不得被当作普通文件或覆盖");

        assertTrue(
                CONFLICT_CODE.equals(error.code()) || PATH_CODE.equals(error.code()),
                "对象终点目录必须归类为冲突或路径错误");
        assertTrue(Files.isDirectory(object, LinkOption.NOFOLLOW_LINKS), "对象终点目录必须保留");
    }

    @Test
    @DisplayName("不同摘要构件必须保留为两个独立内容对象")
    void differentDigestsRemainSeparateObjects() throws IOException {
        ArtifactPublicationResult first = publish(request("different-first", "target", VALID_JAR_DIGEST, modeAuto()), VALID_JAR);
        ArtifactPublicationResult second = publish(request("different-second", "target", SECOND_JAR_DIGEST, modeAuto()), SECOND_JAR);

        assertEquals(ArtifactPublicationResult.StorageKind.SHARED, first.storageKind(), "第一份构件应返回共享对象");
        assertEquals(ArtifactPublicationResult.StorageKind.SHARED, second.storageKind(), "第二份构件应返回共享对象");
        assertNotEquals(first.relativePath(), second.relativePath(), "不同摘要不得合并到同一对象路径");
        assertCompleteResult(first, VALID_JAR, VALID_JAR_DIGEST);
        assertCompleteResult(second, SECOND_JAR, SECOND_JAR_DIGEST);
    }

    @Test
    @DisplayName("PRIVATE 模式应只写当前调用目标 outputs 私有副本并复验内容")
    void privateModePublishesCurrentInvocationOutputCopy() throws IOException {
        ArtifactPublicationResult result = publish(request("private-copy", "target-private", VALID_JAR_DIGEST, modePrivate()), VALID_JAR);

        assertEquals(ArtifactPublicationResult.StorageKind.PRIVATE, result.storageKind(), "PRIVATE 模式不得返回共享对象");
        assertTrue(slashPath(result.relativePath()).startsWith("invocations/private-copy/targets/target-private/outputs/"), "私有引用必须位于当前目标 outputs");
        assertFalse(slashPath(result.relativePath()).startsWith("objects/"), "私有引用不得伪装成共享对象");
        assertCompleteResult(result, VALID_JAR, VALID_JAR_DIGEST);
        assertTrue(Files.isRegularFile(resolveResult(result), LinkOption.NOFOLLOW_LINKS), "私有最终文件必须是普通文件");
    }

    @Test
    @DisplayName("PRIVATE 终点预置时应复用且不覆盖原字节")
    void privateModePreseededFinalIsReusedWithoutOverwrite() throws IOException {
        ArtifactPublicationRequest request = request("private-preseed", "target-private", VALID_JAR_DIGEST, modePrivate());
        Path staged = createClaimedStaging(request, VALID_JAR);
        Path outputs = targetRoot("private-preseed", "target-private").resolve("outputs");
        Files.createDirectories(outputs);
        Path finalPath = outputs.resolve("artifact-" + VALID_JAR_DIGEST + ".jar");
        Files.write(finalPath, VALID_JAR, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        byte[] original = Files.readAllBytes(finalPath);
        FileTime before = Files.getLastModifiedTime(finalPath, LinkOption.NOFOLLOW_LINKS);

        ArtifactPublicationResult result = publish(request, staged);

        assertEquals(ArtifactPublicationResult.StorageKind.PRIVATE, result.storageKind(), "预置私有终点应返回当前调用的私有引用");
        assertArrayEquals(original, Files.readAllBytes(finalPath), "预置私有终点的原字节不得被覆盖");
        assertEquals(before, Files.getLastModifiedTime(finalPath, LinkOption.NOFOLLOW_LINKS), "预置私有终点的修改时间不得改变");
        assertFalse(Files.exists(staged, LinkOption.NOFOLLOW_LINKS), "发布器接管的暂存别名在竞争复用后必须删除");
        assertCompleteResult(result, VALID_JAR, VALID_JAR_DIGEST);
    }

    @Test
    @DisplayName("共享发布成功后发布器接管的暂存别名必须删除")
    void sharedPublicationDeletesPublisherOwnedStagingAlias() throws IOException {
        ArtifactPublicationRequest request = request("staging-cleanup", "target", VALID_JAR_DIGEST, modeShared());
        Path staged = createClaimedStaging(request, VALID_JAR);

        ArtifactPublicationResult result = publish(request, staged);

        assertEquals(ArtifactPublicationResult.StorageKind.SHARED, result.storageKind(), "同一文件系统的显式共享模式应返回共享对象");
        assertFalse(Files.exists(staged, LinkOption.NOFOLLOW_LINKS), "发布器接管的暂存别名在共享发布后必须删除");
        assertCompleteResult(result, VALID_JAR, VALID_JAR_DIGEST);
    }

    @Test
    @DisplayName("暂存输入为目录或符号链接时应拒绝读取")
    void stagedDirectoryAndSymlinkAreRejected() throws IOException {
        assumeTrue(supportsSymlinks(), "当前文件系统不支持符号链接时跳过本例");
        ArtifactPublicationRequest request = request("staged-types", "target", VALID_JAR_DIGEST, modeAuto());
        Path work = targetRoot("staged-types", "target").resolve("work");
        Files.createDirectories(work);
        Path directory = work.resolve("directory.jar");
        Files.createDirectory(directory);
        ArtifactPublicationException directoryError = assertThrows(
                ArtifactPublicationException.class,
                () -> publish(request, directory),
                "目录不得作为暂存构件");
        assertArtifactError(directoryError, PATH_CODE, "stagedInput");

        Path outside = Files.createTempFile("allinmc-artifact-staged-link-", ".jar");
        try {
            Files.write(outside, VALID_JAR, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            Path link = work.resolve("link.jar");
            Files.createSymbolicLink(link, outside);
            ArtifactPublicationException linkError = assertThrows(
                    ArtifactPublicationException.class,
                    () -> publish(request, link),
                    "符号链接不得作为暂存构件");
            assertArtifactError(linkError, PATH_CODE, "stagedInput");
            assertArrayEquals(VALID_JAR, Files.readAllBytes(outside), "暂存符号链接拒绝不得修改外部文件");
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    @DisplayName("两个 JVM 同时完成暂存验证后竞争同一摘要不得覆盖且结果完整")
    void twoJvmCompetitionAfterValidatedStagingPublishesCompleteSharedOrPrivateResults() throws Exception {
        Path rendezvous = storageRoot.resolve("rendezvous");
        Files.createDirectories(rendezvous);
        String firstInvocation = "process-first";
        String secondInvocation = "process-second";
        Process first = startProcess(rendezvous, firstInvocation, "target", modeAuto().name());
        Process second = startProcess(rendezvous, secondInvocation, "target", modeAuto().name());
        try {
            awaitFiles(rendezvous, Set.of("validated-" + firstInvocation, "validated-" + secondInvocation));
            Files.writeString(rendezvous.resolve("release"), "release\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            awaitFiles(rendezvous, Set.of("result-" + firstInvocation, "result-" + secondInvocation));

            assertTrue(first.waitFor(EVENT_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "第一个 JVM 必须在结果写入后退出");
            assertTrue(second.waitFor(EVENT_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "第二个 JVM 必须在结果写入后退出");
            assertEquals(0, first.exitValue(), "第一个 JVM 不得以失败退出");
            assertEquals(0, second.exitValue(), "第二个 JVM 不得以失败退出");

            ProcessResult firstResult = readProcessResult(rendezvous.resolve("result-" + firstInvocation));
            ProcessResult secondResult = readProcessResult(rendezvous.resolve("result-" + secondInvocation));
            assertProcessResultComplete(firstResult, firstInvocation);
            assertProcessResultComplete(secondResult, secondInvocation);
            assertEquals(VALID_JAR_DIGEST, firstResult.digest(), "第一个 JVM 结果摘要必须正确");
            assertEquals(VALID_JAR_DIGEST, secondResult.digest(), "第二个 JVM 结果摘要必须正确");
            assertEquals(VALID_JAR.length, firstResult.length(), "第一个 JVM 结果长度必须正确");
            assertEquals(VALID_JAR.length, secondResult.length(), "第二个 JVM 结果长度必须正确");
            assertFalse(
                    Files.exists(targetRoot(firstInvocation, "target").resolve("work/process-first.jar"), LinkOption.NOFOLLOW_LINKS),
                    "第一个 JVM 的暂存别名必须删除");
            assertFalse(
                    Files.exists(targetRoot(secondInvocation, "target").resolve("work/process-second.jar"), LinkOption.NOFOLLOW_LINKS),
                    "第二个 JVM 的暂存别名必须删除");

            List<ProcessResult> results = List.of(firstResult, secondResult);
            long sharedCount = results.stream().filter(result -> "SHARED".equals(result.storageKind())).count();
            for (ProcessResult result : results) {
                Path artifact = storageRoot.resolve(result.relativePath()).normalize();
                assertTrue(artifact.startsWith(storageRoot.toAbsolutePath().normalize()), "结果路径不得越出显式存储根");
                assertTrue(Files.isRegularFile(artifact, LinkOption.NOFOLLOW_LINKS), "竞争结果必须是普通完整文件");
                assertArrayEquals(VALID_JAR, Files.readAllBytes(artifact), "竞争结果必须保留完整 JAR 字节");
                assertEquals(VALID_JAR_DIGEST, independentSha256(Files.readAllBytes(artifact)), "竞争结果必须通过独立摘要复验");
            }
            if (sharedCount == 2) {
                assertEquals(
                        1,
                        results.stream().map(ProcessResult::relativePath).distinct().count(),
                        "共享竞争最多只能产生一个摘要对象");
            } else if (sharedCount == 0) {
                assertEquals(
                        2,
                        results.stream().map(ProcessResult::relativePath).distinct().count(),
                        "明确私有降级时两个调用必须各自保留副本");
            } else {
                assertEquals("SHARED", results.stream().filter(result -> "SHARED".equals(result.storageKind())).findFirst().orElseThrow().storageKind(), "混合结果中的共享引用必须明确");
                assertEquals(2, results.stream().map(ProcessResult::relativePath).distinct().count(), "共享与私有混合结果不得互相覆盖");
            }
        } finally {
            first.destroyForcibly();
            second.destroyForcibly();
        }
    }

    private ArtifactPublicationResult publish(ArtifactPublicationRequest request, byte[] bytes) throws IOException {
        return new ArtifactPublisher().publish(request, bytes);
    }

    private ArtifactPublicationResult publish(ArtifactPublicationRequest request, Path stagedInput) throws IOException {
        return new ArtifactPublisher().publish(request, stagedInput);
    }

    private ArtifactPublicationRequest request(String invocationId, String targetToken, String expectedDigest,
            ArtifactPublicationRequest.Mode mode) {
        return request(storageRoot, invocationId, targetToken, expectedDigest, mode, newLimits(MAX_BYTES, MAX_ENTRIES, MAX_ENTRY_NAME_LENGTH));
    }

    private ArtifactPublicationRequest request(String invocationId, String targetToken, String expectedDigest,
            ArtifactPublicationRequest.Mode mode, ArtifactPublicationRequest.Limits limits) {
        return request(storageRoot, invocationId, targetToken, expectedDigest, mode, limits);
    }

    private ArtifactPublicationRequest request(Path root, String invocationId, String targetToken, String expectedDigest,
            ArtifactPublicationRequest.Mode mode) {
        return request(root, invocationId, targetToken, expectedDigest, mode, newLimits(MAX_BYTES, MAX_ENTRIES, MAX_ENTRY_NAME_LENGTH));
    }

    private ArtifactPublicationRequest request(Path root, String invocationId, String targetToken, String expectedDigest,
            ArtifactPublicationRequest.Mode mode, ArtifactPublicationRequest.Limits limits) {
        return new ArtifactPublicationRequest(root, invocationId, targetToken, expectedDigest, mode, limits);
    }

    private static ArtifactPublicationRequest.Mode modeAuto() {
        return ArtifactPublicationRequest.Mode.AUTO;
    }

    private static ArtifactPublicationRequest.Mode modeShared() {
        return ArtifactPublicationRequest.Mode.SHARED;
    }

    private static ArtifactPublicationRequest.Mode modePrivate() {
        return ArtifactPublicationRequest.Mode.PRIVATE;
    }

    private static ArtifactPublicationRequest.Limits newLimits(long maxBytes, int maxEntries, int maxEntryNameLength) {
        return new ArtifactPublicationRequest.Limits(maxBytes, maxEntries, maxEntryNameLength);
    }

    private Path invocationRoot(String invocationId) {
        return storageRoot.resolve("invocations").resolve(invocationId);
    }

    private Path targetRoot(String invocationId, String targetToken) {
        return invocationRoot(invocationId).resolve("targets").resolve(targetToken);
    }

    private Path sharedObjectPath(String digest) {
        return storageRoot.resolve("objects/sha256").resolve(digest.substring(0, 2)).resolve(digest + ".jar");
    }

    private Path createClaimedStaging(ArtifactPublicationRequest request, byte[] bytes) throws IOException {
        Path invocation = invocationRoot(request.invocationId());
        Files.createDirectories(invocation);
        Files.writeString(
                invocation.resolve(OWNER_MARKER_NAME),
                OWNER_MARKER_PREFIX + request.invocationId() + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
        Path target = targetRoot(request.invocationId(), request.targetToken());
        Path work = target.resolve("work");
        Files.createDirectories(work);
        Path staged = work.resolve("staged.jar");
        Files.write(staged, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return staged;
    }

    private Path resolveResult(ArtifactPublicationResult result) {
        Path relative = Path.of(result.relativePath()).normalize();
        assertFalse(relative.isAbsolute(), "结果引用必须是相对路径");
        assertFalse(relative.startsWith(".."), "结果引用不得目录外逃逸");
        return storageRoot.resolve(relative).normalize();
    }

    private void assertCompleteResult(ArtifactPublicationResult result, byte[] expectedBytes, String expectedDigest) throws IOException {
        assertEquals(expectedBytes.length, result.length(), "结果长度必须经过复验");
        assertEquals(expectedDigest, result.artifactDigest(), "结果摘要必须经过复验");
        Path artifact = resolveResult(result);
        assertTrue(Files.isRegularFile(artifact, LinkOption.NOFOLLOW_LINKS), "结果路径必须是普通文件");
        byte[] actual = Files.readAllBytes(artifact);
        assertArrayEquals(expectedBytes, actual, "结果文件必须保留完整构件字节");
        assertEquals(expectedDigest, independentSha256(actual), "结果文件必须通过独立 SHA-256 复验");
    }

    private void assertArtifactError(ArtifactPublicationException error, String code, String fieldFragment) {
        assertEquals(code, error.code(), "错误分类必须稳定");
        assertTrue(error.fieldPath().contains(fieldFragment), "错误字段必须定位到逻辑路径：" + fieldFragment);
    }

    private void assertNoPublishedObject(String digest, String message) {
        assertFalse(Files.exists(sharedObjectPath(digest), LinkOption.NOFOLLOW_LINKS), message);
    }

    private static String independentSha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("运行时必须提供 SHA-256", exception);
        }
    }

    private static boolean isReadableZip(byte[] bytes) throws IOException {
        Path file = Files.createTempFile("allinmc-artifact-fixture-", ".jar");
        try {
            Files.write(file, bytes, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(file.toFile())) {
                return zip.size() > 0 && zip.getEntry("META-INF/MANIFEST.MF") != null;
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static byte[] oversizedJar() throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            ZipEntry entry = new ZipEntry("payload.bin");
            entry.setTime(0L);
            zip.putNextEntry(entry);
            zip.write(new byte[512]);
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static boolean supportsSymlinks() {
        try {
            Path parent = Files.createTempDirectory("allinmc-artifact-link-test-");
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

    private Process startProcess(Path rendezvous, String invocationId, String targetToken, String mode) throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // 每个调用（fork 子进程）的 stderr 落到独立文件，崩溃时可查文件诊断，避免并发写同一文件与污染 CI 日志
        Path stderr = rendezvous.resolve("stderr-" + invocationId + ".log");
        return new ProcessBuilder(
                        java,
                        "-cp",
                        System.getProperty("java.class.path"),
                        ArtifactPublisherProcessHelper.class.getName(),
                        storageRoot.toString(),
                        invocationId,
                        targetToken,
                        rendezvous.toString(),
                        mode,
                        VALID_JAR_DIGEST)
                .redirectError(stderr.toFile())
                .start();
    }

    private static void awaitFiles(Path directory, Set<String> expectedNames) throws IOException, InterruptedException {
        Set<String> remaining = new HashSet<>(expectedNames);
        try (WatchService watcher = FileSystems.getDefault().newWatchService()) {
            directory.register(watcher, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
            try (Stream<Path> existing = Files.list(directory)) {
                existing.map(path -> path.getFileName().toString()).forEach(remaining::remove);
            }
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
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
                    if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                        continue;
                    }
                    Path changed = (Path) event.context();
                    remaining.remove(changed.getFileName().toString());
                }
                assertTrue(key.reset(), "文件事件监听器必须保持有效");
            }
        }
    }

    private ProcessResult readProcessResult(Path resultFile) throws IOException {
        String[] fields = Files.readString(resultFile, StandardCharsets.UTF_8).trim().split("\\|", -1);
        assertEquals(4, fields.length, "进程结果必须包含存储范围、相对路径、长度和摘要");
        return new ProcessResult(fields[0], fields[1], Long.parseLong(fields[2]), fields[3]);
    }

    private void assertProcessResultComplete(ProcessResult result, String invocationId) {
        assertTrue("SHARED".equals(result.storageKind()) || "PRIVATE".equals(result.storageKind()), "进程结果必须明确存储范围");
        if ("PRIVATE".equals(result.storageKind())) {
            assertTrue(
                    slashPath(result.relativePath()).startsWith("invocations/" + invocationId + "/targets/target/outputs/"),
                    "私有竞争结果必须属于当前调用目标");
        } else {
            assertTrue(slashPath(result.relativePath()).startsWith("objects/sha256/"), "共享竞争结果必须位于摘要对象目录");
        }
    }

    private static String slashPath(String path) {
        return path.replace('\\', '/');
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

    private record ProcessResult(String storageKind, String relativePath, long length, String digest) {
    }
}
