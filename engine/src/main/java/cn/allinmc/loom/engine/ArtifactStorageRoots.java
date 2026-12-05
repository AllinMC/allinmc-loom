package cn.allinmc.loom.engine;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Function;

/**
 * 存储根真实路径解析的共享助手。构件发布与清单恢复必须以同一真实路径为基准做前缀
 * 比较，否则基于真实路径派生的目录与用户传入的暂存、待发布、绑定路径会在符号链接
 * 表示下分裂。把祖先解析集中到此处，是为了让两个发布器共用完全相同的边界判定，
 * 避免重复实现各自漂移后重新引入前缀比较分裂。
 *
 * <p>威胁模型只防御存储根本体及内部被植入符号链接导致的对象存储逃逸；祖先系统前缀
 * （如 macOS 的 {@code /var} 指向 {@code /private/var}）与解析后的真实路径指向同一
 * 位置，不改变存储根的实际落点，因而不属于该威胁模型。因此祖先前缀经
 * {@link Path#toRealPath} 还原为真实路径，而叶子本体是否符号链接不由此处跟随，
 * 仍由调用方按 {@link LinkOption#NOFOLLOW_LINKS} 语义判定并拒绝。
 */
final class ArtifactStorageRoots {
    private ArtifactStorageRoots() {
    }

    /**
     * 将绝对路径的祖先前缀解析为真实路径：从叶子父级向上找到已存在的最近祖先并对其
     * {@link Path#toRealPath}，再按顺序拼回尚未存在的尾部组件。叶子组件保持字面名称，
     * 不做符号链接跟随。
     *
     * <p>祖先是否存在的判定复用调用方按 {@link LinkOption#NOFOLLOW_LINKS} 语义实现的
     * {@code attributeReader}：返回 {@code null} 表示该祖先不存在，权限或 I/O 失败由
     * 调用方的读取实现按自身协议 fail-closed 抛出。{@link Path#toRealPath} 的底层
     * {@link IOException} 包装为 {@link UncheckedIOException} 抛出，由调用方映射为
     * 自身协议的路径错误。
     *
     * <p><b>调用契约</b>：传入的 {@code absolute} 必须先经 {@code toAbsolutePath().normalize()}
     * 规范化。本方法按逐级文件名拼回缺失尾部，若路径仍含 {@code .}/{@code ..} 等未规范化
     * 组件，拼回会产生语义错误的结果；当前两个调用方均在使用前先 normalize。
     */
    static Path resolveAncestorRealPath(
            Path absolute, Function<Path, BasicFileAttributes> attributeReader) {
        Path parent = absolute.getParent();
        if (parent == null) {
            return absolute;
        }
        Path existing = parent;
        Deque<Path> missing = new ArrayDeque<>();
        while (existing != null) {
            if (attributeReader.apply(existing) != null) {
                break;
            }
            Path fileName = existing.getFileName();
            if (fileName == null) {
                // 已退化到文件系统根仍未命中已存在祖先（理论上根总存在会先行 break），
                // 防御性早退，避免向 missing 压入 null 组件。
                break;
            }
            missing.push(fileName);
            existing = existing.getParent();
        }
        if (existing == null) {
            return absolute;
        }
        Path real;
        try {
            real = existing.toRealPath();
        } catch (IOException exception) {
            throw new UncheckedIOException("无法解析存储根祖先的真实路径", exception);
        }
        while (!missing.isEmpty()) {
            real = real.resolve(missing.pop());
        }
        return real.resolve(absolute.getFileName());
    }
}
