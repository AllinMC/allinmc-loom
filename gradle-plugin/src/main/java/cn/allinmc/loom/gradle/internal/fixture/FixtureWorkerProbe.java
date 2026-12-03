package cn.allinmc.loom.gradle.internal.fixture;

import cn.allinmc.loom.engine.FixtureTargetSlot;
import cn.allinmc.loom.gradle.internal.fixture.FixtureTaskFiles.InternalFile;
import cn.allinmc.loom.gradle.internal.fixture.FixtureTaskFiles.Workspace;
import cn.allinmc.loom.model.BuildNodeType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 仅在测试显式启用时，记录当前节点的真实任务与 Worker 事件。 */
public final class FixtureWorkerProbe {
    // 标记在任务和 Worker 各自使用的类定义中生成，从不经由参数传递。
    private static final UUID DEFINITION_ID = UUID.randomUUID();
    // 探针的最终保护时限应晚于测试控制器的会合截止，以便控制器先报告并放行。
    private static final long HOLD_NANOS = TimeUnit.SECONDS.toNanos(240);
    private static final long POLL_MILLIS = 25;

    private final InternalFile scope;

    public FixtureWorkerProbe(Workspace workspace, FixtureTargetSlot slot, BuildNodeType type, String nodeId) {
        String relative = FixtureTaskFiles.probeDirectoryPath(slot, type);
        scope = new InternalFile(workspace.container(), workspace.directory().resolve(relative), "/" + relative,
                "，调用：" + workspace.directory().getFileName() + "，节点：" + nodeId);
    }

    public void recordTask(Path declared) {
        scope.requireBinding(declared);
        marker("task").publish(identity());
    }

    public void enter(Mode mode) {
        marker("entered").publish(identity());
        switch (mode) {
            case HOLD -> awaitRelease(marker("release"));
            case CRASH -> throw new IllegalStateException("测试专用 Worker 意外失败");
            case RECORD -> {
                // 已记录入场，不等待放行。
            }
            case OFF -> throw new IllegalStateException("关闭探针时不应记录 Worker 入场");
        }
    }

    public void finish() {
        marker("finished").publish(new byte[0]);
    }

    private InternalFile marker(String name) {
        return new InternalFile(scope.container(), scope.path().resolve(name), scope.field() + "/" + name, scope.context());
    }

    private static byte[] identity() {
        return (ProcessHandle.current().pid() + "\n" + DEFINITION_ID + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static void awaitRelease(InternalFile release) {
        long deadline = System.nanoTime() + HOLD_NANOS;
        try {
            while (deadline - System.nanoTime() > 0) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException();
                }
                if (isReleased(release)) {
                    return;
                }
                TimeUnit.MILLISECONDS.sleep(POLL_MILLIS);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("测试专用 Worker 会合中断：" + release.field() + release.context(), exception);
        }
        throw release.invalid("测试专用 Worker 等待放行标记超时");
    }

    private static boolean isReleased(InternalFile release) {
        try {
            release.rejectLinks();
            if (Files.readAttributes(release.path(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isRegularFile()) {
                return true;
            }
        } catch (NoSuchFileException exception) {
            return false;
        } catch (IOException | SecurityException exception) {
            throw release.invalid("无法读取测试专用 Worker 放行标记");
        }
        throw release.invalid("测试专用 Worker 放行标记不是普通文件");
    }

    public enum Mode {
        OFF,
        RECORD,
        HOLD,
        CRASH;

        public static Mode parse(String value) {
            try {
                return valueOf(value);
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("测试专用 Worker 探针只接受 OFF、RECORD、HOLD、CRASH");
            }
        }
    }
}
