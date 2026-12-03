package cn.allinmc.loom.engine;

import static cn.allinmc.loom.engine.BuildDagBuilderFixture.INPUTS;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.MC;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.OTHER;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.Target;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.backend;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.request;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import cn.allinmc.loom.engine.internal.schema.PathSchemas;
import cn.allinmc.loom.model.BuildDagResult;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildPlanResult;
import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.JavaAvailability;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.MappingResolutionDecision;
import cn.allinmc.loom.model.PlannerPolicy;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.PlannerTargetInput;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 仅校验构建计划的 JSON 形状；不验证摘要算法、节点引用或拓扑顺序的正确性。 */
@DisplayName("构建计划 v1 的离线 Schema 契约")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BuildPlanSchemaTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REQUESTED = "/content/requestedTargets/0";
    private static final String RESOLVED = "/content/resolvedTargets/0";
    private static final String SKIPPED = "/content/skippedTargets/0";
    private static final String EXCLUDED = "/content/excludedTargets/0";
    private static final String NODE = "/content/nodes/0";
    private static final String EDGE = "/content/edges/0";
    private static final String DIAGNOSTIC = "/content/diagnostics/0";
    private static final String JAVA = RESOLVED + "/java";
    private static final String MAPPING = RESOLVED + "/mapping";
    private static final List<String> CONTENT_ARRAYS = List.of("requestedTargets", "resolvedTargets", "skippedTargets",
            "excludedTargets", "nodes", "edges", "topologicalOrder", "diagnostics");

    private JsonSchema schema;
    private ObjectNode mixedPlan;

    @BeforeAll
    void loadPackagedSchemaAndValidateBaseline() throws IOException {
        try (var input = BuildPlanSchemaTest.class.getResourceAsStream("/build-plan.schema.json")) {
            assertNotNull(input, "引擎类路径根应包含 build-plan.schema.json，不能回退到源码目录");
            schema = PathSchemas.compile(JSON.readTree(input));
        }
        var accepted = new Target(MC, backend(true, "RESOLVE_MINECRAFT_ARTIFACTS", "RESOLVE_LOADER_ARTIFACTS",
                "PREPARE_DEVELOPMENT_CLASSPATH", "COMPILE", "PROCESS_RESOURCES", "PROCESS_MIXINS", "REMAP", "PACKAGE", "VERIFY"));
        var excluded = new Target(OTHER, backend(false, "COMPILE"));
        var skipped = new Target("fixture-skipped", null);
        var allRequired = new BuildNode.Inputs(INPUTS.database(), INPUTS.overlaySha256(),
                new JavaRoleRequirements(17, 11, 21, 8), INPUTS.javaAvailability());
        mixedPlan = buildJson(request(allRequired, PlannerPolicy.defaultPolicy(), accepted, skipped, excluded), "Plan-1._fixture");
        // 负例共用已通过校验的起点；每次只改一处，不能借原计划的其他错误通过断言。
        assertValid(mixedPlan);
    }

    @Test
    @DisplayName("空请求的真实计划应保留全部空数组，并允许单字符调用标识")
    void acceptsEmptyPlan() throws IOException {
        var plan = buildJson(request(), "9");
        assertValid(plan);
        for (String key : CONTENT_ARRAYS) {
            assertEquals(JSON.createArrayNode(), plan.at("/content/" + key), "空请求应保留数组：" + key);
        }
    }

    @Test
    @DisplayName("合法节点、直接边、完整目标身份和两类分组诊断应出现在已通过校验的计划中")
    void acceptsPopulatedPlanWithGroupedDiagnostics() {
        for (String key : CONTENT_ARRAYS) {
            var array = assertInstanceOf(ArrayNode.class, mixedPlan.at("/content/" + key), "应输出数组：" + key);
            assertFalse(array.isEmpty(), "混合样例必须实际覆盖：" + key);
        }
        for (String path : List.of(NODE + "/target/mappingIdentity", RESOLVED + "/backend", MAPPING,
                DIAGNOSTIC, SKIPPED + "/diagnostics/0", EXCLUDED + "/diagnostics/0")) {
            assertTrue(mixedPlan.at(path).isObject(), "样例中应有真实的嵌套对象：" + path);
        }
        for (String role : List.of("host", "compiler", "worker", "runtime")) {
            var row = mixedPlan.at(JAVA + "/" + role);
            assertTrue(row.path("required").isIntegralNumber(), "混合样例的版本要求应是整数：" + role);
            var available = row.path("available");
            if (role.equals("host")) {
                assertTrue(available.isIntegralNumber(), "主机可用版本应是一个整数");
            } else {
                assertTrue(available.isArray() && !available.isEmpty(), "混合样例应含可用版本候选：" + role);
                available.forEach(version -> assertTrue(version.isIntegralNumber(), "候选版本应是整数：" + role));
            }
        }
    }

    @Test
    @DisplayName("无后端、无非主机 Java 要求及未绑定记录的目标应写显式空值，而非缺键")
    void acceptsExplicitNullsAndEmptyAvailableArrays() throws IOException {
        var target = new Target(MC, null);
        var policy = new PlannerPolicy(Set.of(DatabaseStatus.STABLE), false, false, Set.of());
        var inputs = new BuildNode.Inputs(INPUTS.database(), INPUTS.overlaySha256(), new JavaRoleRequirements(17, null, null, null),
                new JavaAvailability(17, Set.of(), Set.of(), Set.of()));
        var provided = request(inputs, policy, target);
        var declared = request(target, new Target("fixture-without-record", null)).snapshot();
        var partial = new PlannerRequest(declared, provided.database(), provided.targetInputs(), provided.javaAvailability(), policy);
        var plan = buildJson(partial, "A" + "x".repeat(124) + "._-");
        assertValid(plan);
        for (String path : List.of(RESOLVED + "/backend", RESOLVED + "/target/backendId", RESOLVED + "/target/backendProfileVersion",
                NODE + "/target/backendId", NODE + "/target/backendProfileVersion", SKIPPED + "/recordId")) {
            assertTrue(plan.at(path).isNull(), "缺失的事实应保留为显式空值：" + path);
        }
        for (String role : List.of("compiler", "worker", "runtime")) {
            assertTrue(plan.at(JAVA + "/" + role + "/required").isNull(), "未要求的 Java 角色应保留空值：" + role);
            assertEquals(JSON.createArrayNode(), plan.at(JAVA + "/" + role + "/available"), "空候选集合仍须是数组：" + role);
        }
    }

    @Test
    @DisplayName("混合大小写的输入摘要应投影为小写，保留所有目标及原图节点标识和拓扑顺序")
    void normalizesMixedCaseDigestsWithoutChangingDagIdsOrOrder() throws IOException {
        var facts = new BuildNode.Inputs(new BuildNode.Database(INPUTS.database().schema(), INPUTS.database().snapshotId(),
                "A2bF".repeat(16)), "E9D1".repeat(16), INPUTS.javaRequirements(), INPUTS.javaAvailability());
        var base = request(facts, PlannerPolicy.defaultPolicy(),
                new Target(MC, backend(false, "PREPARE_DEVELOPMENT_CLASSPATH", "COMPILE")), new Target(OTHER, backend(false, "COMPILE")));
        // 两个目标使用相同映射样例；只改输入决策中选中项和评估项的内容摘要，来源证明保持一致。
        ObjectNode decision = JSON.valueToTree(base.targetInputs().get(0).mapping());
        for (String candidate : List.of("/resolution/candidate", "/evaluations/0/candidate")) {
            for (String field : List.of("/selection", "/provenance")) {
                var source = assertInstanceOf(ObjectNode.class, decision.at(candidate + field), "映射样例应包含选中身份或来源证明");
                source.put("contentSha256", "C4dA".repeat(16));
            }
        }
        var mapping = JSON.treeToValue(decision, MappingResolutionDecision.class);
        var inputs = base.targetInputs().stream().map(i -> new PlannerTargetInput(i.recordId(), mapping, i.overlay(), i.backend())).toList();
        var mixed = new PlannerRequest(base.snapshot(), base.database(), inputs, base.javaAvailability(), base.policy());
        var dag = assertInstanceOf(BuildDagResult.Success.class, BuildDagBuilder.build(mixed), "同一输入应能构建含合法目标的 B 图").dag();
        assertFalse(dag.nodes().isEmpty(), "不能通过丢弃合法目标来规避混合大小写摘要");
        var plan = buildJson(mixed, "mixed-digests");
        var resolved = plan.at("/content/resolvedTargets");
        var excluded = plan.at("/content/excludedTargets");
        var nodes = plan.at("/content/nodes");
        String expectedMapping = "c4da".repeat(16);
        assertAll("同一次请求的规范输出与 B 图透传",
                () -> assertValid(plan),
                () -> assertEquals("a2bf".repeat(16), plan.at("/content/database/contentSha256").textValue(), "数据库摘要应按原值转小写"),
                () -> assertEquals(List.of("record-" + OTHER, "record-" + MC), resolved.findValuesAsText("recordId"), "不得丢弃任何已解析记录"),
                () -> resolved.forEach(row -> assertEquals("e9d1".repeat(16), row.path("overlaySha256").textValue(), "各解析行的覆盖摘要应转小写")),
                () -> resolved.forEach(row -> assertEquals(expectedMapping, row.at("/target/mappingIdentity/contentSha256").textValue(), "解析目标的映射摘要应转小写")),
                () -> assertEquals(List.of("record-" + OTHER), excluded.findValuesAsText("recordId"), "被排除的目标仍应有记录"),
                () -> assertEquals(expectedMapping, plan.at(EXCLUDED + "/target/mappingIdentity/contentSha256").textValue(), "排除记录的映射摘要应转小写"),
                () -> nodes.forEach(row -> assertEquals(expectedMapping, row.at("/target/mappingIdentity/contentSha256").textValue(), "节点目标的映射摘要应转小写")),
                () -> assertEquals(dag.nodes().stream().map(BuildNode::id).toList(), nodes.findValuesAsText("id"), "不能用小写投影重新计算节点标识"),
                () -> assertEquals(JSON.valueToTree(dag.topologicalOrder()), plan.at("/content/topologicalOrder"), "应原样保留 B 图完整拓扑序列"));
    }

    @TestFactory
    @DisplayName("从有效计划逐键删除必填项或加入未知项，每次变异均应被拒绝")
    Stream<DynamicTest> rejectsMissingAndUnknownProperties() {
        String targetKeys = "recordId minecraftVersion loaderId loaderVersion backendId backendProfileVersion mappingIdentity";
        String identityKeys = "providerId mappingVersion sourceNamespace targetNamespace contentSha256";
        String diagnosticKeys = "code targetId fieldPath message";
        return Stream.of(
                closedObject("", "content planId planSha256"),
                closedObject("/content", "schemaVersion database " + String.join(" ", CONTENT_ARRAYS)),
                closedObject("/content/database", "schema snapshotId contentSha256"),
                closedObject(REQUESTED, "minecraftVersion loaderId"),
                closedObject(RESOLVED, "target status toolchainProfile backend java mapping overlaySha256"),
                closedObject(RESOLVED + "/target", targetKeys), closedObject(RESOLVED + "/target/mappingIdentity", identityKeys),
                closedObject(RESOLVED + "/backend", "backendId profileVersion remapRequired"),
                closedObject(JAVA, "host compiler worker runtime"),
                closedObject(JAVA + "/host", "required available"), closedObject(JAVA + "/compiler", "required available"),
                closedObject(JAVA + "/worker", "required available"), closedObject(JAVA + "/runtime", "required available"),
                closedObject(MAPPING, "resolverVersion selectionMode scorePolicyId selectedScore decisionSha256"),
                closedObject(SKIPPED, "targetId recordId diagnostics"), closedObject(SKIPPED + "/diagnostics/0", diagnosticKeys),
                closedObject(EXCLUDED, "target diagnostics"), closedObject(EXCLUDED + "/target", targetKeys),
                closedObject(EXCLUDED + "/target/mappingIdentity", identityKeys), closedObject(EXCLUDED + "/diagnostics/0", diagnosticKeys),
                closedObject(NODE, "id target type"), closedObject(NODE + "/target", targetKeys),
                closedObject(NODE + "/target/mappingIdentity", identityKeys), closedObject(EDGE, "from to reason"),
                closedObject(DIAGNOSTIC, diagnosticKeys)).flatMap(tests -> tests);
    }

    @Test
    @DisplayName("调用标识须以 ASCII 字母或数字开头，字符集和 128 字符上限均不可放宽")
    void rejectsInvalidPlanIds() {
        rejectValues("/planId", "", ".bad", "_bad", "-bad", "a/b", "a b", "a中", "a\n", "x".repeat(129), 17, null);
    }

    @ParameterizedTest(name = "摘要字段 {0} 只允许 64 位小写十六进制")
    @ValueSource(strings = {"/planSha256", "/content/database/contentSha256", RESOLVED + "/overlaySha256", MAPPING + "/decisionSha256",
            RESOLVED + "/target/mappingIdentity/contentSha256", EXCLUDED + "/target/mappingIdentity/contentSha256", NODE + "/target/mappingIdentity/contentSha256"})
    @DisplayName("计划、数据库、覆盖、映射决策与映射内容摘要都应拒绝错误格式")
    void rejectsMalformedDigests(String pointer) {
        rejectValues(pointer, "a".repeat(63), "a".repeat(65), "A".repeat(64), "g".repeat(64), "a".repeat(64) + "\n", 0, null);
    }

    @ParameterizedTest(name = "节点标识字段 {0} 应校验前缀及其后的完整摘要")
    @ValueSource(strings = {NODE + "/id", EDGE + "/from", EDGE + "/to", "/content/topologicalOrder/0"})
    @DisplayName("节点、边端点和拓扑数组只能使用带 v1 前缀的节点标识")
    void rejectsMalformedNodeIds(String pointer) {
        String hex = "a".repeat(64);
        rejectValues(pointer, hex, "v2:" + hex, "v1:" + "a".repeat(63), "v1:" + hex + "a", "v1:" + "A".repeat(64),
                "v1:" + "g".repeat(64), "v1:" + hex + "\n", 0, null);
    }

    @ParameterizedTest(name = "字段 {0} 应拒绝未声明的值 {1}")
    @CsvSource({REQUESTED + "/loaderId,FABRIC", REQUESTED + "/loaderId,quilt", RESOLVED + "/target/loaderId,unknown",
            RESOLVED + "/status,STABLE", RESOLVED + "/status,verified", MAPPING + "/selectionMode,auto", MAPPING + "/selectionMode,MANUAL",
            NODE + "/type,RUN_CLIENT", DIAGNOSTIC + "/code,AICL-PLAN-UNKNOWN",
            SKIPPED + "/diagnostics/0/code,BACKEND_CAPABILITY_MISSING", EXCLUDED + "/diagnostics/0/code,AICL-PLAN-UNKNOWN"})
    @DisplayName("加载器、数据库状态、选择模式、节点类型和各级诊断码均为封闭枚举")
    void rejectsUnknownWireEnums(String pointer, String value) {
        rejectValues(pointer, value);
    }

    @ParameterizedTest(name = "四角色中的 {0} 应区分版本要求和可用值")
    @ValueSource(strings = {"host", "compiler", "worker", "runtime"})
    @DisplayName("主机的两个值均为整数；其他角色要求可空，可用值只能是整数数组")
    void rejectsWrongJavaRoleTypes(String role) {
        String path = JAVA + "/" + role;
        rejectValues(path, 17, List.of(17), null);
        rejectValues(path + "/required", "17", 17.5, List.of(17));
        if (role.equals("host")) {
            rejectValues(path + "/required", (Object) null);
            rejectValues(path + "/available", null, "17", 17.5, List.of(17));
        } else {
            rejectValues(path + "/available", null, 17, Map.of());
            rejectValues(path + "/available/0", null, "17", 17.5);
        }
    }

    @ParameterizedTest(name = "数组 {0} 不得用空值或单个对象代替，元素也不得为空")
    @ValueSource(strings = {"/content/requestedTargets", "/content/resolvedTargets", "/content/skippedTargets", "/content/excludedTargets",
            "/content/nodes", "/content/edges", "/content/topologicalOrder", "/content/diagnostics", SKIPPED + "/diagnostics", EXCLUDED + "/diagnostics"})
    @DisplayName("正文各集合及分组诊断必须是有类型的数组")
    void rejectsNonArraysAndNullElements(String pointer) {
        rejectValues(pointer, null, Map.of());
        rejectValues(pointer + "/0", (Object) null);
    }

    @Test
    @DisplayName("版本、必填对象、可空标识、布尔开关和整数评分不接受相近类型")
    void rejectsInvalidVersionsAndScalarTypes() {
        assertRejected(JSON.createArrayNode(), "根对象被替换成数组");
        rejectValues("/content", null, List.of());
        rejectValues("/content/schemaVersion", 2, "1", null);
        rejectValues("/content/database", null, List.of());
        rejectValues("/content/database/schema", "1", null);
        rejectValues(JAVA, null, List.of());
        rejectValues(MAPPING, null, List.of());
        rejectValues(RESOLVED + "/backend", false, "null", List.of());
        rejectValues(RESOLVED + "/backend/remapRequired", "false", 0, null);
        rejectValues(RESOLVED + "/target/backendId", 0, false);
        rejectValues(RESOLVED + "/target/backendProfileVersion", 0, false);
        rejectValues(SKIPPED + "/recordId", 0, false);
        rejectValues(NODE + "/target", null, "fabric", List.of());
        rejectValues(NODE + "/target/mappingIdentity", null, "fixture");
        rejectValues(NODE + "/target/loaderVersion", null, 1);
        rejectValues(MAPPING + "/selectedScore", null, "1", 1.5);
        rejectValues(EDGE + "/reason", null, 1);
        rejectValues(DIAGNOSTIC + "/message", null, List.of());
    }

    @Test
    @DisplayName("形状正确的替代摘要和边端点可通过 Schema，不代表内容或拓扑已验证")
    void acceptsWellFormedValuesWithoutCheckingGraphSemantics() {
        assertValid(replacing("/planSha256", "0".repeat(64)));
        assertValid(replacing(EDGE + "/to", "v1:" + "0".repeat(64)));
    }

    private static ObjectNode buildJson(PlannerRequest request, String planId) throws IOException {
        var success = assertInstanceOf(BuildPlanResult.Success.class, BuildPlanBuilder.build(request, planId), "样例应能生成成功计划");
        return assertInstanceOf(ObjectNode.class, JSON.readTree(success.plan().jsonBytes()), "计划字节的根必须是对象");
    }

    private Stream<DynamicTest> closedObject(String pointer, String keys) {
        var missing = Stream.of(keys.split(" ")).map(key -> dynamicTest("删除必填字段 " + pointer + "/" + key, () -> {
            var copy = mixedPlan.deepCopy();
            var object = assertInstanceOf(ObjectNode.class, copy.at(pointer), "样例应含待测对象：" + pointer);
            assertNotNull(object.remove(key), "必须从真实样例中删除已存在的键：" + pointer + "/" + key);
            assertRejected(copy, "缺少字段 " + pointer + "/" + key);
        }));
        var extra = dynamicTest("添加未知字段 " + pointer + "/unknown", () -> {
            var copy = mixedPlan.deepCopy();
            var object = assertInstanceOf(ObjectNode.class, copy.at(pointer), "样例应含待测对象：" + pointer);
            object.put("unknown", true);
            assertRejected(copy, "未知字段 " + pointer + "/unknown");
        });
        return Stream.concat(missing, Stream.of(extra));
    }

    private ObjectNode replacing(String pointer, Object value) {
        var copy = mixedPlan.deepCopy();
        var path = JsonPointer.compile(pointer);
        assertFalse(copy.at(path).isMissingNode(), "只能替换真实计划中存在的字段或元素：" + pointer);
        var parent = copy.at(path.head());
        JsonNode replacement = JSON.valueToTree(value);
        if (parent instanceof ArrayNode array) {
            array.set(path.last().getMatchingIndex(), replacement);
        } else {
            assertInstanceOf(ObjectNode.class, parent, "待替换字段的父级应是对象：" + pointer)
                    .set(path.last().getMatchingProperty(), replacement);
        }
        return copy;
    }

    private void rejectValues(String pointer, Object... values) {
        assertAll("逐个替换 " + pointer, Stream.of(values).map(value -> () -> {
            var changed = replacing(pointer, value);
            assertRejected(changed, pointer + " 的非法值 " + changed.at(pointer));
        }));
    }

    private void assertValid(ObjectNode document) {
        var errors = schema.validate(document);
        assertTrue(errors.isEmpty(), () -> "合法计划形状不应被 Schema 拒绝：" + errors);
    }

    private void assertRejected(JsonNode document, String change) {
        assertFalse(schema.validate(document).isEmpty(), () -> "Schema 不应放过：" + change);
    }
}
