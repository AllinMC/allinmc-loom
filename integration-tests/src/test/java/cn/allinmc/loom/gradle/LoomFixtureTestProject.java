package cn.allinmc.loom.gradle;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import groovy.json.JsonSlurper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.gradle.testkit.runner.GradleRunner;

final class LoomFixtureTestProject {
    static final String BUILD_TASK = "loomBuildFixture";
    static final String CHECK_TASK = "loomCheckFixturePlan";
    static final String EXECUTION_DIR = "build/allinmc-loom/fixture-execution";
    private static final String PLAN_DIR = "build/allinmc-loom/plans";
    private static final String INPUT = "fixtures/allinmc-loom.planner.json";
    private static final String RESOURCE = "/fixtures/planner-input-valid.json";
    private static final Set<String> STATE_FIELDS = Set.of("planId", "planSha256", "slotToken", "minecraftVersion",
            "loaderId", "type", "nodeId", "target", "status", "blockedBy", "fixtureResultSha256");

    private LoomFixtureTestProject() {
    }

    enum NodeType {
        RESOLVE_DATABASE,
        RESOLVE_MAPPING,
        RESOLVE_SOURCE_OVERLAY,
        RESOLVE_MINECRAFT_ARTIFACTS,
        RESOLVE_LOADER_ARTIFACTS,
        PREPARE_DEVELOPMENT_CLASSPATH,
        COMPILE,
        PROCESS_RESOURCES,
        PROCESS_MIXINS,
        REMAP,
        PACKAGE,
        VERIFY
    }

    static void writeSettings(Path projectDir, String includes) throws IOException {
        Files.createDirectories(projectDir);
        Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'fixture-execution'\n" + includes);
    }

    static void writeBuild(Path projectDir, String fixture, List<String> versions, String extra) throws IOException {
        Path fixtureFile = projectDir.resolve(INPUT);
        Files.createDirectories(fixtureFile.getParent());
        Files.writeString(fixtureFile, fixture);
        StringBuilder script = new StringBuilder("plugins { id 'cn.allinmc.loom' }\nloom {\n    planner {\n");
        for (String version : versions) {
            script.append("        target('").append(version).append("', 'fabric')\n");
        }
        script.append("    }\n}\n").append(extra);
        Files.writeString(projectDir.resolve("build.gradle"), script);
    }

    static String validFixture() throws IOException {
        try (InputStream input = LoomFixtureTestProject.class.getResourceAsStream(RESOURCE)) {
            if (input == null) {
                throw new IOException("找不到测试资源：" + RESOURCE);
            }
            return new String(input.readAllBytes(), UTF_8).replace("\r\n", "\n");
        }
    }

    static GradleRunner runner(Path projectDir, String... arguments) {
        List<String> args = new ArrayList<>(List.of(arguments));
        args.addAll(List.of("--offline", "--no-build-cache", "--console=plain"));
        return GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath().withArguments(args);
    }

    static String nodeTask(String version, NodeType type) {
        return "loomFixtureNode_" + slotToken(version) + "_" + type.name();
    }

    private static String slotToken(String version) {
        byte[] prefix = "AICL-FIXTURE-SLOT-v1".getBytes(US_ASCII);
        byte[] versionBytes = version.getBytes(UTF_8);
        byte[] loaderBytes = "fabric".getBytes(UTF_8);
        return "slot-v1-" + sha256(ByteBuffer.allocate(prefix.length + 2 * Integer.BYTES
                        + versionBytes.length + loaderBytes.length).put(prefix)
                .putInt(versionBytes.length).put(versionBytes).putInt(loaderBytes.length).put(loaderBytes).array());
    }

    static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("Java 应支持 SHA-256", exception);
        }
    }

    static List<Path> regularFiles(Path root) throws IOException {
        if (Files.notExists(root)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).sorted().toList();
        }
    }

    static List<String> planIds(Path projectDir) throws IOException {
        return regularFiles(projectDir.resolve(PLAN_DIR)).stream()
                .filter(file -> file.getFileName().toString().equals("build-plan.json"))
                .map(file -> file.getParent().getFileName().toString())
                .toList();
    }

    static Workspace onlyWorkspace(Path projectDir) throws IOException {
        List<String> ids = planIds(projectDir);
        assertEquals(1, ids.size(), "一次调用应生成一个有工作区标识的计划");
        return workspace(projectDir, ids.get(0));
    }

    static Workspace workspace(Path projectDir, String id) throws IOException {
        Path directory = projectDir.resolve(EXECUTION_DIR).resolve(id);
        Path plan = projectDir.resolve(PLAN_DIR).resolve(id).resolve("build-plan.json");
        Path accepted = directory.resolve("accepted-plan.json");
        assertTrue(Files.isRegularFile(accepted), "检查任务应发布该调用的受检计划：" + accepted);
        assertArrayEquals(Files.readAllBytes(plan), Files.readAllBytes(accepted), "受检计划必须保留原计划字节");
        Map<?, ?> envelope = readObject(accepted);
        assertEquals(id, envelope.get("planId"), "受检计划的调用标识应等于工作区目录名");
        String digest = assertInstanceOf(String.class, envelope.get("planSha256"), "计划应声明正文摘要");
        assertTrue(digest.matches("[0-9a-f]{64}"), "计划摘要应为小写 SHA-256");
        return new Workspace(directory, id, digest, assertInstanceOf(Map.class, envelope.get("content"), "计划正文应为对象"));
    }

    private static Map<?, ?> readObject(Path file) throws IOException {
        return assertInstanceOf(Map.class, new JsonSlurper().parseText(Files.readString(file)), "应为 JSON 对象：" + file);
    }

    record Workspace(Path directory, String id, String planSha256, Map<?, ?> content) {
        Path statePath(String version, NodeType type) {
            return directory.resolve("nodes").resolve(slotToken(version)).resolve(type.name() + ".json");
        }

        void assertStateFiles(List<String> versions) throws IOException {
            List<Path> expected = versions.stream()
                    .flatMap(version -> Arrays.stream(NodeType.values()).map(type -> statePath(version, type)))
                    .sorted().toList();
            assertEquals(expected, regularFiles(directory.resolve("nodes")), "只应在各声明槽位发布全部十二种状态且无额外文件");
        }

        List<?> planItems(String field) {
            return assertInstanceOf(List.class, content.get(field), "计划字段应为数组：" + field);
        }

        String nodeId(String version, NodeType type) {
            Map<?, ?> node = findNode(version, type);
            assertNotNull(node, "计划应存在该目标的节点：" + version + " / " + type);
            return assertInstanceOf(String.class, node.get("id"), "计划节点应有标识");
        }

        NodeState state(String version, NodeType type) throws IOException {
            Path file = statePath(version, type);
            assertTrue(Files.isRegularFile(file), "应存在节点状态文件：" + file);
            Map<?, ?> state = readObject(file);
            String label = "：" + version + " / " + type;
            assertEquals(STATE_FIELDS, state.keySet(), "状态应仅含规格指定的字段" + label);
            assertEquals(id, state.get("planId"), "状态应来自同一调用" + label);
            assertEquals(planSha256, state.get("planSha256"), "状态应属于同一计划" + label);
            assertEquals(slotToken(version), state.get("slotToken"), "状态应属于当前槽位" + label);
            assertEquals(version, state.get("minecraftVersion"), "状态应保留 Minecraft 版本" + label);
            assertEquals("fabric", state.get("loaderId"), "状态应保留 Loader 标识" + label);
            assertEquals(type.name(), state.get("type"), "状态应保留节点类型" + label);
            String status = assertInstanceOf(String.class, state.get("status"), "状态应为字符串" + label);
            Map<?, ?> node = findNode(version, type);
            assertEquals(node == null, "NOT_PLANNED".equals(status), "仅未计划的节点应记录为 NOT_PLANNED" + label);
            if (node == null) {
                assertNull(state.get("nodeId"), "未计划的节点不应带标识" + label);
                assertNull(state.get("target"), "未计划的节点不应带解析目标" + label);
            } else {
                assertEquals(node.get("id"), state.get("nodeId"), "状态应保留实际节点标识" + label);
                assertEquals(node.get("target"), state.get("target"), "状态应保留计划中的完整目标元组" + label);
            }
            Object digest = state.get("fixtureResultSha256");
            return new NodeState(status, assertInstanceOf(List.class, state.get("blockedBy"), "阻断者应为数组" + label),
                    digest == null ? null : assertInstanceOf(String.class, digest, "演练结果摘要应为字符串" + label));
        }

        private Map<?, ?> findNode(String version, NodeType type) {
            Map<?, ?> found = null;
            for (Object item : planItems("nodes")) {
                Map<?, ?> node = assertInstanceOf(Map.class, item, "计划节点应为对象");
                Map<?, ?> target = assertInstanceOf(Map.class, node.get("target"), "计划目标应为对象");
                if (version.equals(target.get("minecraftVersion")) && "fabric".equals(target.get("loaderId"))
                        && type.name().equals(node.get("type"))) {
                    assertNull(found, "同一槽位和类型只能匹配一个计划节点");
                    found = node;
                }
            }
            return found;
        }
    }

    record NodeState(String status, List<?> blockedBy, String fixtureResultSha256) {
    }
}
