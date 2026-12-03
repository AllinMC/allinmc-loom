package cn.allinmc.loom.engine;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

/** 服务端工作区只接收有界文件快照，不从未验证路径二次复制。 */
final class FabricServerFiles {
    private FabricServerFiles() {
    }

    static FabricServerException failure(String code, String field, String description) {
        return new FabricServerException("AICL-FABRIC-SERVER-" + code, field, description);
    }

    static Path path(Path input, String code, String field) {
        if (input == null) {
            throw failure(code, field, "缺少服务端输入路径");
        }
        Path absolute = input.toAbsolutePath();
        if (absolute.getNameCount() == 0 || !absolute.equals(absolute.normalize()) || absolute.getNameCount() > 128) {
            throw failure(code, field, "服务端路径不能包含相对跳转，且路径层级必须在上限内");
        }
        return absolute;
    }

    static void requireDirectory(Path path, String code, String field) {
        try (var ignored = directory(path)) {
            // 打开本身检查每一级目录都不经过符号链接。
        } catch (IOException | SecurityException exception) {
            throw failure(code, field, "目录不存在、包含符号链接或无法安全打开");
        }
    }

    static byte[] read(Path file, int limit, String code, String field) {
        Path path = path(file, code, field);
        try (var parent = directory(path.getParent())) {
            Path name = path.getFileName();
            var view = parent.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            var attributes = view.readAttributes();
            if (!attributes.isRegularFile() || attributes.size() > limit) {
                throw failure(code, field, "必须是大小有界且不经过符号链接的普通文件");
            }
            try (var input = Channels.newInputStream(parent.newByteChannel(name,
                    Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)))) {
                byte[] bytes = input.readNBytes(limit + 1);
                if (bytes.length > limit) {
                    throw failure(code, field, "普通文件的实际字节数超过上限");
                }
                return bytes;
            }
        } catch (IOException | SecurityException exception) {
            throw failure(code, field, "无法安全读取普通文件");
        }
    }

    static Path createDirectory(Path path) throws IOException {
        return Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }

    static void write(Path path, byte[] bytes) throws IOException {
        try (var parent = directory(path.getParent());
                var output = Channels.newOutputStream(parent.newByteChannel(path.getFileName(),
                        Set.of(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW, LinkOption.NOFOLLOW_LINKS)))) {
            output.write(bytes);
        }
    }

    private static SecureDirectoryStream<Path> directory(Path path) throws IOException {
        DirectoryStream<Path> root = Files.newDirectoryStream(path.getRoot());
        if (!(root instanceof SecureDirectoryStream<Path> current)) {
            root.close();
            throw new IOException("文件系统不支持安全目录遍历");
        }
        try {
            for (Path name : path) {
                SecureDirectoryStream<Path> next = current.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS);
                try {
                    current.close();
                } finally {
                    current = next;
                }
            }
            return current;
        } catch (IOException | RuntimeException exception) {
            current.close();
            throw exception;
        }
    }
}
