package cn.allinmc.loom.engine;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.Set;
import java.util.function.Consumer;

/** 为正式在线准备提供一个有界的只读候选，不信任 WCPE 元数据或派生构件。 */
final class FabricWcpeClientCache {
    private final String root;
    private final boolean defaultLayout;
    private final Consumer<String> report;

    FabricWcpeClientCache(String directory, String gradleUserHome, Consumer<String> report) {
        root = directory != null ? directory : gradleUserHome;
        defaultLayout = directory == null;
        this.report = report;
    }

    boolean enabled() {
        return root != null;
    }

    byte[] read(Path privateStage, long expectedLength) throws IOException {
        var stage = Files.getFileAttributeView(privateStage, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (stage == null) {
            miss("文件系统不支持核对版本目录的所有者");
            return null;
        }
        // 私有工作区的访问错误不属于候选未命中。
        UserPrincipal owner = stage.getOwner();
        try (var version = openVersionDirectory(owner)) {
            requireTrustedDirectory(version, owner, "版本目录");
            return readClient(version, expectedLength);
        } catch (Rejected candidate) {
            miss(candidate.getMessage());
        } catch (NoSuchFileException missing) {
            miss("精确版本的客户端候选不存在");
        } catch (InvalidPathException invalid) {
            miss("缓存位置必须是有效的绝对目录");
        } catch (IOException | SecurityException | UnsupportedOperationException unavailable) {
            miss("无法安全打开或读取客户端候选");
        }
        return null;
    }

    void hit() {
        if (report != null) {
            report.accept("AICL-FABRIC-WCPE-CACHE-HIT 已复用校验通过的官方客户端构件");
        }
    }

    void miss(String reason) {
        if (report != null) {
            report.accept("AICL-FABRIC-WCPE-CACHE-MISS " + reason);
        }
    }

    private SecureDirectoryStream<Path> openVersionDirectory(UserPrincipal owner) throws IOException {
        Path selected = Path.of(root);
        if (!selected.isAbsolute()) {
            throw new Rejected("缓存位置必须是有效的绝对目录");
        }
        // 仅选定根可解析别名；真实路径及其下各级均以目录句柄打开，不跟随链接。
        Path realRoot = selected.toRealPath();
        Path cache = defaultLayout ? realRoot.resolve("caches").resolve("fabric-loom") : realRoot;
        Path path = cache.resolve(FabricSourceFacts.MINECRAFT);
        var initial = Files.newDirectoryStream(path.getRoot());
        if (!(initial instanceof SecureDirectoryStream<Path> current)) {
            try (initial) {
                throw new Rejected("文件系统不支持安全目录句柄");
            }
        }
        int anchorDepth = realRoot.getNameCount();
        boolean opened = false;
        try {
            for (int index = 0; index < path.getNameCount(); index++) {
                // 锚及其下每个下一跳都必须有不可由其他账户改写的直接父目录。
                if (index >= anchorDepth) {
                    requireTrustedDirectory(current, owner, "缓存路径的父目录");
                }
                SecureDirectoryStream<Path> next = openDirectory(current, path.getName(index));
                try {
                    current.close();
                } finally {
                    current = next;
                }
            }
            opened = true;
            return current;
        } finally {
            if (!opened) {
                current.close();
            }
        }
    }

    private static SecureDirectoryStream<Path> openDirectory(SecureDirectoryStream<Path> parent, Path name)
            throws IOException {
        var view = parent.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            throw new Rejected("文件系统不支持核对缓存子目录类型");
        }
        var checked = view.readAttributes();
        // 安全目录打开不保证检查类型后才打开，先拒绝命名管道等特殊节点。
        if (!checked.isDirectory()) {
            throw new Rejected("缓存路径必须经过可安全打开的普通目录");
        }
        if (checked.fileKey() == null) {
            throw new Rejected("文件系统不支持复核缓存目录身份");
        }
        var child = parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS);
        boolean opened = false;
        try {
            var openedView = child.getFileAttributeView(BasicFileAttributeView.class);
            if (openedView == null) {
                throw new Rejected("文件系统不支持复核缓存目录身份");
            }
            var actual = openedView.readAttributes();
            if (!actual.isDirectory() || !checked.fileKey().equals(actual.fileKey())) {
                throw new Rejected("缓存目录在打开期间发生变化");
            }
            opened = true;
            return child;
        } finally {
            if (!opened) {
                child.close();
            }
        }
    }

    private static void requireTrustedDirectory(SecureDirectoryStream<Path> directory, UserPrincipal owner,
            String description) throws IOException {
        var view = directory.getFileAttributeView(PosixFileAttributeView.class);
        if (view == null) {
            throw new Rejected("文件系统不支持核对缓存父目录的写权限");
        }
        var attributes = view.readAttributes();
        var permissions = attributes.permissions();
        if (!attributes.isDirectory() || !owner.equals(attributes.owner())
                || permissions.contains(PosixFilePermission.GROUP_WRITE)
                || permissions.contains(PosixFilePermission.OTHERS_WRITE)) {
            throw new Rejected(description + "必须归当前调用用户所有，且不能由组或其他用户写入");
        }
    }

    private static byte[] readClient(SecureDirectoryStream<Path> version, long expectedLength) throws IOException {
        Path name = Path.of("minecraft-client.jar");
        var view = version.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            throw new Rejected("文件系统不支持核对候选普通文件类型");
        }
        var checked = view.readAttributes();
        if (!checked.isRegularFile()) {
            throw new Rejected("候选必须是不经过符号链接的普通文件");
        }
        if (checked.size() > FabricSourceFacts.MAX_ARTIFACT_BYTES) {
            throw new Rejected("客户端候选超过单件大小上限");
        }
        if (checked.size() != expectedLength) {
            throw new Rejected("客户端候选长度与官方声明不一致");
        }
        if (checked.fileKey() == null) {
            throw new Rejected("文件系统不支持复核候选文件身份");
        }
        // JDK 不提供将普通文件类型检查与打开绑定的原语；直接父目录的所有权限制其他账户替换叶子。
        // 再核对常规替换，只使用一次读取的私有快照；这不是针对同一用户或不受信文件系统的沙箱。
        try (var channel = version.newByteChannel(name, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
            requireUnchanged(view, checked);
            if (channel.size() != expectedLength) {
                throw new Rejected("客户端候选长度在打开时发生变化");
            }
            byte[] snapshot = new byte[Math.toIntExact(expectedLength)];
            ByteBuffer buffer = ByteBuffer.wrap(snapshot);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) <= 0) {
                    throw new Rejected("客户端候选长度与官方声明不一致");
                }
            }
            // 多探测一字节就可拒绝读取期间增长的文件，不扩大私有快照的预算。
            if (channel.read(ByteBuffer.allocate(1)) != -1) {
                throw new Rejected("客户端候选长度与官方声明不一致");
            }
            requireUnchanged(view, checked);
            return snapshot;
        }
    }

    private static void requireUnchanged(BasicFileAttributeView view, BasicFileAttributes checked) throws IOException {
        var current = view.readAttributes();
        if (!current.isRegularFile() || !checked.fileKey().equals(current.fileKey()) || checked.size() != current.size()
                || !checked.lastModifiedTime().equals(current.lastModifiedTime())) {
            throw new Rejected("客户端候选在读取期间发生变化");
        }
    }

    private static final class Rejected extends IOException {
        private static final long serialVersionUID = 1L;

        private Rejected(String reason) {
            super(reason);
        }
    }
}
