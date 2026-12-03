package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import cn.allinmc.loom.engine.internal.schema.PathSchemas;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.TestInstance;

@DisplayName("Planner fixture v1 的离线 Schema 契约")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PlannerFixtureSchemaTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String UUID = "123e4567-e89b-12d3-a456-426614174000";

    private JsonSchema schema;
    private ObjectNode validFixture;

    @BeforeAll
    void loadPackagedSchemaAndValidateBaseline() throws IOException {
        try (var input = PlannerFixtureSchemaTest.class.getResourceAsStream("/planner-input.schema.json")) {
            assertNotNull(input, "引擎类路径根应包含 planner-input.schema.json，不能回退到源码目录");
            schema = PathSchemas.compile(JSON.readTree(input));
        }
        try (var input = PlannerFixtureSchemaTest.class.getResourceAsStream("/fixtures/planner-input-valid.json")) {
            assertNotNull(input, "类路径应包含 planner-input-valid.json，不能回退到源码目录");
            JsonNode fixture = JSON.readTree(input);
            assertTrue(fixture.isObject(), "合法 fixture 必须是 JSON 对象");
            validFixture = (ObjectNode) fixture;
        }
        assertValid(validFixture);
    }

    @Test
    @DisplayName("合法 fixture 应覆盖快照、数据库、目标输入、Java 可用性和策略五个 Planner 输入分区")
    void acceptsCompletePlannerFixture() {
        assertValid(validFixture);
        assertTrue(validFixture.path("snapshot").isObject(), "合法 fixture 必须包含 snapshot 对象");
        assertTrue(validFixture.path("database").isObject(), "合法 fixture 必须包含 database 对象");
        assertTrue(validFixture.path("targetInputs").isArray(), "合法 fixture 必须包含 targetInputs 数组");
        assertTrue(validFixture.path("javaAvailability").isObject(), "合法 fixture 必须包含 javaAvailability 对象");
        assertTrue(validFixture.path("policy").isObject(), "合法 fixture 必须包含 policy 对象");
    }

    @Test
    @DisplayName("fixture 记录必须为 unverified，即使策略允许 stable")
    void databaseRecordStatusMustBeUnverifiedRegardlessOfPolicy() {
        ObjectNode document = replacing("/policy/allowedStatuses",
                List.of("experimental", "preview", "stable", "deprecated", "unsupported"));
        assertObject(document, "/policy").put("allowUnverified", false);
        assertValid(document);

        assertObject(document, "/database/records/0").put("status", "stable");
        assertRejected(document, "即使策略允许 stable，fixture 记录也不能声明 stable");
    }

    @Test
    @DisplayName("合法资源 fixture 应真实覆盖非空 provenance，输入不得携带时间字段")
    void acceptsNonEmptyProvenanceProjection() {
        JsonNode provenance = validFixture.at("/database/records/0/provenance");
        assertTrue(provenance.isArray() && !provenance.isEmpty(), "合法 fixture 必须包含非空 provenance");
        assertTrue(provenance.get(0).path("sourceUri").asText().startsWith("fixture://"), "provenance URI 应使用稳定 fixture URI");
        assertFalse(provenance.get(0).has("generatedAt"), "loader 固定注入的时间不得进入输入");
        assertValid(validFixture);
    }

    @Test
    @DisplayName("fqcn 字段必须存在但允许显式 null")
    void fqcnIsRequiredButNullable() {
        assertValid(replacing("/targetInputs/0/overlay/selected/0/fqcn", null));
        assertRejected(
                removing("/targetInputs/0/overlay/selected/0", "fqcn"),
                "缺少 fqcn 字段");
    }

    @Test
    @DisplayName("数据库与记录 Schema、评分和 Loader 列表约束应被执行")
    void enforcesStablePlannerConstants() {
        assertRejected(replacing("/database/schema", 2), "数据库 Schema 版本必须为 1");
        assertRejected(replacing("/database/records/0/schema", 2), "记录 Schema 版本必须为 1");
        assertRejected(replacing("/targetInputs/0/mapping/selectedScore", -1), "评分不得为负数");
        ArrayNode duplicateLoaders = JSON.createArrayNode().add("fabric").add("fabric");
        assertRejected(replacing("/snapshot/loaders", duplicateLoaders), "Loader 列表不得重复");
    }

    @Test
    @DisplayName("映射 providerId 与 mappingVersion 应遵循 loader 的稳定 ID 约束")
    void enforcesLoaderStableMappingIds() {
        assertValid(replacing("/targetInputs/0/mapping/selection/mappingVersion", "2026-11-18"));
        assertRejected(
                replacing("/targetInputs/0/mapping/selection/providerId", "provider/id"),
                "providerId 不得包含路径分隔符");
        assertRejected(
                replacing("/targetInputs/0/mapping/selection/mappingVersion", "mapping version"),
                "mappingVersion 不得包含空格");
        assertRejected(
                replacing(
                        "/targetInputs/0/mapping/selection/mappingVersion",
                        "fixture-" + UUID),
                "mappingVersion 不得包含 UUID");
    }

    @Test
    @DisplayName("可省略后端的目标仍应被 Schema 接受，null 不能被误判为缺少目标输入")
    void acceptsExplicitNullBackend() {
        assertValid(replacing("/targetInputs/0/backend", null));
    }

    @TestFactory
    @DisplayName("顶层缺字段或加入未知字段时均应被拒绝")
    Stream<DynamicTest> rejectsMissingAndUnknownTopLevelProperties() {
        Stream<DynamicTest> missing = Stream.of(
                "schemaVersion", "snapshot", "database", "targetInputs", "javaAvailability", "policy")
                .map(field -> dynamicTest("删除顶层必填字段 " + field, () ->
                        assertRejected(removing("", field), "缺少顶层字段 " + field)));
        DynamicTest unknown = dynamicTest("加入顶层未知字段 unknown", () ->
                assertRejected(adding("", "unknown", JSON.getNodeFactory().booleanNode(true)), "顶层未知字段 unknown"));
        return Stream.concat(missing, Stream.of(unknown));
    }

    @TestFactory
    @DisplayName("五个输入分区及其关键嵌套对象均应拒绝未知字段")
    Stream<DynamicTest> rejectsUnknownPropertiesInsidePlannerSections() {
        List<String> pointers = List.of(
                "/snapshot", "/snapshot/execution", "/snapshot/mappings", "/snapshot/sources", "/snapshot/cache",
                "/database", "/database/records/0", "/database/records/0/java", "/targetInputs/0",
                "/targetInputs/0/mapping", "/targetInputs/0/mapping/selection",
                "/targetInputs/0/mapping/transformationPath/0", "/targetInputs/0/overlay",
                "/targetInputs/0/overlay/selected/0", "/targetInputs/0/backend", "/javaAvailability", "/policy");
        return pointers.stream().map(pointer -> dynamicTest("未知字段应在 " + pointer + " 被拒绝", () ->
                assertRejected(
                        adding(pointer, "unknown", JSON.getNodeFactory().booleanNode(true)),
                        "未知字段 " + pointer + "/unknown")));
    }

    @TestFactory
    @DisplayName("fixture 不得携带机器绝对路径")
    Stream<DynamicTest> rejectsAbsolutePaths() {
        Stream<DynamicTest> roots = Stream.of(
                "/home/runner/project/src/main/java",
                "C:\\workspace\\allinmc\\src\\main\\java",
                "\\\\server\\share\\src")
                .map(path -> dynamicTest("绝对路径 " + path + " 应被拒绝", () ->
                        assertRejected(replacing("/snapshot/sources/roots/0", path), "绝对路径 " + path)));
        Stream<DynamicTest> overlayPaths = Stream.of(
                dynamicTest("Overlay 逻辑路径中的绝对路径应被拒绝", () -> assertRejected(
                        replacing("/targetInputs/0/overlay/selected/0/logicalPath", "/tmp/Main.java"),
                        "Overlay 逻辑路径含绝对路径")),
                dynamicTest("Overlay 根身份中的绝对路径应被拒绝", () -> assertRejected(
                        replacing("/targetInputs/0/overlay/selected/0/rootIdentity", "C:\\workspace\\shared"),
                        "Overlay 根身份含绝对路径")));
        return Stream.concat(roots, overlayPaths);
    }

    @TestFactory
    @DisplayName("逻辑身份不得携带随机 UUID 或调用级工作区标识")
    Stream<DynamicTest> rejectsUuidLikeIdentifiers() {
        return Stream.of(
                "/database/snapshotId",
                "/database/records/0/id",
                "/targetInputs/0/recordId",
                "/targetInputs/0/overlay/targetId",
                "/targetInputs/0/mapping/selection/providerId")
                .map(pointer -> dynamicTest("字段 " + pointer + " 不应接受 UUID", () ->
                        assertRejected(replacing(pointer, UUID), "UUID " + pointer)));
    }

    @TestFactory
    @DisplayName("生成时间、随机时间字符串和工作区字段均不得进入可重放 fixture")
    Stream<DynamicTest> rejectsTimeAndInvocationMetadata() {
        return Stream.of(
                dynamicTest("database.generatedAt 应被拒绝", () -> assertRejected(
                        adding("/database", "generatedAt", JSON.getNodeFactory().textNode("2026-11-18T00:00:00Z")),
                        "数据库生成时间")),
                dynamicTest("snapshot.generatedAt 应被拒绝", () -> assertRejected(
                        adding("/snapshot", "generatedAt", JSON.getNodeFactory().textNode("2026-11-18T00:00:00Z")),
                        "快照生成时间")),
                dynamicTest("provenance.generatedAt 应被拒绝", () -> assertRejected(
                        adding(
                                "/database/records/0/provenance/0",
                                "generatedAt",
                                JSON.getNodeFactory().textNode("2026-11-18T00:00:00Z")),
                        "来源生成时间")),
                dynamicTest("顶层 workspaceId 应被拒绝", () -> assertRejected(
                        adding("", "workspaceId", JSON.getNodeFactory().textNode("fixture-workspace")), "调用级工作区标识")),
                dynamicTest("顶层 planId 应被拒绝", () -> assertRejected(
                        adding("", "planId", JSON.getNodeFactory().textNode("fixture-plan")), "调用级计划标识")));
    }

    @TestFactory
    @DisplayName("数据库、映射和 Overlay 的 SHA-256 摘要必须是 64 位小写十六进制")
    Stream<DynamicTest> rejectsMalformedDigests() {
        List<String> pointers = List.of(
                "/database/contentSha256",
                "/targetInputs/0/mapping/selection/contentSha256",
                "/targetInputs/0/overlay/contentSha256",
                "/targetInputs/0/overlay/selected/0/sha256");
        List<Object> invalid = Arrays.asList("A".repeat(64), "a".repeat(63), "a".repeat(65), "g".repeat(64), 17, null);
        return pointers.stream().flatMap(pointer -> invalid.stream().map(value -> dynamicTest(
                pointer + " 的非法摘要值 " + String.valueOf(value), () ->
                        assertRejected(replacing(pointer, value), "错误摘要 " + pointer))));
    }

    @Test
    @DisplayName("整数、布尔值、数组和对象的相近类型均应被拒绝")
    void rejectsWrongPlannerSectionTypes() {
        assertRejected(replacing("/schemaVersion", "1"), "schemaVersion 字符串");
        assertRejected(replacing("/snapshot/execution/parallel", "true"), "parallel 字符串");
        assertRejected(replacing("/javaAvailability/hostJava", 17.5), "hostJava 小数");
        assertRejected(replacing("/policy/allowedStatuses", "unverified"), "allowedStatuses 字符串");
        assertRejected(replacing("/targetInputs", JSON.createObjectNode()), "targetInputs 对象");
    }

    private ObjectNode adding(String pointer, String field, JsonNode value) {
        ObjectNode copy = validFixture.deepCopy();
        ObjectNode object = assertObject(copy, pointer);
        object.set(field, value);
        return copy;
    }

    private ObjectNode removing(String pointer, String field) {
        ObjectNode copy = validFixture.deepCopy();
        ObjectNode object = assertObject(copy, pointer);
        assertNotNull(object.remove(field), "测试 fixture 必须存在待删除字段：" + pointer + "/" + field);
        return copy;
    }

    private ObjectNode replacing(String pointer, Object value) {
        ObjectNode copy = validFixture.deepCopy();
        JsonPointer path = JsonPointer.compile(pointer);
        assertFalse(copy.at(path).isMissingNode(), "测试 fixture 必须存在待替换字段：" + pointer);
        JsonNode replacement = JSON.valueToTree(value);
        JsonNode parent = copy.at(path.head());
        if (parent instanceof ArrayNode array) {
            array.set(path.last().getMatchingIndex(), replacement);
        } else {
            assertObject(copy, path.head().toString()).set(path.last().getMatchingProperty(), replacement);
        }
        return copy;
    }

    private ObjectNode assertObject(JsonNode root, String pointer) {
        return (ObjectNode) root.at(pointer);
    }

    private void assertValid(JsonNode document) {
        assertTrue(
                schema.validate(document).isEmpty(),
                () -> "合法 Planner fixture 不应被 Schema 拒绝：" + schema.validate(document));
    }

    private void assertRejected(JsonNode document, String change) {
        assertTrue(!schema.validate(document).isEmpty(), () -> "Schema 不应放过：" + change);
    }
}
