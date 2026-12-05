package cn.allinmc.loom.engine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 发布动作的文件系统操作抽象，仅覆盖共享/私有发布路径上产生"权限/空间/未知 I/O"环境
 * 故障的写入与发布原语：硬链接、同目录临时文件、字节拷贝、文件系统识别与删除。
 *
 * <p>生产默认实现 {@link #system()} 对每个方法逐一委托 {@link Files} 对应静态方法，不含
 * 任何额外逻辑、状态或锁，行为与直接调用 {@code Files.*} 逐字节等价，从而保证未注入时
 * 生产路径与改造前完全一致。
 *
 * <p>本抽象刻意<strong>不</strong>覆盖构件校验链（{@code JarArtifactVerifier} 的字节读取、
 * 长度与 ZIP 检查）：校验失败本就归为 FORMAT/DIGEST 类，不属于发布动作的环境故障范畴，
 * 纳入只会无谓扩大侵入面并混淆两类故障。也不覆盖 owner marker、目录创建等已归为
 * OWNER/PATH 的路径——它们的错误分类保持不变，不经由本接口。
 *
 * <p>实现必须是线程安全且无共享可变状态的；每次发布调用自行传入 ops 实例，不存在跨
 * 调用或跨线程的全局共享可变状态，也不引入任何全局锁。
 */
interface ArtifactPublicationFileOps {
    /**
     * 创建指向 {@code existing} 的硬链接目录项 {@code link}。生产委托
     * {@link Files#createLink(Path, Path)}。
     */
    void createLink(Path link, Path existing) throws IOException;

    /**
     * 在 {@code directory} 下创建前缀为 {@code prefix}、后缀为 {@code suffix} 的临时
     * 文件。生产委托 {@link Files#createTempFile(Path, String, String, java.nio.file.attribute.FileAttribute[])}。
     */
    Path createTempFile(Path directory, String prefix, String suffix) throws IOException;

    /**
     * 将 {@code source} 的全部字节拷贝到 {@code destination}，覆盖其现有内容（调用方
     * 保证 destination 是本次调用独占的临时文件）。生产用与改造前相同的流式
     * {@code transferTo} 实现，保持逐字节语义不变。
     */
    void copyFile(Path source, Path destination) throws IOException;

    /**
     * 返回 {@code path} 所在的 {@link FileStore}。生产委托 {@link Files#getFileStore(Path)}。
     */
    FileStore getFileStore(Path path) throws IOException;

    /**
     * 删除 {@code path}（不存在时不报错）。生产委托 {@link Files#deleteIfExists(Path)}。
     */
    void deleteIfExists(Path path) throws IOException;

    /**
     * 生产环境默认实现：每个方法纯委托 {@link Files}，无任何附加逻辑。该实现无状态、
     * 线程安全，可被所有发布调用共享而不引入共享可变状态。
     */
    static ArtifactPublicationFileOps system() {
        return SystemFileOps.INSTANCE;
    }
}

/** {@link ArtifactPublicationFileOps} 的生产实现，纯委托 {@link Files} 静态方法。 */
final class SystemFileOps implements ArtifactPublicationFileOps {
    static final SystemFileOps INSTANCE = new SystemFileOps();

    private SystemFileOps() {
        // 单例，无实例状态。
    }

    @Override
    public void createLink(Path link, Path existing) throws IOException {
        Files.createLink(link, existing);
    }

    @Override
    public Path createTempFile(Path directory, String prefix, String suffix) throws IOException {
        return Files.createTempFile(directory, prefix, suffix);
    }

    @Override
    public void copyFile(Path source, Path destination) throws IOException {
        try (InputStream input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS);
                OutputStream output = Files.newOutputStream(
                        destination,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING)) {
            input.transferTo(output);
        }
    }

    @Override
    public FileStore getFileStore(Path path) throws IOException {
        return Files.getFileStore(path);
    }

    @Override
    public void deleteIfExists(Path path) throws IOException {
        Files.deleteIfExists(path);
    }
}
