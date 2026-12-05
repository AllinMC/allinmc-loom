package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import cn.allinmc.loom.model.MappingLockException;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MappingLockPublisherTest {
    private static final byte[] FIRST = "first-lock".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SECOND = "second-lock".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path project;

    @Test
    @DisplayName("无锁读取不创建目录或保护文件")
    void absentReadHasNoFilesystemSideEffects() throws IOException {
        assertNull(MappingLockPublisher.read(project, List.of()), "无锁读取应返回 null");
        assertFalse(Files.exists(project.resolve("gradle")), "读取不得创建 gradle 目录");
        assertFalse(Files.exists(project.resolve(".gradle")), "读取不得创建 .gradle 目录");
    }

    @Test
    @DisplayName("首次发布后读取到完整锁字节")
    void publishesMissingLockAndReadsExactBytes() throws IOException {
        MappingLockPublisher.publish(project, List.of(), null, FIRST);

        assertArrayEquals(FIRST, MappingLockPublisher.read(project, List.of()), "读取必须得到完整新锁字节");
        assertTrue(Files.isRegularFile(project.resolve("gradle/allinmc-loom.lock")), "锁文件必须是普通文件");
        assertTrue(Files.isRegularFile(project.resolve(".gradle/allinmc-loom/lock-publish.guard")), "保护文件必须是普通文件");
    }

    @Test
    @DisplayName("相同字节发布不替换且不改变修改时间")
    void sameBytesDoNotReplaceOrChangeModificationTime() throws IOException {
        MappingLockPublisher.publish(project, List.of(), null, FIRST);
        Path lock = project.resolve("gradle/allinmc-loom.lock");
        FileTime before = Files.getLastModifiedTime(lock);

        MappingLockPublisher.publish(project, List.of(), FIRST, FIRST);

        assertArrayEquals(FIRST, Files.readAllBytes(lock), "相同字节发布不得改变锁内容");
        assertEquals(before, Files.getLastModifiedTime(lock), "相同字节发布不得改变锁修改时间");
    }

    @Test
    @DisplayName("并发读取只观察到完整旧字节或新字节")
    void concurrentReadersObserveCompleteVersions() throws Exception {
        MappingLockPublisher.publish(project, List.of(), null, FIRST);
        Path lock = project.resolve("gradle/allinmc-loom.lock");
        byte[] largerFirst = repeated(FIRST, 4096);
        byte[] largerSecond = repeated(SECOND, 4096);
        Files.write(lock, largerFirst);
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean done = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try {
                start.await();
                while (!done.get()) {
                    byte[] observed = MappingLockPublisher.read(project, List.of());
                    if (!Arrays.equals(observed, largerFirst) && !Arrays.equals(observed, largerSecond)) {
                        throw new AssertionError("读取不得观察到截断或混合字节");
                    }
                }
            } catch (Throwable exception) {
                failure.set(exception);
            }
        });
        Thread writer = new Thread(() -> {
            try {
                start.await();
                byte[] expected = largerFirst;
                for (int index = 0; index < 32; index++) {
                    byte[] next = (index & 1) == 0 ? largerSecond : largerFirst;
                    MappingLockPublisher.publish(project, List.of(), expected, next);
                    expected = next;
                }
            } catch (Throwable exception) {
                failure.set(exception);
            } finally {
                done.set(true);
            }
        });
        reader.start();
        writer.start();
        start.countDown();
        writer.join();
        done.set(true);
        reader.join();
        assertNull(failure.get(), "并发发布或读取不应失败");
        byte[] finalValue = Files.readAllBytes(lock);
        assertTrue(Arrays.equals(finalValue, largerFirst) || Arrays.equals(finalValue, largerSecond),
                "最终锁必须是完整旧版本或新版本");
    }

    @Test
    @DisplayName("旧快照过期时报冲突并保留旧字节")
    void staleSnapshotConflictsWithoutChangingOldBytes() throws IOException {
        MappingLockPublisher.publish(project, List.of(), null, FIRST);
        Path lock = project.resolve("gradle/allinmc-loom.lock");
        FileTime before = Files.getLastModifiedTime(lock);

        MappingLockException error = assertThrows(MappingLockException.class,
                () -> MappingLockPublisher.publish(project, List.of(), "stale".getBytes(StandardCharsets.UTF_8), SECOND));

        assertEquals("AICL-LOCK-CONFLICT", error.code(), "旧快照不匹配必须报告冲突");
        assertEquals(".gradle/allinmc-loom/lock-publish.guard", error.fieldPath(), "冲突字段必须指向发布保护");
        assertArrayEquals(FIRST, Files.readAllBytes(lock), "冲突不得改变旧锁字节");
        assertEquals(before, Files.getLastModifiedTime(lock), "冲突不得改变旧锁修改时间");
    }

    @Test
    @DisplayName("输入硬链接别名与锁文件重合时拒绝发布")
    void inputHardLinkAliasIsRejected() throws IOException {
        MappingLockPublisher.publish(project, List.of(), null, FIRST);
        Path alias = project.resolve("input.bin");
        Files.createLink(alias, project.resolve("gradle/allinmc-loom.lock"));

        MappingLockException error = assertThrows(MappingLockException.class,
                () -> MappingLockPublisher.publish(project, List.of(alias), FIRST, SECOND));

        assertEquals("AICL-LOCK-UNSAFE-PATH", error.code(), "硬链接别名必须报告不安全路径");
        assertEquals("inputs[0]", error.fieldPath(), "错误字段必须定位到冲突输入");
        assertArrayEquals(FIRST, Files.readAllBytes(project.resolve("gradle/allinmc-loom.lock")), "别名拒绝不得改变锁字节");
    }

    @Test
    @DisplayName("锁文件和祖先符号链接均不跟随")
    void symlinkedLockAndAncestorAreRejectedWithoutFollowing() throws IOException {
        assumeTrue(supportsSymlinks());
        Path gradle = project.resolve("gradle");
        Files.createDirectory(gradle);
        Files.createSymbolicLink(project.resolve("gradle/allinmc-loom.lock"), project.resolve("outside.lock"));

        MappingLockException lockError = assertThrows(MappingLockException.class,
                () -> MappingLockPublisher.read(project, List.of()));
        assertEquals("AICL-LOCK-UNSAFE-PATH", lockError.code(), "符号链接锁必须报告不安全路径");
        assertEquals("gradle/allinmc-loom.lock", lockError.fieldPath(), "错误字段必须定位到锁文件");

        Path second = project.resolve("second");
        Files.createDirectory(second);
        Files.createSymbolicLink(second.resolve("gradle"), gradle);
        MappingLockException ancestorError = assertThrows(MappingLockException.class,
                () -> MappingLockPublisher.publish(second, List.of(), null, FIRST));
        assertEquals("AICL-LOCK-UNSAFE-PATH", ancestorError.code(), "符号链接祖先必须报告不安全路径");
    }

    @Test
    @DisplayName("输入与保护文件重合时拒绝发布")
    void guardCollisionWithInputIsRejected() throws IOException {
        MappingLockPublisher.publish(project, List.of(), null, FIRST);
        Path guard = project.resolve(".gradle/allinmc-loom/lock-publish.guard");

        MappingLockException error = assertThrows(MappingLockException.class,
                () -> MappingLockPublisher.publish(project, List.of(guard), FIRST, SECOND));

        assertEquals("AICL-LOCK-UNSAFE-PATH", error.code(), "保护文件碰撞必须报告不安全路径");
        assertEquals("inputs[0]", error.fieldPath(), "错误字段必须定位到冲突输入");
    }

    @Test
    @DisplayName("发布失败保留旧锁并清理本次临时文件")
    void failedPublicationLeavesOldBytesAndCleansOnlyTemporaryFiles() throws IOException {
        MappingLockPublisher.publish(project, List.of(), null, FIRST);
        Path lock = project.resolve("gradle/allinmc-loom.lock");
        FileTime before = Files.getLastModifiedTime(lock);
        byte[] old = Files.readAllBytes(lock);

        MappingLockException error = assertThrows(MappingLockException.class,
                () -> MappingLockPublisher.publishForTest(project, List.of(), FIRST, SECOND,
                        (temporary, target) -> {
                            throw new AtomicMoveNotSupportedException(temporary.toString(), target.toString(), "测试注入");
                        }));

        assertEquals("AICL-LOCK-PUBLISH", error.code(), "原子移动失败必须报告发布错误");
        assertArrayEquals(old, Files.readAllBytes(lock), "原子移动失败不得改变旧锁字节");
        assertEquals(before, Files.getLastModifiedTime(lock), "原子移动失败不得改变旧锁修改时间");
        try (Stream<Path> files = Files.list(lock.getParent())) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().startsWith(".allinmc-loom.lock-")),
                    "原子移动失败不得留下本次临时文件");
        }
    }

    @Test
    @DisplayName("另一 JVM 持有保护文件时立即报冲突")
    void anotherJvmHoldingGuardProducesImmediateConflict() throws Exception {
        Process process = startGuardHolder(project);
        try (BufferedReader output = new BufferedReader(
                     new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter input = new BufferedWriter(
                     new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8))) {
            assertEquals("READY", output.readLine(), "受控进程必须先确认已持有保护文件");
            MappingLockException error = assertThrows(MappingLockException.class,
                    () -> MappingLockPublisher.publish(project, List.of(), null, FIRST),
                    "另一 JVM 持有保护时发布必须立即失败");
            assertEquals("AICL-LOCK-CONFLICT", error.code(), "跨 JVM 竞争必须报告冲突");
            input.write("RELEASE");
            input.newLine();
            input.flush();
            assertEquals(0, process.waitFor());
        } finally {
            process.destroyForcibly();
        }
    }

    private static Process startGuardHolder(Path project) throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // 守护进程的 stderr 落到本测试唯一 project 目录内的文件，崩溃时可查文件诊断，避免污染 CI 日志
        Path stderr = project.resolve("stderr-guard-holder.log");
        return new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                MappingLockPublisherProcessHelper.class.getName(), project.toString())
                .redirectError(stderr.toFile())
                .start();
    }

    private static byte[] repeated(byte[] value, int count) {
        byte[] result = new byte[value.length * count];
        for (int index = 0; index < count; index++) {
            System.arraycopy(value, 0, result, index * value.length, value.length);
        }
        return result;
    }

    private static boolean supportsSymlinks() {
        try {
            Path parent = Files.createTempDirectory("allinmc-link-test-");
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
}
