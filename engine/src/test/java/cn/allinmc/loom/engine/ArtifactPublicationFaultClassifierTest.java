package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link ArtifactPublicationFaultClassifier} 的纯值分类单元测试。只验证异常类型/边界到
 * 稳定错误码的映射，不触碰任何文件系统，三平台均可运行。
 */
@DisplayName("发布期 I/O 故障纯值分类器")
class ArtifactPublicationFaultClassifierTest {
    private static final String PERMISSION = ArtifactPublicationException.PUBLISH_PERMISSION_CODE;
    private static final String SPACE = ArtifactPublicationException.PUBLISH_SPACE_CODE;
    private static final String UNKNOWN = ArtifactPublicationException.PUBLISH_UNKNOWN_CODE;

    @Test
    @DisplayName("AccessDeniedException 与 SecurityException 归为权限错误")
    void accessDeniedAndSecurityClassifyAsPermission() {
        assertEquals(PERMISSION, ArtifactPublicationFaultClassifier.classify(
                new AccessDeniedException("/objects/sha256/ab/x.jar")));
        assertEquals(PERMISSION, ArtifactPublicationFaultClassifier.classify(
                new SecurityException("拒绝访问")));
    }

    @Test
    @DisplayName("权限异常被包装进外层 IOException 或 UncheckedIOException 时仍沿 cause 链识别")
    void wrappedPermissionCauseIsStillClassifiedAsPermission() {
        IOException wrapped = new IOException("创建硬链接失败", new AccessDeniedException("/objects/x.jar"));
        assertEquals(PERMISSION, ArtifactPublicationFaultClassifier.classify(wrapped));

        UncheckedIOException uncheckedWrapped = new UncheckedIOException(
                "读取失败", new IOException("中层", new SecurityException("安全管理器拒绝")));
        assertEquals(PERMISSION, ArtifactPublicationFaultClassifier.classify(uncheckedWrapped));
    }

    @Test
    @DisplayName("POSIX 与 Windows 空间耗尽特征归为空间错误，大小写不敏感")
    void spaceExhaustionReasonsClassifyAsSpace() {
        assertEquals(SPACE, ArtifactPublicationFaultClassifier.classify(
                new FileSystemException("/objects/x.jar", null, "No space left on device")));
        assertEquals(SPACE, ArtifactPublicationFaultClassifier.classify(
                new FileSystemException("C:\\objects\\x.jar", null, "There is not enough space on the disk")));
        assertEquals(SPACE, ArtifactPublicationFaultClassifier.classify(
                new FileSystemException("/objects/x.jar", null, "Disk quota exceeded")));
        // 大小写不敏感：reason 全小写也应命中。
        assertEquals(SPACE, ArtifactPublicationFaultClassifier.classify(
                new FileSystemException("/objects/x.jar", null, "no space left on device")));
    }

    @Test
    @DisplayName("FileSystemException 的 message 携带空间特征时仍归为空间错误")
    void spaceFeatureInMessageClassifiesAsSpace() {
        // FileSystemException.getMessage() 会把 file/reason 组合进 message，因此即便只匹配
        // message 路径，含空间 reason 的实例也必然命中；此处验证 message 匹配分支本身有效。
        FileSystemException exception = new FileSystemException("/objects/x.jar", null, "No space left on device");
        // 前提 sanity：组合后的 message 确实包含空间特征。
        org.junit.jupiter.api.Assertions.assertTrue(
                exception.getMessage().toLowerCase(java.util.Locale.ROOT).contains("no space"),
                "FileSystemException 组合 message 应包含空间特征");
        assertEquals(SPACE, ArtifactPublicationFaultClassifier.classify(exception));
    }

    @Test
    @DisplayName("非 FileSystemException 的普通 IOException 即便含 space 字样也归未知")
    void plainIoWithSpaceTextIsNotClassifiedAsSpace() {
        // 空间分类的闸门是 instanceof FileSystemException；普通 IOException 即便 message 含
        // space 字样，因不满足类型闸门而归未知，避免对非文件系统空间语义过度推断。
        IOException notFileSystemException = new IOException("No space left on device");
        assertEquals(UNKNOWN, ArtifactPublicationFaultClassifier.classify(notFileSystemException));
    }

    @Test
    @DisplayName("权限优先于空间：cause 链同时含权限与空间特征时归权限")
    void permissionTakesPrecedenceOverSpace() {
        // AccessDeniedException 本身是 FileSystemException 子类；当 cause 链中存在权限异常，
        // 即便某层 message 含空间特征，也必须优先归权限，因为权限不足时的底层文本可能偶然
        // 含空格相关词，而权限才是更明确、更可操作的故障类别。
        IOException combined = new IOException(
                "外层",
                new AccessDeniedException("/objects/x.jar", null, "No space left on device"));
        assertEquals(PERMISSION, ArtifactPublicationFaultClassifier.classify(combined));
        // 对照：无权限 cause、纯空间特征的 FileSystemException 仍归空间。
        assertEquals(SPACE, ArtifactPublicationFaultClassifier.classify(
                new FileSystemException("/objects/x.jar", null, "No space left on device")));
    }

    @Test
    @DisplayName("普通 IOException、NoSuchFileException 与 UncheckedIOException 归为未知 I/O")
    void plainIoAndUncategorizedClassifyAsUnknown() {
        assertEquals(UNKNOWN, ArtifactPublicationFaultClassifier.classify(
                new IOException("设备 I/O 错误")));
        assertEquals(UNKNOWN, ArtifactPublicationFaultClassifier.classify(
                new NoSuchFileException("/objects/x.jar")));
        assertEquals(UNKNOWN, ArtifactPublicationFaultClassifier.classify(
                new UncheckedIOException("读取失败", new IOException("链路复位"))));
        // 不含空间特征的 FileSystemException 也归未知。
        assertEquals(UNKNOWN, ArtifactPublicationFaultClassifier.classify(
                new FileSystemException("/objects/x.jar", null, "Not a directory")));
    }

    @Test
    @DisplayName("非 I/O 家族的任意 Throwable 不崩溃且归未知（防御性兜底）")
    void nonIoThrowableDoesNotCrashAndFallsToUnknown() {
        // 分类器只在 I/O 失败点被调用；即便被误传入非 I/O 异常，也不得抛出次生异常，
        // 归一为未知 I/O 以保留故障信号，同时不产生误报的具体子类。
        assertEquals(UNKNOWN, ArtifactPublicationFaultClassifier.classify(
                new IllegalStateException("非 I/O 异常")));
    }

    @Test
    @DisplayName("cause 链为 null 终止时不会越界或死循环")
    void nullCauseChainTerminatesCleanly() {
        IOException leaf = new IOException("叶子");
        assertEquals(UNKNOWN, ArtifactPublicationFaultClassifier.classify(leaf));
        // 自引用构造不可能通过正常 API 产生，但 cause 链遍历以 null 终止即可，无需特殊处理。
        assertEquals(UNKNOWN, ArtifactPublicationFaultClassifier.classify(new IOException("无 cause", (Throwable) null)));
    }

    @Test
    @DisplayName("分类结果不依赖文件系统与平台路径分隔符")
    void classificationIsPlatformIndependent() {
        // 用正斜杠与反斜杠路径构造同一空间故障，结果必须一致，证明不依赖平台路径格式。
        assertEquals(SPACE, ArtifactPublicationFaultClassifier.classify(
                new FileSystemException("a/b/c.jar", null, "No space left on device")));
        assertEquals(SPACE, ArtifactPublicationFaultClassifier.classify(
                new FileSystemException("a\\b\\c.jar", null, "No space left on device")));
        assertEquals(ArtifactPublicationFaultClassifier.classify(new AccessDeniedException(Path.of("x").toString())),
                ArtifactPublicationFaultClassifier.classify(new AccessDeniedException("任意路径")),
                "同一异常类型在不同路径文本下分类必须一致");
    }
}
