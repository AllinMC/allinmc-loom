package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.MappingLockException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.List;

/** 映射锁文件的只读读取与受保护原子发布边界。 */
public final class MappingLockPublisher {
    private static final String UNSAFE_PATH = "AICL-LOCK-UNSAFE-PATH";
    private static final String CONFLICT = "AICL-LOCK-CONFLICT";
    private static final String PUBLISH = "AICL-LOCK-PUBLISH";
    private static final String LOCK_FIELD = "gradle/allinmc-loom.lock";
    private static final String GUARD_FIELD = ".gradle/allinmc-loom/lock-publish.guard";

    private MappingLockPublisher() {
        // 仅提供无状态文件发布工具。
    }

    /** 读取所属项目的固定锁文件，不为读取创建任何目录或保护文件。 */
    public static byte[] read(Path projectDir, List<Path> inputs) {
        Paths paths = validatePaths(projectDir, inputs);
        validateLeaf(paths.lock(), LOCK_FIELD, false);
        if (!existsWithoutFollowing(paths.lock())) {
            return null;
        }
        try {
            return readNoFollow(paths.lock());
        } catch (IOException exception) {
            throw publishFailure(LOCK_FIELD, "无法读取映射锁文件", exception);
        }
    }

    /** 在短暂的进程间保护区间内按字节比较并原子发布锁文件。 */
    public static void publish(Path projectDir, List<Path> inputs, byte[] expectedOld, byte[] next) {
        publishInternal(projectDir, inputs, expectedOld, next, MappingLockPublisher::atomicMove);
    }

    static void publishForTest(Path projectDir, List<Path> inputs, byte[] expectedOld, byte[] next,
            AtomicMover mover) {
        publishInternal(projectDir, inputs, expectedOld, next, mover);
    }

    private static void publishInternal(Path projectDir, List<Path> inputs, byte[] expectedOld, byte[] next,
            AtomicMover mover) {
        if (next == null) {
            throw publishFailure("next", "拟发布锁字节不能为空", null);
        }
        if (mover == null) {
            throw publishFailure("mover", "发布操作不能为空", null);
        }
        Paths paths = validatePaths(projectDir, inputs);
        ensureDirectories(paths.lock().getParent(), paths.project(), LOCK_FIELD);
        ensureDirectories(paths.guard().getParent(), paths.project(), GUARD_FIELD);
        validatePaths(projectDir, inputs);

        try (FileChannel guardChannel = openGuard(paths.guard())) {
            FileLock lock = tryAcquire(guardChannel);
            try {
                validateExistingPublishPaths(paths, inputs);
                byte[] current = readExistingLock(paths.lock());
                if (Arrays.equals(current, next)) {
                    return;
                }
                if (!Arrays.equals(current, expectedOld)) {
                    throw conflict("锁文件已被其他发布者修改");
                }
                publishAtomically(paths.lock(), next, mover);
            } finally {
                release(lock);
            }
        } catch (MappingLockException exception) {
            throw exception;
        } catch (IOException exception) {
            throw publishFailure(GUARD_FIELD, "无法打开或使用锁发布保护文件", exception);
        }
    }

    private static Paths validatePaths(Path projectDir, List<Path> inputs) {
        if (projectDir == null) {
            throw unsafe("projectDir", "项目根路径不能为空");
        }
        if (inputs == null) {
            throw unsafe("inputs", "输入路径列表不能为空");
        }
        Path project = absolute(projectDir);
        validateDirectory(project, "projectDir");
        Path lock = project.resolve("gradle/allinmc-loom.lock");
        Path guard = project.resolve(".gradle/allinmc-loom/lock-publish.guard");
        validateAncestors(project, lock, LOCK_FIELD);
        validateAncestors(project, guard, GUARD_FIELD);
        validateLeaf(lock, LOCK_FIELD, false);
        validateLeaf(guard, GUARD_FIELD, false);

        for (int index = 0; index < inputs.size(); index++) {
            Path input = inputs.get(index);
            if (input == null) {
                throw unsafe("inputs[" + index + "]", "输入路径不能为空");
            }
            Path normalized = absolute(input);
            String field = "inputs[" + index + "]";
            if (!normalized.startsWith(project)) {
                throw unsafe(field, "输入路径越出项目根目录");
            }
            validateAncestors(project, normalized, field);
            validateLeaf(normalized, field, true);
            if (normalized.equals(lock) || normalized.equals(guard)
                    || sameExistingFile(normalized, lock) || sameExistingFile(normalized, guard)) {
                throw unsafe(field, "输入路径不得与锁文件或发布保护文件混用");
            }
        }
        if (sameExistingFile(lock, guard)) {
            throw unsafe(GUARD_FIELD, "锁文件与发布保护文件不得为同一文件");
        }
        return new Paths(project, lock, guard);
    }

    private static void validateExistingPublishPaths(Paths paths, List<Path> inputs) {
        validateDirectory(paths.project(), "projectDir");
        validateAncestors(paths.project(), paths.lock(), LOCK_FIELD);
        validateAncestors(paths.project(), paths.guard(), GUARD_FIELD);
        validateLeaf(paths.lock(), LOCK_FIELD, false);
        validateLeaf(paths.guard(), GUARD_FIELD, false);
        for (int index = 0; index < inputs.size(); index++) {
            Path input = inputs.get(index);
            Path normalized = absolute(input);
            validateAncestors(paths.project(), normalized, "inputs[" + index + "]");
            validateLeaf(normalized, "inputs[" + index + "]", true);
            if (normalized.equals(paths.lock()) || normalized.equals(paths.guard())
                    || sameExistingFile(normalized, paths.lock()) || sameExistingFile(normalized, paths.guard())) {
                throw unsafe("inputs[" + index + "]", "输入路径不得与锁文件或发布保护文件混用");
            }
        }
    }

    private static void validateDirectory(Path path, String field) {
        BasicFileAttributes attributes = attributes(path, field, false);
        if (attributes == null || !attributes.isDirectory() || attributes.isSymbolicLink()) {
            throw unsafe(field, "路径必须是普通目录且不得为符号链接");
        }
    }

    private static void validateAncestors(Path project, Path target, String field) {
        if (!target.startsWith(project)) {
            throw unsafe(field, "路径越出项目根目录");
        }
        Path parent = target.getParent();
        if (parent == null) {
            return;
        }
        Path current = project;
        Path relative = project.relativize(parent);
        for (Path part : relative) {
            current = current.resolve(part);
            BasicFileAttributes attributes = attributes(current, field, false);
            if (attributes == null) {
                break;
            }
            if (attributes.isSymbolicLink() || !attributes.isDirectory()) {
                throw unsafe(field, "项目内祖先必须是普通目录且不得为符号链接");
            }
        }
    }

    private static void validateLeaf(Path path, String field, boolean input) {
        BasicFileAttributes attributes = attributes(path, field, false);
        if (attributes == null) {
            return;
        }
        if (attributes.isSymbolicLink() || (!attributes.isRegularFile() && !(input && attributes.isDirectory()))) {
            throw unsafe(field, "路径必须是普通文件且不得为符号链接或特殊文件");
        }
        if (input && attributes.isDirectory()) {
            throw unsafe(field, "输入路径必须是普通文件");
        }
    }

    private static BasicFileAttributes attributes(Path path, String field, boolean followLinks) {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class,
                    followLinks ? new LinkOption[0] : new LinkOption[] {LinkOption.NOFOLLOW_LINKS});
        } catch (NoSuchFileException exception) {
            return null;
        } catch (IOException exception) {
            throw unsafe(field, "无法检查路径安全性", exception);
        }
    }

    private static boolean existsWithoutFollowing(Path path) {
        return attributes(path, LOCK_FIELD, false) != null;
    }

    private static boolean sameExistingFile(Path first, Path second) {
        if (!existsWithoutFollowing(first) || !existsWithoutFollowing(second)) {
            return false;
        }
        try {
            return Files.isSameFile(first, second);
        } catch (IOException exception) {
            throw unsafe(LOCK_FIELD, "无法确认文件别名关系", exception);
        }
    }

    private static FileChannel openGuard(Path guard) throws IOException {
        OpenOption[] existingOptions = {StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS};
        try {
            return FileChannel.open(guard, existingOptions);
        } catch (NoSuchFileException missing) {
            OpenOption[] createOptions = {
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            };
            try {
                return FileChannel.open(guard, createOptions);
            } catch (FileAlreadyExistsException raced) {
                return FileChannel.open(guard, existingOptions);
            }
        }
    }

    private static FileLock tryAcquire(FileChannel channel) throws IOException {
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                throw conflict("无法立即取得映射锁发布保护");
            }
            return lock;
        } catch (OverlappingFileLockException exception) {
            throw conflict("映射锁发布保护已被当前进程占用");
        }
    }

    private static void release(FileLock lock) throws IOException {
        if (lock != null && lock.isValid()) {
            lock.release();
        }
    }

    private static byte[] readExistingLock(Path lock) {
        validateLeaf(lock, LOCK_FIELD, false);
        if (!existsWithoutFollowing(lock)) {
            return null;
        }
        try {
            return readNoFollow(lock);
        } catch (IOException exception) {
            throw publishFailure(LOCK_FIELD, "无法读取当前映射锁文件", exception);
        }
    }

    private static byte[] readNoFollow(Path path) throws IOException {
        try (InputStream input = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                if (count > 0) {
                    output.write(buffer, 0, count);
                }
            }
            return output.toByteArray();
        }
    }

    private static void publishAtomically(Path lock, byte[] next, AtomicMover mover) {
        Path temporary = null;
        try {
            temporary = Files.createTempFile(lock.getParent(), ".allinmc-loom.lock-", ".tmp");
            Files.write(temporary, next, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            mover.move(temporary, lock);
            temporary = null;
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException exception) {
            throw publishFailure(LOCK_FIELD, "文件系统不支持严格原子替换", exception);
        } catch (IOException exception) {
            throw publishFailure(LOCK_FIELD, "无法原子发布映射锁文件", exception);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException exception) {
                    // 发布失败时尽力清理本次唯一临时文件，不触碰旧锁。
                }
            }
        }
    }

    private static void ensureDirectories(Path directory, Path project, String field) {
        Path current = project;
        Path relative = project.relativize(directory);
        for (Path part : relative) {
            current = current.resolve(part);
            BasicFileAttributes attributes = attributes(current, field, false);
            if (attributes == null) {
                try {
                    Files.createDirectory(current);
                } catch (FileAlreadyExistsException ignored) {
                    // 并发创建时重新检查，不能因此跟随未知类型的路径。
                } catch (IOException exception) {
                    throw publishFailure(field, "无法创建发布目录", exception);
                }
                attributes = attributes(current, field, false);
            }
            if (attributes == null || attributes.isSymbolicLink() || !attributes.isDirectory()) {
                throw unsafe(field, "项目内祖先必须是普通目录且不得为符号链接");
            }
        }
    }

    private static Path absolute(Path path) {
        return path.toAbsolutePath().normalize();
    }

    private static MappingLockException unsafe(String field, String message) {
        return unsafe(field, message, null);
    }

    private static MappingLockException unsafe(String field, String message, Throwable cause) {
        return cause == null
                ? new MappingLockException(UNSAFE_PATH, field, message)
                : new MappingLockException(UNSAFE_PATH, field, message, cause);
    }

    private static MappingLockException conflict(String message) {
        return new MappingLockException(CONFLICT, GUARD_FIELD, message);
    }

    private static MappingLockException publishFailure(String field, String message, Throwable cause) {
        return cause == null
                ? new MappingLockException(PUBLISH, field, message)
                : new MappingLockException(PUBLISH, field, message, cause);
    }

    private static void atomicMove(Path temporary, Path lock) throws IOException {
        Files.move(temporary, lock, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    @FunctionalInterface
    interface AtomicMover {
        void move(Path temporary, Path lock) throws IOException;
    }

    private record Paths(Path project, Path lock, Path guard) {
    }
}
