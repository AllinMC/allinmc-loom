package cn.allinmc.loom.gradle.internal.fixture;

import cn.allinmc.loom.engine.FixtureExecutionException;
import cn.allinmc.loom.engine.FixtureTargetSlot;
import cn.allinmc.loom.model.BuildNodeType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** 计算内部文件位置，并在任务和 Worker 中核对归属、读写当前调用的产物。 */
public final class FixtureTaskFiles {
    public static final String PLAN_INVALID = "AICL-EXECUTION-PLAN-INVALID";
    public static final String STATE_INVALID = "AICL-EXECUTION-STATE-INVALID";
    static final String ACCEPTED_PLAN_NAME = "accepted-plan.json";
    private static final String EXECUTION_DIRECTORY = "allinmc-loom/fixture-execution";

    private FixtureTaskFiles() {
    }

    public static List<FixtureTargetSlot> declaredSlots(List<String> values, String code, String field) {
        if (values.size() % 2 != 0) {
            throw new FixtureExecutionException(code, field, "声明的槽位须由版本和加载器成对组成");
        }
        List<FixtureTargetSlot> slots = new ArrayList<>(values.size() / 2);
        for (int index = 0; index < values.size(); index += 2) {
            slots.add(slot(values.get(index), values.get(index + 1), code, field));
        }
        return slots;
    }

    public static FixtureTargetSlot slot(String version, String loaderId, String code, String field) {
        try {
            return FixtureTargetSlot.of(version, loaderId);
        } catch (FixtureExecutionException exception) {
            throw new FixtureExecutionException(code, field, "槽位的版本或加载器无效");
        }
    }

    public static byte[] readPlan(Path source) {
        try {
            if (Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                return Files.readAllBytes(source);
            }
        } catch (IOException | SecurityException exception) {
            throw new FixtureExecutionException(PLAN_INVALID, "/", "无法读取本次调用生成的计划文件");
        }
        throw new FixtureExecutionException(PLAN_INVALID, "/", "本次调用生成的计划不是普通文件");
    }

    static String workspacePath(String planId) {
        return EXECUTION_DIRECTORY + "/" + planId;
    }

    static String nodeStatePath(FixtureTargetSlot slot, BuildNodeType type) {
        return "nodes/" + slot.token() + "/" + type.name() + ".json";
    }

    static String probeDirectoryPath(FixtureTargetSlot slot, BuildNodeType type) {
        return "probes/" + slot.token() + "/" + type.name();
    }

    public static Workspace workspace(Path directory, String expectedPlanId) {
        if (directory.getFileName() == null || !expectedPlanId.equals(directory.getFileName().toString())
                || !directory.getParent().endsWith(Path.of(EXECUTION_DIRECTORY))) {
            throw new FixtureExecutionException(STATE_INVALID, "/acceptedPlan", "执行工作区与本次调用标识不符");
        }
        return new Workspace(directory, directory.getParent().getParent());
    }

    public static final class Workspace {
        private final Path directory;
        private final Path container;

        private Workspace(Path directory, Path container) {
            this.directory = directory;
            this.container = container;
        }

        public Path directory() {
            return directory;
        }

        Path container() {
            return container;
        }

        public InternalFile acceptedPlan(Path declared) {
            Path expected = directory.resolve(ACCEPTED_PLAN_NAME);
            if (!expected.equals(declared)) {
                throw new FixtureExecutionException(
                        STATE_INVALID, "/acceptedPlan", "受检计划路径未绑定到本次调用的执行工作区");
            }
            return new InternalFile(container, expected, "/acceptedPlan", "");
        }

        public InternalFile nodeState(FixtureTargetSlot slot, BuildNodeType type, String nodeId) {
            // 使用声明槽位计算的令牌与固定枚举；计划及状态中的文本不参与路径定位。
            String field = "/nodes/" + slot.token() + "/" + type.name();
            String context = nodeId == null ? "" : "，节点：" + nodeId;
            return new InternalFile(container, directory.resolve(nodeStatePath(slot, type)), field, context);
        }
    }

    public static final class InternalFile {
        private final Path container;
        private final Path path;
        private final String field;
        private final String context;

        InternalFile(Path container, Path path, String field, String context) {
            this.container = container;
            this.path = path;
            this.field = field;
            this.context = context;
        }

        public Path path() {
            return path;
        }

        Path container() {
            return container;
        }

        String field() {
            return field;
        }

        String context() {
            return context;
        }

        public void requireBinding(Path actual) {
            if (!path.equals(actual)) {
                throw invalid("内部文件路径与声明的归属不符");
            }
        }

        public byte[] read(String code) {
            try {
                rejectLinks();
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    return Files.readAllBytes(path);
                }
            } catch (IOException | SecurityException exception) {
                throw failure(code, "无法读取内部文件");
            }
            throw failure(code, "内部文件缺失或不是普通文件");
        }

        public void publish(byte[] bytes) {
            try {
                rejectLinks();
                Files.createDirectories(path.getParent());
                if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw invalid("内部输出已存在或无法确认写入位置");
                }
                Path temporary = Files.createTempFile(path.getParent(), "allinmc-fixture-", ".tmp");
                try {
                    Files.write(temporary, bytes);
                    // 只允许同目录原子发布；无法原子移动时不退回普通写入。
                    Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE);
                    temporary = null;
                } finally {
                    if (temporary != null) {
                        Files.deleteIfExists(temporary);
                    }
                }
            } catch (IOException | SecurityException | UnsupportedOperationException exception) {
                throw invalid("无法原子发布内部文件");
            }
        }

        public FixtureExecutionException invalid(String message) {
            return failure(STATE_INVALID, message);
        }

        private FixtureExecutionException failure(String code, String message) {
            return new FixtureExecutionException(code, field, message + context);
        }

        void rejectLinks() {
            // 只约束插件自己的目录；外层构建目录仍由用户声明。
            for (Path current = path; current.startsWith(container); current = current.getParent()) {
                if (Files.isSymbolicLink(current)) {
                    throw invalid("内部文件或执行目录不能使用符号链接");
                }
            }
        }
    }
}
