package cn.allinmc.loom.gradle;

import static cn.allinmc.loom.gradle.LoomFixtureTestProject.EXECUTION_DIR;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.nodeTask;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.planIds;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.regularFiles;
import static cn.allinmc.loom.gradle.LoomFixtureTestProject.validFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import cn.allinmc.loom.gradle.LoomFixtureTestProject.NodeType;
import cn.allinmc.loom.gradle.LoomFixtureTestProject.Workspace;
import groovy.json.JsonOutput;
import groovy.json.JsonSlurper;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;

/** 用真实 WorkAction 的文件事件与异步 TestKit 调用会合，不以等待时长判定并发。 */
final class LoomFixtureWorkerRendezvous implements AutoCloseable {
    static final List<String> VERSIONS = List.of("1.20.1", "1.21.1");
    static final String RECORD_NODES = """
            tasks.withType(cn.allinmc.loom.gradle.internal.fixture.LoomFixtureNodeTask).configureEach {
                fixtureProbe.set('RECORD')
            }
            """;
    private static final Duration TIMEOUT = Duration.ofSeconds(120);
    private static final long POLL_MILLIS = 25;

    private final List<Scope> scopes = new ArrayList<>();
    private final List<Run> runs = new ArrayList<>();
    private final ExecutorService executor = Executors.newCachedThreadPool(action -> {
        Thread thread = new Thread(action, "fixture-worker-testkit");
        thread.setDaemon(true);
        return thread;
    });

    Scope watch(Path projectDir, List<Candidate> candidates) throws IOException {
        var scope = new Scope(projectDir, Set.copyOf(planIds(projectDir)), List.copyOf(candidates));
        scopes.add(scope);
        return scope;
    }

    Run start(String label, GradleRunner runner, boolean succeeds) {
        var run = new Run(label, executor.submit(() -> succeeds ? runner.build() : runner.buildAndFail()));
        runs.add(run);
        return run;
    }

    <T> T await(String event, Observation<T> observation, Predicate<T> reached) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        do {
            T current = observation.read();
            if (reached.test(current)) {
                return current;
            }
            for (Run run : runs) {
                if (run.future().isDone()) {
                    return fail("等待 " + event + " 时构建过早退出：" + run.label() + "\n" + run.result().getOutput());
                }
            }
            TimeUnit.MILLISECONDS.sleep(POLL_MILLIS);
        } while (System.nanoTime() < deadline);
        return fail("等待文件事件超时：" + event + "；候选及事件：" + describe());
    }

    private List<String> describe() throws IOException {
        List<String> observations = new ArrayList<>();
        for (Scope scope : scopes) {
            observations.add(scope.projectDir() + "（跳过调用 " + scope.previousIds() + "） " + scope.candidates()
                    + "，发现 " + scope.probes());
        }
        return observations;
    }

    @Override
    public void close() throws IOException, InterruptedException {
        executor.shutdown();
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        try {
            while (!executor.isTerminated() && System.nanoTime() < deadline) {
                for (Scope scope : scopes) {
                    for (Probe probe : scope.probes()) {
                        if (probe.entered() && !probe.finished()) {
                            probe.release();
                        }
                    }
                }
                executor.awaitTermination(POLL_MILLIS, TimeUnit.MILLISECONDS);
            }
            assertTrue(executor.isTerminated(), "放行候选后构建仍未退出：" + describe());
        } finally {
            if (!executor.isTerminated()) {
                executor.shutdownNow();
            }
        }
    }

    static String fixture(List<String> versions, boolean snapshotParallel, int snapshotWorkers, int snapshotProcesses,
            boolean noBackend) throws IOException {
        Map<String, Object> root = object(new JsonSlurper().parseText(validFixture()));
        Map<String, Object> snapshot = object(root.get("snapshot"));
        Map<String, Object> execution = object(snapshot.get("execution"));
        execution.put("parallel", snapshotParallel);
        execution.put("maxWorkers", snapshotWorkers);
        execution.put("maxProcesses", snapshotProcesses);
        snapshot.put("execution", execution);
        snapshot.put("targets", versions.stream().map(v -> Map.of("minecraftVersion", v, "loader", "fabric")).toList());
        root.put("snapshot", snapshot);
        if (noBackend) {
            Map<String, Object> policy = object(root.get("policy"));
            policy.put("requireBackend", false);
            policy.put("requiredBackendCapabilities", List.of());
            root.put("policy", policy);
            List<?> inputs = assertInstanceOf(List.class, root.get("targetInputs"), "fixture 应声明目标输入");
            root.put("targetInputs", inputs.stream().map(input -> {
                Map<String, Object> target = object(input);
                target.put("backend", null);
                return target;
            }).toList());
        }
        return JsonOutput.toJson(root);
    }

    private static Map<String, Object> object(Object value) {
        Map<?, ?> source = assertInstanceOf(Map.class, value, "fixture 字段应为 JSON 对象");
        Map<String, Object> copy = new LinkedHashMap<>();
        source.forEach((key, member) -> copy.put(assertInstanceOf(String.class, key, "JSON 对象键应为字符串"), member));
        return copy;
    }

    static void assertOutcome(BuildResult result, String taskPath, TaskOutcome expected) {
        BuildTask task = result.task(taskPath);
        assertNotNull(task, () -> "预期任务应实际执行：" + taskPath + "\n" + result.getOutput());
        assertEquals(expected, task.getOutcome(), "Gradle 任务结果不符：" + taskPath);
    }

    static void assertProbeRecords(Workspace workspace, List<String> versions, List<Candidate> held) throws IOException {
        List<Path> expected = new ArrayList<>();
        for (String version : versions) {
            for (NodeType type : NodeType.values()) {
                String status = workspace.state(version, type).status();
                if (!"SUCCEEDED".equals(status) && !"FAILED".equals(status)) {
                    continue;
                }
                var candidate = new Candidate(version, type);
                Path directory = workspace.directory().resolve(candidate.relativeProbeDir());
                Path task = directory.resolve("task");
                Path entered = directory.resolve("entered");
                Path finished = directory.resolve("finished");
                assertIsolation(type, readIdentity(task), readIdentity(entered), directory);
                assertTrue(Files.isRegularFile(finished), "Worker 应完成实际工作：" + directory);
                expected.addAll(List.of(task, entered, finished));
                if (held.contains(candidate)) {
                    expected.add(directory.resolve("release"));
                }
            }
        }
        assertEquals(expected.stream().sorted().toList(), regularFiles(workspace.directory().resolve("probes")),
                "只有实际提交且完成的 Worker 才应有一组证据：" + workspace.directory());
    }

    private static List<String> readIdentity(Path file) throws IOException {
        assertTrue(Files.isRegularFile(file), "应有进程与类加载证据：" + file);
        List<String> identity = Files.readAllLines(file);
        assertEquals(2, identity.size(), "探针应恰好写两行：" + file);
        assertTrue(identity.get(0).matches("[1-9][0-9]*"), "首行应为实际进程标识：" + file);
        assertFalse(identity.get(1).isBlank(), "次行应为非空的类定义标记：" + file);
        return identity;
    }

    private static void assertIsolation(NodeType type, List<String> task, List<String> worker, Path directory) {
        switch (type) {
            case COMPILE -> assertNotEquals(task.get(0), worker.get(0), "编译 Worker 必须在不同进程中工作：" + directory);
            case RESOLVE_MAPPING -> {
                assertEquals(task.get(0), worker.get(0), "映射 Worker 必须留在任务进程：" + directory);
                assertNotEquals(task.get(1), worker.get(1), "映射 Worker 必须使用不同的类定义：" + directory);
            }
            default -> assertEquals(task, worker, "普通 Worker 必须共享任务进程和类定义：" + directory);
        }
    }

    @FunctionalInterface
    interface Observation<T> {
        T read() throws IOException;
    }

    record Candidate(String version, NodeType type) {
        String task() {
            return nodeTask(version, type);
        }

        String relativeProbeDir() {
            String task = task();
            String slot = task.substring("loomFixtureNode_".length(), task.length() - type.name().length() - 1);
            return "probes/" + slot + "/" + type.name();
        }
    }

    record Probe(Path workspace, Candidate candidate) {
        Path flag(String name) {
            return workspace.resolve(candidate.relativeProbeDir()).resolve(name);
        }

        String id() {
            return workspace.getFileName().toString();
        }

        boolean entered() {
            return Files.isRegularFile(flag("entered"));
        }

        boolean finished() {
            return Files.isRegularFile(flag("finished"));
        }

        void assertHeld() {
            assertTrue(entered(), "WorkAction 应已实际进入：" + this);
            assertFalse(Files.exists(flag("release")), "候选应尚未放行：" + this);
            assertFalse(finished(), "尚未放行的 WorkAction 不得已完成：" + this);
        }

        void release() throws IOException {
            try {
                Files.createFile(flag("release"));
            } catch (FileAlreadyExistsException ignored) {
                // 测试断言失败后的清理可以重复放行。
            }
        }

        @Override
        public String toString() {
            return id() + "/" + candidate.task() + "{进入=" + entered() + ", 完成=" + finished() + "}";
        }
    }

    record Scope(Path projectDir, Set<String> previousIds, List<Candidate> candidates) {
        List<Probe> probes() throws IOException {
            Path root = projectDir.resolve(EXECUTION_DIR);
            try (var children = Files.list(root)) {
                return children.sorted()
                        .filter(path -> !previousIds.contains(path.getFileName().toString()))
                        .filter(path -> Files.isRegularFile(path.resolve("accepted-plan.json")))
                        .flatMap(path -> candidates.stream().map(candidate -> new Probe(path, candidate)))
                        .toList();
            } catch (NoSuchFileException ignored) {
                return List.of();
            }
        }

        List<Probe> entered() throws IOException {
            return probes().stream().filter(Probe::entered).toList();
        }
    }

    record Run(String label, Future<BuildResult> future) {
        BuildResult result() throws InterruptedException {
            try {
                return future.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            } catch (ExecutionException exception) {
                throw new AssertionError("TestKit 执行失败：" + label, exception.getCause());
            } catch (TimeoutException exception) {
                throw new AssertionError("等待 TestKit 构建结束超时：" + label, exception);
            }
        }
    }
}
