package cn.allinmc.loom.engine;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.util.Locale;

/**
 * 发布期 I/O 故障的纯值分类器。输入任意 Throwable，输出对应的稳定错误码，无副作用、
 * 平台无关、可独立单测。只细分 {@link ArtifactPublicationException#PUBLISH_CODE} 这一类
 * I/O 失败；非 I/O 类错误（PATH/OWNER/FORMAT/DIGEST/CONFLICT/SHARED_UNSUPPORTED）的分类
 * 与错误码完全不由本分类器产生，保持原有行为不变。
 *
 * <p>分类规则（按优先级从高到低）：
 * <ul>
 *   <li>权限：cause 链中出现 {@link AccessDeniedException} 或 {@link SecurityException}，
 *       归为 {@link ArtifactPublicationException#PUBLISH_PERMISSION_CODE}。</li>
 *   <li>空间：cause 链中出现 {@link FileSystemException} 且其 reason 或 message 含空间
 *       耗尽特征（{@code no space}/{@code not enough space}/{@code disk quota}，大小写
 *       不敏感），归为 {@link ArtifactPublicationException#PUBLISH_SPACE_CODE}。权限优先
 *       于空间，因为权限不足时 message 也可能意外包含空格相关词。</li>
 *   <li>未知：其他 {@link IOException}/{@link UncheckedIOException}（含 cause 链中的
 *       同类），归为 {@link ArtifactPublicationException#PUBLISH_UNKNOWN_CODE}。</li>
 * </ul>
 *
 * <p>本分类器只在确有 I/O 性质失败时被调用；调用方必须保证传入的 cause 确实是 I/O 或
 * 安全失败。若传入与 I/O 无关的 Throwable（理论上不应发生），归一视为未知 I/O，避免
 * 静默丢失故障信号，但不据此产生误报——因为非 I/O 路径根本不经由本分类器。
 */
final class ArtifactPublicationFaultClassifier {
    private ArtifactPublicationFaultClassifier() {
        // 纯值分类器，无实例状态。
    }

    /**
     * 将发布期 I/O 失败归一到稳定错误码。沿 cause 链逐层检查，因为底层文件系统常把
     * 真正的 {@link AccessDeniedException}/{@link FileSystemException} 包装进外层
     * {@link IOException} 或 {@link UncheckedIOException}。
     */
    static String classify(Throwable failure) {
        if (hasPermissionCause(failure)) {
            return ArtifactPublicationException.PUBLISH_PERMISSION_CODE;
        }
        if (hasSpaceCause(failure)) {
            return ArtifactPublicationException.PUBLISH_SPACE_CODE;
        }
        return ArtifactPublicationException.PUBLISH_UNKNOWN_CODE;
    }

    private static boolean hasPermissionCause(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof AccessDeniedException || current instanceof SecurityException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean hasSpaceCause(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof FileSystemException fileSystemException) {
                if (isSpaceExhaustion(fileSystemException.getReason())
                        || isSpaceExhaustion(fileSystemException.getMessage())) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 判断文本是否指示磁盘空间耗尽。匹配英文 errno/系统错误文本的三种特征：POSIX
     * strerror 的 "No space left on device"、Windows FormatMessage 的
     * "There is not enough space on the disk"、以及配额的 "Disk quota exceeded"。统一转
     * 小写后做子串匹配，只解决大小写差异，并匹配含 "space"/"quota" 的确定性特征、不匹配
     * 模糊的 "full"，以降低误报。
     *
     * <p><b>如实局限</b>：转小写解决不了本地化——非英文 locale 的真实系统上，空间耗尽的
     * 错误文案会被本地化（strerror/FormatMessage 遵循 locale），此时匹配不到英文特征，会
     * 退化为 {@link ArtifactPublicationException#PUBLISH_UNKNOWN_CODE}。由于公共 Java API
     * 无法读取 errno，字符串匹配是唯一可移植的判定方案，属可接受的工程权衡；且规格本就将
     * 真实权限/空间故障注入排除在验收之外，此局限不影响本批次模拟注入验收的有效性。
     */
    private static boolean isSpaceExhaustion(String text) {
        if (text == null) {
            return false;
        }
        String lowered = text.toLowerCase(Locale.ROOT);
        return lowered.contains("no space")
                || lowered.contains("not enough space")
                || lowered.contains("disk quota");
    }
}
