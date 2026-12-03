package cn.allinmc.loom.engine;

import static cn.allinmc.loom.model.BuildNodeType.COMPILE;
import static cn.allinmc.loom.model.BuildNodeType.PACKAGE;
import static cn.allinmc.loom.model.BuildNodeType.PREPARE_DEVELOPMENT_CLASSPATH;
import static cn.allinmc.loom.model.BuildNodeType.PROCESS_MIXINS;
import static cn.allinmc.loom.model.BuildNodeType.PROCESS_RESOURCES;
import static cn.allinmc.loom.model.BuildNodeType.REMAP;
import static cn.allinmc.loom.model.BuildNodeType.RESOLVE_DATABASE;
import static cn.allinmc.loom.model.BuildNodeType.RESOLVE_LOADER_ARTIFACTS;
import static cn.allinmc.loom.model.BuildNodeType.RESOLVE_MAPPING;
import static cn.allinmc.loom.model.BuildNodeType.RESOLVE_MINECRAFT_ARTIFACTS;
import static cn.allinmc.loom.model.BuildNodeType.RESOLVE_SOURCE_OVERLAY;
import static cn.allinmc.loom.model.BuildNodeType.VERIFY;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.engine.internal.schema.PathSchemas;
import cn.allinmc.loom.model.BackendCapabilitySnapshot;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildNodeType;
import cn.allinmc.loom.model.BuildPlan;
import cn.allinmc.loom.model.BuildPlanResult;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomSnapshot;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.PlannerMappingIdentity;
import cn.allinmc.loom.model.PlannerPolicy;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.PlannerTargetInput;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class FixtureExecutionPlanTest {
    private static final String PLAN_ID = "fixture-execution-plan";
    private static final String OTHER_PLAN_ID = "fixture-other-invocation";
    private static final String SLOT_INVALID = "AICL-EXECUTION-SLOT-INVALID";
    private static final String PLAN_INVALID = "AICL-EXECUTION-PLAN-INVALID";
    private static final String TARGET_MISMATCH = "AICL-EXECUTION-TARGET-MISMATCH";
    private static final String REQUESTED_TARGETS = "/content/requestedTargets";
    private static final ObjectMapper JSON = new ObjectMapper();

    private static PlannerRequest fixtureRequest;
    private static BuildPlan fixturePlan;
    private static JsonSchema schema;

    @BeforeAll
    static void loadPlanProducedByExistingFixture() throws Exception {
        var resource = FixtureExecutionPlanTest.class.getResource("/fixtures/planner-input-valid.json");
        assertNotNull(resource, "应复用 FR-08A 的双目标 fixture");
        fixtureRequest = PlannerFixtureLoader.load(Path.of(resource.toURI()));
        fixturePlan = build(fixtureRequest);
        assertArrayEquals(fixturePlan.jsonBytes(), JSON.writeValueAsBytes(wire(fixturePlan)),
                "独立测试序列化未修改的计划应保持原字节，避免负例因其他格式变化而失败");
        try (var input = FixtureExecutionPlanTest.class.getResourceAsStream("/build-plan.schema.json")) {
            assertNotNull(input, "应使用引擎随包提供的计划 Schema");
            schema = PathSchemas.compile(JSON.readTree(input));
        }
        assertShapeValid(wire(fixturePlan));
    }

    @ParameterizedTest(name = "版本 {0} 与加载器 {1} 的槽位令牌符合独立向量")
    @CsvSource({
        "1.20.1, FABRIC, slot-v1-dafefcdcde641025c1793a6da10d1700faf4aa83bcd0f1844f97fcadd06ce6d6",
        "1.21.1, FABRIC, slot-v1-f51937182cedce64f194f85d932bbaee798174c8cc7aa16eaa282345e0e07966",
        "1.21.1, FORGE, slot-v1-6c3eb504f08eea089191742cc2b4c61df0ff96ec68a2ba82c3c2e94d86643b0e",
        "26.A-rc_1, NEOFORGE, slot-v1-3d37370680cdef69b59bd3e5a45886d143ed19ee96c1fcab6f2a5c93c15151ce"
    })
    @DisplayName("槽位令牌保留原版本并匹配独立的长度前缀和摘要向量")
    void slotTokenMatchesIndependentVector(String version, LoaderId loader, String expectedToken) {
        // 参考向量用独立的四字节大端编码及 SHA-256 计算，不调用引擎 helper。
        FixtureTargetSlot slot = FixtureTargetSlot.of(version, loader.value());
        assertEquals(version, slot.minecraftVersion(), "槽位必须保留版本原文");
        assertEquals(loader, slot.loaderId(), "槽位必须保留结构化加载器身份");
        assertEquals(expectedToken, slot.token(), "槽位令牌应匹配独立参考向量");
    }

    @ParameterizedTest(name = "拒绝槽位：{0}")
    @MethodSource("invalidSlots")
    @DisplayName("非法版本及加载器在槽位声明处报错且不自动归一化")
    void rejectsInvalidSlot(String scenario, String version, String loader) {
        assertFailure(SLOT_INVALID, "loom.planner.target", () -> FixtureTargetSlot.of(version, loader));
    }

    private static Stream<Arguments> invalidSlots() {
        return Stream.of(
                Arguments.of("版本为空引用", null, "fabric"),
                Arguments.of("版本为空串", "", "fabric"),
                Arguments.of("版本含空白", " 1.21.1", "fabric"),
                Arguments.of("版本以点开头", ".1.21.1", "fabric"),
                Arguments.of("版本含范围表达式", "1.21.*", "fabric"),
                Arguments.of("版本含路径分隔符", "1.21/1", "fabric"),
                Arguments.of("版本含结束换行", "1.21.1\n", "fabric"),
                Arguments.of("版本含非 ASCII 字符", "1.21.1甲", "fabric"),
                Arguments.of("版本超过六十四字符", "a".repeat(65), "fabric"),
                Arguments.of("加载器为空引用", "1.21.1", null),
                Arguments.of("加载器为空串", "1.21.1", ""),
                Arguments.of("加载器大小写不符", "1.21.1", "Fabric"),
                Arguments.of("加载器尾随空白", "1.21.1", "fabric "),
                Arguments.of("加载器不在白名单", "1.21.1", "other"));
    }

    @Test
    @DisplayName("静态模板只包含十二种节点的全部可能直接前置，不含传递依赖")
    void staticPredecessorsMatchExactDirectUnion() {
        Map<BuildNodeType, Set<BuildNodeType>> expected = Map.ofEntries(
                Map.entry(RESOLVE_DATABASE, Set.of()),
                Map.entry(RESOLVE_MAPPING, Set.of(RESOLVE_DATABASE)),
                Map.entry(RESOLVE_SOURCE_OVERLAY, Set.of(RESOLVE_DATABASE)),
                Map.entry(RESOLVE_MINECRAFT_ARTIFACTS, Set.of(RESOLVE_DATABASE)),
                Map.entry(RESOLVE_LOADER_ARTIFACTS, Set.of(RESOLVE_DATABASE)),
                Map.entry(PREPARE_DEVELOPMENT_CLASSPATH,
                        Set.of(RESOLVE_MINECRAFT_ARTIFACTS, RESOLVE_LOADER_ARTIFACTS, RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY)),
                Map.entry(COMPILE, Set.of(PREPARE_DEVELOPMENT_CLASSPATH)),
                Map.entry(PROCESS_RESOURCES, Set.of(COMPILE)),
                Map.entry(PROCESS_MIXINS, Set.of(COMPILE)),
                Map.entry(REMAP, Set.of(COMPILE)),
                Map.entry(PACKAGE, Set.of(COMPILE, REMAP, PROCESS_RESOURCES, PROCESS_MIXINS)),
                Map.entry(VERIFY, Set.of(PACKAGE)));
        assertEquals(Set.of(BuildNodeType.values()), expected.keySet(), "参考静态图应覆盖每一种节点类型");
        for (BuildNodeType type : BuildNodeType.values()) {
            assertEquals(expected.get(type), Set.copyOf(FixtureExecutionPlan.staticPredecessors(type)),
                    () -> "静态模板只能包含此类型的可能直接前置：" + type);
        }
    }

    @Test
    @DisplayName("倒序声明同一加载器的双目标仍按完整元组绑定节点并按实际前置 ID 排序")
    void verifiesEveryFixtureNodeAndItsSortedDirectPredecessors() throws IOException {
        var declared = fixtureSlots();
        var accepted = FixtureExecutionPlan.verify(
                fixturePlan.jsonBytes(), fixtureRequest, PLAN_ID, List.of(declared.get(1), declared.get(0)));

        assertProjection(accepted);
    }

    @Test
    @DisplayName("只读内部计划保留调用、摘要、完整节点身份和直接前置")
    void readsTheSameProjectionFromAcceptedBytes() throws IOException {
        assertProjection(FixtureExecutionPlan.readAccepted(fixturePlan.jsonBytes(), PLAN_ID));
        assertFailure(PLAN_INVALID, "/planId",
                () -> FixtureExecutionPlan.readAccepted(fixturePlan.jsonBytes(), OTHER_PLAN_ID));
    }

    @Test
    @DisplayName("验收后的投影不受输入数组或声明列表修改影响，且输出集合不可修改")
    void projectionDoesNotExposeOrRetainMutableCollections() {
        var declared = new ArrayList<>(fixtureSlots());
        byte[] original = fixturePlan.jsonBytes();
        var accepted = FixtureExecutionPlan.verify(original, fixtureRequest, PLAN_ID, declared);
        var first = declared.get(0);
        declared.clear();
        Arrays.fill(original, (byte) 0);

        assertEquals(Set.copyOf(fixtureSlots()), Set.copyOf(accepted.slots()), "源列表变化不应删除已验槽位");
        assertEquals(fixturePlan.planSha256(), accepted.planSha256(), "源数组变化不应改变已验摘要");
        assertThrows(UnsupportedOperationException.class, () -> accepted.slots().clear(), "槽位集合应只读");
        var predecessors = accepted.predecessors(node(accepted, first, PACKAGE));
        assertEquals(3, predecessors.size(), "已验前置不应随原字节变化");
        assertThrows(UnsupportedOperationException.class, predecessors::clear, "直接前置集合应只读");
    }

    @Test
    @DisplayName("只有实际选择的可选节点才连边，重映射打包不再让编译直接汇入")
    void usesOnlySelectedDirectEdgesForRemappingAndOptionalNodes() {
        var declared = fixtureSlots();
        var inputs = fixtureRequest.targetInputs().stream().map(input -> {
            if (!input.recordId().equals("fixture-fabric-1.21.1")) {
                return input;
            }
            var backend = input.backend();
            var types = new HashSet<>(backend.plannedNodeTypes());
            types.add(REMAP.name());
            types.remove(RESOLVE_LOADER_ARTIFACTS.name());
            types.remove(PROCESS_RESOURCES.name());
            return new PlannerTargetInput(input.recordId(), input.mapping(), input.overlay(),
                    new BackendCapabilitySnapshot(backend.backendId(), backend.profileVersion(),
                            backend.capabilities(), types, true));
        }).toList();
        var request = new PlannerRequest(fixtureRequest.snapshot(), fixtureRequest.database(), inputs,
                fixtureRequest.javaAvailability(), fixtureRequest.policy());
        var accepted = FixtureExecutionPlan.verify(build(request).jsonBytes(), request, PLAN_ID, declared);
        var plain = declared.get(0);
        var remapped = declared.get(1);

        assertEquals(Set.of(COMPILE, PROCESS_RESOURCES, PROCESS_MIXINS), predecessorTypes(accepted, plain, PACKAGE),
                "非重映射打包应直接消费编译、资源与混入处理");
        assertTrue(accepted.node(plain, REMAP).isEmpty(), "非重映射槽位不应补造节点");
        assertEquals(Set.of(REMAP, PROCESS_MIXINS), predecessorTypes(accepted, remapped, PACKAGE),
                "重映射后的打包只应消费实际的重映射及混入，不重复消费编译或未计划的资源");
        assertEquals(Set.of(COMPILE), predecessorTypes(accepted, remapped, REMAP), "重映射才直接消费编译");
        assertEquals(Set.of(RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY, RESOLVE_MINECRAFT_ARTIFACTS),
                predecessorTypes(accepted, remapped, PREPARE_DEVELOPMENT_CLASSPATH),
                "类路径准备不能逻辑依赖未计划的加载器制品节点");
        assertTrue(accepted.node(remapped, RESOLVE_LOADER_ARTIFACTS).isEmpty(), "没有计划的制品节点不应出现");
        assertTrue(accepted.node(remapped, PROCESS_RESOURCES).isEmpty(), "没有计划的资源节点不应出现");
    }

    @ParameterizedTest(name = "拒绝计划字节：{0}")
    @MethodSource("malformedPlans")
    @DisplayName("计划守门和内部读取都拒绝坏编码或非单根严格 JSON")
    void rejectsMalformedEncodingAndJson(String scenario, UnaryOperator<byte[]> rewrite) {
        byte[] invalid = rewrite.apply(fixturePlan.jsonBytes());
        assertFailure(PLAN_INVALID, "/content", () -> verifyFixture(invalid, fixtureSlots()));
        assertFailure(PLAN_INVALID, "/content", () -> FixtureExecutionPlan.readAccepted(invalid, PLAN_ID));
    }

    private static Stream<Arguments> malformedPlans() {
        return Stream.of(
                malformed("空输入", bytes -> new byte[0]),
                malformed("根对象被截断", bytes -> Arrays.copyOf(bytes, bytes.length - 1)),
                malformed("字段内含无效 UTF-8", bytes -> new String(bytes, ISO_8859_1)
                        .replace("\"snapshotId\":\"", "\"snapshotId\":\"\u00c3(").getBytes(ISO_8859_1)),
                malformed("字节以 UTF-8 BOM 开头", bytes -> ("\ufeff" + new String(bytes, UTF_8)).getBytes(UTF_8)),
                malformed("同一层重复键且值相同", bytes -> new String(bytes, UTF_8)
                        .replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1").getBytes(UTF_8)),
                malformed("根对象后有第二个 JSON 值", bytes -> (new String(bytes, UTF_8) + "\n{}").getBytes(UTF_8)));
    }

    @Test
    @DisplayName("即使正文摘要正确也拒绝未知版本，并定位正文版本字段")
    void rejectsUnknownSchemaVersion() throws Exception {
        ObjectNode envelope = wire(fixturePlan);
        ((ObjectNode) envelope.path("content")).put("schemaVersion", 2);
        byte[] changed = withFreshDigest(envelope);

        assertFailure(PLAN_INVALID, "/content/schemaVersion", () -> verifyFixture(changed, fixtureSlots()));
    }

    @Test
    @DisplayName("只有调用身份不一致时定位计划调用字段")
    void rejectsOnlyWrongInvocation() {
        assertFailure(PLAN_INVALID, "/planId", () -> FixtureExecutionPlan.verify(
                fixturePlan.jsonBytes(), fixtureRequest, OTHER_PLAN_ID, fixtureSlots()));
    }

    @Test
    @DisplayName("只有合法形状的外层摘要错误时定位摘要字段")
    void rejectsOnlyWrongDigest() throws IOException {
        ObjectNode envelope = wire(fixturePlan);
        String original = fixturePlan.planSha256();
        envelope.put("planSha256", (original.startsWith("0") ? "1" : "0") + original.substring(1));
        assertShapeValid(envelope);
        byte[] changed = JSON.writeValueAsBytes(envelope);

        assertFailure(PLAN_INVALID, "/planSha256", () -> verifyFixture(changed, fixtureSlots()));
    }

    @Test
    @DisplayName("单根 JSON、语义与正文摘要相同也不能接受改写过的信封字节")
    void rejectsNonCanonicalEnvelopeWithUnchangedContent() {
        byte[] changed = (new String(fixturePlan.jsonBytes(), UTF_8) + "\n").getBytes(UTF_8);

        assertFailure(PLAN_INVALID, "/content", () -> verifyFixture(changed, fixtureSlots()));
    }

    @Test
    @DisplayName("删除直接边即使仍满足形状和自摘要也不能通过重放")
    void rejectsMissingEdgeWithFreshDigest() throws Exception {
        ObjectNode envelope = wire(fixturePlan);
        ArrayNode edges = (ArrayNode) envelope.at("/content/edges");
        assertNotNull(edges.remove(0), "负例应确实删除原图中的一条直接边");

        assertReplayRejects(envelope);
    }

    @Test
    @DisplayName("未知端点即使节点地址形状正确且重算摘要也不能通过重放")
    void rejectsUnknownEndpointWithFreshDigest() throws Exception {
        ObjectNode envelope = wire(fixturePlan);
        String absentId = "v1:" + "0".repeat(64);
        assertTrue(elements(envelope.at("/content/nodes")).noneMatch(node -> absentId.equals(node.path("id").asText())),
                "负例端点不应在原图中存在");
        ((ObjectNode) envelope.at("/content/edges/0")).put("from", absentId);

        assertReplayRejects(envelope);
    }

    @Test
    @DisplayName("仅替换有效正文值并重算自摘要仍应因与本次 fixture 重放不符而拒绝")
    void rejectsDifferentFixtureContentWithFreshDigest() throws Exception {
        ObjectNode envelope = wire(fixturePlan);
        ((ObjectNode) envelope.at("/content/database")).put("snapshotId", "different-fixture-snapshot");

        assertReplayRejects(envelope);
    }

    @ParameterizedTest(name = "拒绝声明：{0}")
    @MethodSource("mismatchedSlots")
    @DisplayName("合法计划不接受漏项、多项或同版本不同加载器的槽位声明")
    void rejectsMismatchedDeclaredSlots(String scenario, List<FixtureTargetSlot> declared) {
        assertFailure(TARGET_MISMATCH, REQUESTED_TARGETS, () -> verifyFixture(fixturePlan.jsonBytes(), declared));
    }

    private static Stream<Arguments> mismatchedSlots() {
        var slots = fixtureSlots();
        var differentLoader = FixtureTargetSlot.of("1.21.1", "forge");
        return Stream.of(
                Arguments.of("漏声明", List.of(slots.get(0))),
                Arguments.of("多声明", List.of(slots.get(0), slots.get(1), differentLoader)),
                Arguments.of("同版本被换成不同加载器", List.of(slots.get(0), differentLoader)));
    }

    @Test
    @DisplayName("额外的重复槽位声明不能被压成集合后通过绑定")
    void rejectsDuplicateDeclaredSlots() {
        var slots = fixtureSlots();
        var duplicate = FixtureTargetSlot.of("1.20.1", "fabric");
        assertFailure(TARGET_MISMATCH, REQUESTED_TARGETS,
                () -> verifyFixture(fixturePlan.jsonBytes(), List.of(slots.get(0), slots.get(1), duplicate)));
    }

    @Test
    @DisplayName("原计划保留的重复请求即使可以重放也不满足槽位的一一绑定")
    void rejectsDuplicateRequestsRetainedByPlanner() throws IOException {
        var targets = fixtureRequest.snapshot().targets();
        var request = requestWithTargets(List.of(targets.get(0), targets.get(1), targets.get(0)));
        var plan = build(request);
        assertEquals(3, wire(plan).at(REQUESTED_TARGETS).size(), "已有计划契约必须保留重复请求");

        assertFailure(TARGET_MISMATCH, REQUESTED_TARGETS,
                () -> FixtureExecutionPlan.verify(plan.jsonBytes(), request, PLAN_ID, fixtureSlots()));
    }

    @Test
    @DisplayName("零请求与零声明匹配时可以接受并读回空投影")
    void acceptsNoRequestedTargetsAndNoSlots() throws IOException {
        var request = requestWithTargets(List.of());
        var plan = build(request);
        assertTrue(wire(plan).at(REQUESTED_TARGETS).isEmpty(), "正例确实没有请求目标");

        var accepted = FixtureExecutionPlan.verify(plan.jsonBytes(), request, PLAN_ID, List.of());
        assertTrue(accepted.slots().isEmpty(), "空请求不应补造槽位");
        assertTrue(FixtureExecutionPlan.readAccepted(plan.jsonBytes(), PLAN_ID).slots().isEmpty(), "空投影应可重新读取");
    }

    @Test
    @DisplayName("全部跳过时仍需绑定原本请求的槽位，但所有类型均无计划节点")
    void acceptsAllSkippedTargetsWithoutCreatingNodes() throws IOException {
        var request = new PlannerRequest(fixtureRequest.snapshot(), fixtureRequest.database(), fixtureRequest.targetInputs(),
                fixtureRequest.javaAvailability(), PlannerPolicy.defaultPolicy());
        var plan = build(request);
        assertEquals(2, wire(plan).at("/content/skippedTargets").size(), "正例确实跳过两个未验证目标");

        var declared = fixtureSlots();
        var accepted = FixtureExecutionPlan.verify(plan.jsonBytes(), request, PLAN_ID, declared);
        assertEquals(Set.copyOf(declared), Set.copyOf(accepted.slots()), "跳过不应丢失已匹配的请求槽位");
        for (FixtureTargetSlot slot : declared) {
            for (BuildNodeType type : BuildNodeType.values()) {
                assertTrue(accepted.node(slot, type).isEmpty(), "跳过的槽位不能补造任何节点");
            }
        }
        assertFailure(TARGET_MISMATCH, REQUESTED_TARGETS,
                () -> FixtureExecutionPlan.verify(plan.jsonBytes(), request, PLAN_ID, List.of()));
    }

    private static void assertProjection(FixtureExecutionPlan accepted) throws IOException {
        var slots = fixtureSlots();
        assertEquals(PLAN_ID, accepted.planId(), "应保留同一调用身份");
        assertEquals(fixturePlan.planSha256(), accepted.planSha256(), "应保留计划摘要");
        assertEquals(Set.copyOf(slots), Set.copyOf(accepted.slots()), "同一加载器的两个版本应各占一个槽位");
        var content = wire(fixturePlan).path("content");
        assertEquals(22, content.path("nodes").size(), "FR-08A 双目标 fixture 应提供完整节点对照");
        assertSlotNodes(accepted, slots.get(0), content, "c".repeat(64));
        assertSlotNodes(accepted, slots.get(1), content, "d".repeat(64));
        assertTrue(accepted.node(FixtureTargetSlot.of("1.21.1", "forge"), PACKAGE).isEmpty(),
                "未声明的加载器槽位不能从相同版本借用节点");
    }

    private static void assertSlotNodes(FixtureExecutionPlan accepted, FixtureTargetSlot slot, JsonNode content,
            String mappingSha256) {
        var target = new BuildNode.Target("fixture-fabric-" + slot.minecraftVersion(), slot.minecraftVersion(),
                LoaderId.FABRIC, "fixture-loader-1", "fixture-backend", "fixture-v1",
                new PlannerMappingIdentity("fixture-mappings", "1", "official", "named", mappingSha256));
        var wireNodesByType = elements(content.path("nodes"))
                .filter(value -> target.recordId().equals(value.at("/target/recordId").asText()))
                .collect(Collectors.toMap(value -> BuildNodeType.valueOf(value.path("type").asText()), value -> value));
        for (BuildNodeType type : BuildNodeType.values()) {
            var wireNode = wireNodesByType.get(type);
            if (wireNode == null) {
                assertTrue(accepted.node(slot, type).isEmpty(), () -> "不应补造未计划的节点：" + type);
                continue;
            }
            var actual = node(accepted, slot, type);
            String id = wireNode.path("id").asText();
            assertEquals(id, actual.id(), "应将原始计划节点 ID 原样投影");
            assertEquals(slot, actual.slot(), "节点应归属于其结构化槽位");
            assertEquals(type, actual.type(), "节点类型应来自实际节点");
            assertEquals(target, actual.target(), "应保留解析目标完整元组和映射身份");
            var expectedIds = elements(content.path("edges")).filter(edge -> id.equals(edge.path("to").asText()))
                    .map(edge -> edge.path("from").asText()).sorted().toList();
            var actualPredecessors = accepted.predecessors(actual);
            assertEquals(expectedIds, actualPredecessors.stream().map(FixtureExecutionPlan.Node::id).toList(),
                    () -> "前置必须恰为实际入边的源，并按原始节点 ID 排序：" + type);
            assertTrue(actualPredecessors.stream().allMatch(predecessor -> slot.equals(predecessor.slot())),
                    "实际前置必须属于同一槽位");
        }
    }

    private static Set<BuildNodeType> predecessorTypes(FixtureExecutionPlan accepted, FixtureTargetSlot slot,
            BuildNodeType type) {
        return accepted.predecessors(node(accepted, slot, type)).stream().map(FixtureExecutionPlan.Node::type)
                .collect(Collectors.toSet());
    }

    private static FixtureExecutionPlan.Node node(FixtureExecutionPlan accepted, FixtureTargetSlot slot, BuildNodeType type) {
        return accepted.node(slot, type).orElseThrow(() -> new AssertionError("缺少计划节点：" + slot.token() + " / " + type));
    }

    private static PlannerRequest requestWithTargets(List<LoomTarget> targets) {
        LoomSnapshot source = fixtureRequest.snapshot();
        var snapshot = new LoomSnapshot(source.minecraftVersion(), source.loaders(), targets, source.execution(),
                source.mappings(), source.sources(), source.cache());
        return new PlannerRequest(snapshot, fixtureRequest.database(), fixtureRequest.targetInputs(),
                fixtureRequest.javaAvailability(), fixtureRequest.policy());
    }

    private static List<FixtureTargetSlot> fixtureSlots() {
        return List.of(FixtureTargetSlot.of("1.20.1", "fabric"), FixtureTargetSlot.of("1.21.1", "fabric"));
    }

    private static BuildPlan build(PlannerRequest request) {
        return assertInstanceOf(BuildPlanResult.Success.class, BuildPlanBuilder.build(request, PLAN_ID),
                "已有规划器必须能把该请求生成合法信封").plan();
    }

    private static ObjectNode wire(BuildPlan plan) throws IOException {
        return (ObjectNode) JSON.readTree(plan.jsonBytes());
    }

    private static Stream<JsonNode> elements(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    private static Arguments malformed(String scenario, UnaryOperator<byte[]> rewrite) {
        return Arguments.of(scenario, rewrite);
    }

    private static FixtureExecutionPlan verifyFixture(byte[] bytes, List<FixtureTargetSlot> declared) {
        return FixtureExecutionPlan.verify(bytes, fixtureRequest, PLAN_ID, declared);
    }

    private static void assertReplayRejects(ObjectNode envelope) throws IOException, NoSuchAlgorithmException {
        byte[] changed = withFreshDigest(envelope);
        assertShapeValid(envelope);
        assertFailure(PLAN_INVALID, "/content", () -> verifyFixture(changed, fixtureSlots()));
    }

    private static byte[] withFreshDigest(ObjectNode envelope) throws IOException, NoSuchAlgorithmException {
        // 直接散列独立序列化的正文，不用待测守门器或生产计划摘要工具生成负例。
        byte[] content = JSON.writeValueAsBytes(envelope.path("content"));
        var digest = MessageDigest.getInstance("SHA-256");
        envelope.put("planSha256", HexFormat.of().formatHex(digest.digest(content)));
        return JSON.writeValueAsBytes(envelope);
    }

    private static void assertShapeValid(ObjectNode envelope) {
        var errors = schema.validate(envelope);
        assertTrue(errors.isEmpty(), () -> "此信封必须满足随包 Schema，不能由形状错误提前拒绝：" + errors);
    }

    private static void assertFailure(String code, String path, Executable operation) {
        var failure = assertThrows(FixtureExecutionException.class, operation, "应以结构化诊断拒绝执行计划或槽位");
        assertEquals(code, failure.code(), "诊断码应标明失败类别");
        assertEquals(path, failure.fieldPath(), "诊断应定位逻辑字段而不是机器路径");
    }
}
