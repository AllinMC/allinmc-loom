package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileStore;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 发布期"权限/空间/未知 I/O"故障分类的模拟注入测试。通过向 {@link ArtifactPublisher}
 * 注入会抛特定 {@link IOException} 的 {@link ArtifactPublicationFileOps}，在不制造真实
 * 权限/满盘故障的前提下验证：(1) 故障被归一到正确稳定错误码；(2) 不静默降级为私有副本
 * 或伪装成不支持共享；(3) 不留下半成品对象。所有注入均为纯软件模拟、平台无关，三平台
 * 可跑。覆盖共享发布与私有发布两条路径的关键 I/O 点（createLink/copy/createTempFile/
 * getFileStore/probe），但不覆盖构件校验链——后者属 FORMAT/DIGEST 范畴，不在本注入边界。
 */
@DisplayName("发布期 I/O 故障分类的模拟注入")
class ArtifactPublicationFaultInjectionTest {
    private static final String VALID_JAR_BASE64 =
            "UEsDBBQAAAAAAAAAIQCyfwLuGQAAABkAAAAUAAAATUVUQS1JTkYvTUFOSUZFU1QuTUZNYW5pZmVzdC1WZXJzaW9uOiAxLjANCg0KUEsBAhQAFAAAAAAAAAAhALJ/Au4ZAAAAGQAAABQAAAAAAAAAAAAAAIABAAAAAE1FVEEtSU5GL01BTklGRVNULk1GUEsFBgAAAAABAAEAQgAAAEsAAAAAAA==";
    private static final byte[] VALID_JAR = Base64.getDecoder().decode(VALID_JAR_BASE64);
    private static final String VALID_JAR_DIGEST = "893b9d9c907c53e9da0423d955e1a20294a1c4ac1431331836397a7efee45da3";
    private static final String OWNER_MARKER_NAME = "owner.marker";
    private static final String OWNER_MARKER_PREFIX = "allinmc-loom-artifact-v1\n";
    private static final String PERMISSION = ArtifactPublicationException.PUBLISH_PERMISSION_CODE;
    private static final String SPACE = ArtifactPublicationException.PUBLISH_SPACE_CODE;
    private static final String UNKNOWN = ArtifactPublicationException.PUBLISH_UNKNOWN_CODE;
    private static final String SHARED_UNSUPPORTED = ArtifactPublicationException.SHARED_UNSUPPORTED_CODE;
    private static final long MAX_BYTES = 1_048_576L;
    private static final int MAX_ENTRIES = 32;
    private static final int MAX_ENTRY_NAME_LENGTH = 256;

    @TempDir
    Path storageRoot;

    // ===== 共享发布路径注入 =====

    @Test
    @DisplayName("共享 createLink 注入 AccessDenied → PERMISSION，不降级、不留对象、暂存保留")
    void sharedCreateLinkAccessDeniedClassifiesAsPermissionWithoutFallback() throws IOException {
        ArtifactPublicationRequest request = sharedRequest("shared-link-denied");
        Path staged = createClaimedStaging(request, VALID_JAR);
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.CREATE_LINK, sharedObjectTarget(),
                new AccessDeniedException(sharedObjectPath(VALID_JAR_DIGEST).toString()));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged),
                "共享硬链接权限失败必须抛出 ArtifactPublicationException");

        assertEquals(PERMISSION, error.code(), "共享硬链接权限失败必须归为 PERMISSION");
        assertNotEquals(SHARED_UNSUPPORTED, error.code(), "权限故障绝不得伪装成不支持共享");
        // 命中点验证：message 必须是对象链接失败（而非探针或文件系统识别），证明注入
        // 确实落在共享对象 createLink 这一预期 I/O 点，而非更早的前置失败碰巧正确。
        assertEquals("无法创建共享对象", error.getMessage(), "故障必须命中共享对象 createLink 而非探针或能力识别");
        assertEquals("objects", error.fieldPath(), "对象链接失败必须定位到 objects 字段");
        assertNoSharedObject("权限失败不得留下共享对象");
        assertNoPrivateOutput(request, "权限失败不得静默降级出私有副本");
    }

    @Test
    @DisplayName("共享 createLink 注入 no space FileSystemException → SPACE")
    void sharedCreateLinkNoSpaceClassifiesAsSpace() throws IOException {
        ArtifactPublicationRequest request = sharedRequest("shared-link-nospace");
        Path staged = createClaimedStaging(request, VALID_JAR);
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.CREATE_LINK, sharedObjectTarget(),
                new FileSystemException(sharedObjectPath(VALID_JAR_DIGEST).toString(), null, "No space left on device"));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged));

        assertEquals(SPACE, error.code(), "共享硬链接空间耗尽必须归为 SPACE");
        assertNotEquals(SHARED_UNSUPPORTED, error.code(), "空间故障绝不得伪装成不支持共享");
        assertNoSharedObject("空间失败不得留下共享对象");
        assertNoPrivateOutput(request, "空间失败不得静默降级出私有副本");
    }

    @Test
    @DisplayName("共享 createLink 注入普通 IOException → UNKNOWN")
    void sharedCreateLinkPlainIoClassifiesAsUnknown() throws IOException {
        ArtifactPublicationRequest request = sharedRequest("shared-link-ioerr");
        Path staged = createClaimedStaging(request, VALID_JAR);
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.CREATE_LINK, sharedObjectTarget(),
                new IOException("设备 I/O 错误"));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged));

        assertEquals(UNKNOWN, error.code(), "共享硬链接未知 I/O 必须归为 UNKNOWN");
        assertNoSharedObject("未知 I/O 失败不得留下共享对象");
        assertNoPrivateOutput(request, "未知 I/O 失败不得静默降级出私有副本");
    }

    @Test
    @DisplayName("getFileStore 注入 AccessDenied → PERMISSION，发生在能力探测阶段")
    void getFileStoreAccessDeniedClassifiesAsPermission() throws IOException {
        ArtifactPublicationRequest request = sharedRequest("filestore-denied");
        Path staged = createClaimedStaging(request, VALID_JAR);
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.GET_FILE_STORE, anyPath(),
                new AccessDeniedException(staged.toString()));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged));

        assertEquals(PERMISSION, error.code(), "文件系统识别权限失败必须归为 PERMISSION");
        assertEquals("无法检查共享对象文件系统", error.getMessage(), "故障必须命中 getFileStore 文件系统识别点");
        assertNoSharedObject("权限失败不得留下共享对象");
    }

    @Test
    @DisplayName("探针 createTempFile 注入 no space → SPACE，探针阶段故障同样明确分类")
    void probeCreateTempFileNoSpaceClassifiesAsSpace() throws IOException {
        ArtifactPublicationRequest request = sharedRequest("probe-tempfile-nospace");
        Path staged = createClaimedStaging(request, VALID_JAR);
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.CREATE_TEMP_FILE, anyPath(),
                new FileSystemException(storageRoot.resolve("objects").toString(), null, "No space left on device"));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged));

        assertEquals(SPACE, error.code(), "探针临时文件空间耗尽必须归为 SPACE");
        assertEquals("共享能力探针失败", error.getMessage(), "故障必须命中探针 createTempFile 阶段");
        assertNoSharedObject("探针空间失败不得留下共享对象");
    }

    @Test
    @DisplayName("SHARED_UNSUPPORTED 不受注入污染：UnsupportedOperationException 仍归能力不支持而非 I/O")
    void unsupportedOperationStillClassifiesAsSharedUnsupportedNotIo() throws IOException {
        ArtifactPublicationRequest request = sharedRequest("shared-unsupported-clean");
        Path staged = createClaimedStaging(request, VALID_JAR);
        // 注入"硬链接不支持"——这是能力故障而非 I/O 故障，必须保持 SHARED_UNSUPPORTED，
        // 绝不被细分逻辑错误地归入 PERMISSION/SPACE/UNKNOWN。SHARED 模式下应直接抛该码。
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.CREATE_LINK, sharedObjectTarget(),
                new UnsupportedOperationException("硬链接不可用"));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged));

        assertEquals(SHARED_UNSUPPORTED, error.code(), "硬链接不支持必须保持 SHARED_UNSUPPORTED，不串味为 I/O 故障");
        assertNoSharedObject("不支持共享不得留下共享对象");
    }

    // ===== 私有发布路径注入 =====

    @Test
    @DisplayName("私有 copyFile 注入 AccessDenied → PERMISSION，无最终文件、无半成品")
    void privateCopyAccessDeniedClassifiesAsPermission() throws IOException {
        ArtifactPublicationRequest request = privateRequest("private-copy-denied");
        Path staged = createClaimedStaging(request, VALID_JAR);
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.COPY_FILE, anyPath(),
                new AccessDeniedException(staged.toString()));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged));

        assertEquals(PERMISSION, error.code(), "私有拷贝权限失败必须归为 PERMISSION");
        // copyFile 抛出的 IOException 由外层 catch 归一，故 message 是整体私有发布失败，
        // fieldPath 定位到目标 outputs，证明故障确实发生在拷贝阶段而非更早的暂存校验。
        assertEquals("无法发布私有构件", error.getMessage(), "拷贝权限失败必须命中私有发布外层归一点");
        assertNoPrivateOutput(request, "私有拷贝权限失败不得留下最终文件");
    }

    @Test
    @DisplayName("私有 createLink 注入 no space → SPACE，终点不出现半成品")
    void privateCreateLinkNoSpaceClassifiesAsSpace() throws IOException {
        ArtifactPublicationRequest request = privateRequest("private-link-nospace");
        Path staged = createClaimedStaging(request, VALID_JAR);
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.CREATE_LINK, privateFinalTarget(),
                new FileSystemException("artifact-" + VALID_JAR_DIGEST + ".jar", null, "There is not enough space on the disk"));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged));

        assertEquals(SPACE, error.code(), "私有硬链接空间耗尽必须归为 SPACE");
        assertEquals("无法以不覆盖语义发布私有构件", error.getMessage(), "故障必须命中私有最终 createLink 的内层归一点");
        assertNoPrivateOutput(request, "私有空间失败不得留下最终文件");
    }

    @Test
    @DisplayName("私有 createTempFile 注入普通 IOException → UNKNOWN")
    void privateCreateTempFilePlainIoClassifiesAsUnknown() throws IOException {
        ArtifactPublicationRequest request = privateRequest("private-tempfile-ioerr");
        Path staged = createClaimedStaging(request, VALID_JAR);
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.CREATE_TEMP_FILE, anyPath(),
                new IOException("磁盘错误"));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged));

        assertEquals(UNKNOWN, error.code(), "私有临时文件未知 I/O 必须归为 UNKNOWN");
        assertNoPrivateOutput(request, "私有未知 I/O 失败不得留下最终文件");
    }

    // ===== AUTO 模式不降级验证 =====

    @Test
    @DisplayName("AUTO 模式共享权限故障必须直接失败、绝不降级出私有副本")
    void autoModeSharedPermissionFailureDoesNotFallBackToPrivate() throws IOException {
        // 验收标准核心：AUTO（共享优先、私有降级）模式下，权限/空间/未知 I/O 属于
        // "明确失败"而非"共享不支持"，必须直接以对应错误码抛出，绝不能触发私有降级路径
        // 产生私有副本。只有 SHARED_UNSUPPORTED 才允许降级，而权限故障不是该码。
        ArtifactPublicationRequest request = autoRequest("auto-permission-nofallback");
        Path staged = createClaimedStaging(request, VALID_JAR);
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.CREATE_LINK, sharedObjectTarget(),
                new AccessDeniedException(sharedObjectPath(VALID_JAR_DIGEST).toString()));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged),
                "AUTO 模式共享权限故障必须直接失败");

        assertEquals(PERMISSION, error.code(), "AUTO 模式共享权限故障必须归为 PERMISSION");
        assertNotEquals(SHARED_UNSUPPORTED, error.code(), "权限故障不得伪装成不支持共享");
        assertNoSharedObject("权限失败不得留下共享对象");
        assertNoPrivateOutput(request, "AUTO 模式权限故障绝不得降级出私有副本");
    }

    @Test
    @DisplayName("AUTO 模式共享空间故障必须直接失败、绝不降级出私有副本")
    void autoModeSharedSpaceFailureDoesNotFallBackToPrivate() throws IOException {
        ArtifactPublicationRequest request = autoRequest("auto-space-nofallback");
        Path staged = createClaimedStaging(request, VALID_JAR);
        ArtifactPublicationFileOps ops = faultOn(OpsPoint.CREATE_LINK, sharedObjectTarget(),
                new FileSystemException(sharedObjectPath(VALID_JAR_DIGEST).toString(), null, "No space left on device"));

        ArtifactPublicationException error = assertThrows(
                ArtifactPublicationException.class,
                () -> new ArtifactPublisher(ops).publish(request, staged),
                "AUTO 模式共享空间故障必须直接失败");

        assertEquals(SPACE, error.code(), "AUTO 模式共享空间故障必须归为 SPACE");
        assertNoSharedObject("空间失败不得留下共享对象");
        assertNoPrivateOutput(request, "AUTO 模式空间故障绝不得降级出私有副本");
    }

    // ===== 生产等价性佐证 =====

    @Test
    @DisplayName("未注入的系统 ops 共享发布仍成功且字节完整，证明抽象零行为变化")
    void systemOpsSharedPublishStillSucceedsWithIntactBytes() throws IOException {
        ArtifactPublicationRequest request = sharedRequest("system-ops-shared");
        Path staged = createClaimedStaging(request, VALID_JAR);

        // 显式使用 system() ops（与默认构造等价）验证生产路径不受抽象影响。
        ArtifactPublicationResult result = new ArtifactPublisher(ArtifactPublicationFileOps.system())
                .publish(request, staged);

        assertEquals(ArtifactPublicationResult.StorageKind.SHARED, result.storageKind(), "系统 ops 下共享发布必须成功");
        assertEquals(VALID_JAR_DIGEST, result.artifactDigest(), "系统 ops 下摘要必须正确");
        Path object = storageRoot.resolve(result.relativePath()).normalize();
        assertTrue(Files.isRegularFile(object, LinkOption.NOFOLLOW_LINKS), "系统 ops 下对象必须是普通文件");
        assertArrayEquals(VALID_JAR, Files.readAllBytes(object), "系统 ops 下对象字节必须完整");
        assertEquals(VALID_JAR_DIGEST, independentSha256(Files.readAllBytes(object)), "系统 ops 下对象必须通过独立摘要复验");
    }

    @Test
    @DisplayName("未注入的系统 ops 私有发布仍成功且字节完整")
    void systemOpsPrivatePublishStillSucceedsWithIntactBytes() throws IOException {
        ArtifactPublicationRequest request = privateRequest("system-ops-private");
        Path staged = createClaimedStaging(request, VALID_JAR);

        ArtifactPublicationResult result = new ArtifactPublisher(ArtifactPublicationFileOps.system())
                .publish(request, staged);

        assertEquals(ArtifactPublicationResult.StorageKind.PRIVATE, result.storageKind(), "系统 ops 下私有发布必须成功");
        Path artifact = storageRoot.resolve(result.relativePath()).normalize();
        assertTrue(Files.isRegularFile(artifact, LinkOption.NOFOLLOW_LINKS), "系统 ops 下私有文件必须是普通文件");
        assertArrayEquals(VALID_JAR, Files.readAllBytes(artifact), "系统 ops 下私有字节必须完整");
    }

    // ===== 测试基础设施 =====

    /** 注入点枚举：标识 {@link ArtifactPublicationFileOps} 的哪个方法应被注入故障。 */
    private enum OpsPoint {
        CREATE_LINK,
        CREATE_TEMP_FILE,
        COPY_FILE,
        GET_FILE_STORE
    }

    /**
     * 构造一个包装系统 ops 的故障注入 ops：在 {@code point} 对应的操作上、且操作目标
     * 路径满足 {@code targetFilter} 时抛出 {@code fault}；其余操作与路径纯委托
     * {@link Files}（与生产等价）。路径过滤用于精确区分同一方法的不同调用实例——例如
     * 共享路径上探针 createLink（目标名含 {@code .allinmc-link-probe-}）与真正的对象
     * createLink（目标名以 {@code <digest>.jar} 结尾）需要分别命中。
     */
    private static ArtifactPublicationFileOps faultOn(
            OpsPoint point, java.util.function.Predicate<Path> targetFilter, IOException fault) {
        return new FaultyFileOps(point, targetFilter, fault);
    }

    /** 注入能力故障（如硬链接不支持）的便捷重载，故障为运行时异常。 */
    private static ArtifactPublicationFileOps faultOn(
            OpsPoint point, java.util.function.Predicate<Path> targetFilter, RuntimeException fault) {
        return new FaultyFileOps(point, targetFilter, fault);
    }

    /** 匹配任意路径的便捷过滤器。 */
    private static java.util.function.Predicate<Path> anyPath() {
        return path -> true;
    }

    /** 仅匹配共享对象终点（文件名以 {@code <digest>.jar} 结尾），排除探针。 */
    private static java.util.function.Predicate<Path> sharedObjectTarget() {
        return path -> {
            Path fileName = path.getFileName();
            return fileName != null && fileName.toString().endsWith(".jar")
                    && !fileName.toString().startsWith(".allinmc-link-probe-")
                    && !fileName.toString().startsWith("artifact-");
        };
    }

    /** 仅匹配探针目标（文件名以 {@code .allinmc-link-probe-} 开头）。 */
    private static java.util.function.Predicate<Path> probeTarget() {
        return path -> {
            Path fileName = path.getFileName();
            return fileName != null && fileName.toString().startsWith(".allinmc-link-probe-");
        };
    }

    /** 仅匹配私有最终文件（文件名以 {@code artifact-} 开头）。 */
    private static java.util.function.Predicate<Path> privateFinalTarget() {
        return path -> {
            Path fileName = path.getFileName();
            return fileName != null && fileName.toString().startsWith("artifact-");
        };
    }

    /**
     * 委托型故障注入 ops。无共享可变状态：实例不可变，注入点、过滤器与故障在构造时
     * 固定；每次发布调用使用独立实例，不存在跨调用/跨线程共享可变状态，也不引入任何锁。
     */
    private static final class FaultyFileOps implements ArtifactPublicationFileOps {
        private final OpsPoint point;
        private final java.util.function.Predicate<Path> targetFilter;
        private final Throwable fault;
        private final ArtifactPublicationFileOps delegate = ArtifactPublicationFileOps.system();

        private FaultyFileOps(OpsPoint point, java.util.function.Predicate<Path> targetFilter, Throwable fault) {
            this.point = point;
            this.targetFilter = targetFilter;
            this.fault = fault;
        }

        /**
         * 在命中的注入点且路径匹配时抛出故障。{@code relevantPath} 取该操作最具诊断意义
         * 的目标：createLink 取链接终点，createTempFile 取所在目录，copyFile 取写入目标，
         * getFileStore 取被识别路径。{@link IOException} 子类经 {@code throws IOException}
         * 抛出；{@link UnsupportedOperationException} 等运行时异常属未检查异常，可直接
         * 抛出而无需声明，用于模拟"硬链接不支持"这类能力故障。生产 ops 永远走系统语义，
         * 只有测试注入才产生这些故障路径。
         */
        private void maybeThrow(OpsPoint hit, Path relevantPath) throws IOException {
            if (point == hit && targetFilter.test(relevantPath)) {
                if (fault instanceof IOException ioException) {
                    throw ioException;
                }
                if (fault instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new IllegalStateException("测试注入故障必须是 IOException 或 RuntimeException", fault);
            }
        }

        @Override
        public void createLink(Path link, Path existing) throws IOException {
            maybeThrow(OpsPoint.CREATE_LINK, link);
            delegate.createLink(link, existing);
        }

        @Override
        public Path createTempFile(Path directory, String prefix, String suffix) throws IOException {
            maybeThrow(OpsPoint.CREATE_TEMP_FILE, directory);
            return delegate.createTempFile(directory, prefix, suffix);
        }

        @Override
        public void copyFile(Path source, Path destination) throws IOException {
            maybeThrow(OpsPoint.COPY_FILE, destination);
            delegate.copyFile(source, destination);
        }

        @Override
        public FileStore getFileStore(Path path) throws IOException {
            maybeThrow(OpsPoint.GET_FILE_STORE, path);
            return delegate.getFileStore(path);
        }

        @Override
        public void deleteIfExists(Path path) throws IOException {
            // 删除路径不在注入范围：deleteIfExists 始终以系统语义执行，避免清理注入干扰
            // 对"无半成品/无降级"的判定。
            delegate.deleteIfExists(path);
        }
    }

    private ArtifactPublicationRequest sharedRequest(String invocationId) {
        return new ArtifactPublicationRequest(
                storageRoot, invocationId, "target", VALID_JAR_DIGEST,
                ArtifactPublicationRequest.Mode.SHARED, limits());
    }

    private ArtifactPublicationRequest privateRequest(String invocationId) {
        return new ArtifactPublicationRequest(
                storageRoot, invocationId, "target", VALID_JAR_DIGEST,
                ArtifactPublicationRequest.Mode.PRIVATE, limits());
    }

    private ArtifactPublicationRequest autoRequest(String invocationId) {
        return new ArtifactPublicationRequest(
                storageRoot, invocationId, "target", VALID_JAR_DIGEST,
                ArtifactPublicationRequest.Mode.AUTO, limits());
    }

    private static ArtifactPublicationRequest.Limits limits() {
        return new ArtifactPublicationRequest.Limits(MAX_BYTES, MAX_ENTRIES, MAX_ENTRY_NAME_LENGTH);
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

    private void assertNoSharedObject(String message) {
        assertFalse(Files.exists(sharedObjectPath(VALID_JAR_DIGEST), LinkOption.NOFOLLOW_LINKS), message);
    }

    private void assertNoPrivateOutput(ArtifactPublicationRequest request, String message) throws IOException {
        Path outputs = targetRoot(request.invocationId(), request.targetToken()).resolve("outputs");
        if (!Files.isDirectory(outputs, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Path finalPath = outputs.resolve("artifact-" + VALID_JAR_DIGEST + ".jar");
        assertFalse(Files.exists(finalPath, LinkOption.NOFOLLOW_LINKS), message);
    }

    private static String independentSha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("运行时必须提供 SHA-256", exception);
        }
    }
}
