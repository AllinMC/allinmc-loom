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
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.engine.FixtureNodeState.Status;
import cn.allinmc.loom.model.BackendCapabilitySnapshot;
import cn.allinmc.loom.model.BuildNodeType;
import cn.allinmc.loom.model.BuildPlan;
import cn.allinmc.loom.model.BuildPlanResult;
import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.PlannerPolicy;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.PlannerTargetInput;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("fixture 节点状态、直接失败传播与聚合校验")
class FixtureNodeStateTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PLAN_ID = "fixture-node-state-test";
    private static final List<BuildNodeType> EVALUATION_ORDER = List.of(
            RESOLVE_DATABASE, RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY, RESOLVE_MINECRAFT_ARTIFACTS,
            RESOLVE_LOADER_ARTIFACTS, PREPARE_DEVELOPMENT_CLASSPATH, COMPILE,
            PROCESS_RESOURCES, PROCESS_MIXINS, REMAP, PACKAGE, VERIFY);

    private final FixtureTargetSlot plainSlot = FixtureTargetSlot.of("1.20.1", "fabric");
    private final FixtureTargetSlot remapSlot = FixtureTargetSlot.of("1.21.1", "fabric");
    private PlannerRequest request;
    private FixtureExecutionPlan plan;
    private BuildPlan wirePlan;
    private JsonNode planNodes;

    @BeforeEach
    void loadPlan() throws IOException, URISyntaxException {
        var resource = FixtureNodeStateTest.class.getResource("/fixtures/planner-input-valid.json");
        assertNotNull(resource, "应包含供状态测试使用的双目标 Planner fixture");
        var fixture = PlannerFixtureLoader.load(Path.of(resource.toURI()));
        // 保留原资源，只在内存中让第二个目标要求重映射并省去两类构件、资源和 Mixin 节点。
        var inputs = fixture.targetInputs().stream()
                .map(input -> remapSlot.minecraftVersion().equals(input.overlay().minecraftVersion())
                        ? withRemapOnlyBackend(input) : input)
                .toList();
        request = new PlannerRequest(fixture.snapshot(), fixture.database(), inputs,
                fixture.javaAvailability(), fixture.policy());
        wirePlan = buildPlan(request, PLAN_ID);
        plan = FixtureExecutionPlan.verify(wirePlan.jsonBytes(), request, PLAN_ID, List.of(plainSlot, remapSlot));
        planNodes = JSON.readTree(wirePlan.contentBytes()).path("nodes");
    }

    @Test
    @DisplayName("可执行节点只投影实际成功前置的原摘要，按 ID 排序且不受输入变更影响")
    void preparesImmutablePredecessorDigestsInIdOrder() throws IOException, NoSuchAlgorithmException {
        var states = evaluateSlot(plainSlot, Set.of());
        var resources = states.get(PROCESS_RESOURCES);
        var alternateDigest = differentDigest(resources.fixtureResultSha256());
        var alternate = readEdit(plainSlot, PROCESS_RESOURCES, resources,
                json -> json.put("fixtureResultSha256", alternateDigest));
        Map<BuildNodeType, FixtureNodeState> sources = new LinkedHashMap<>();
        List.of(COMPILE, PROCESS_RESOURCES, PROCESS_MIXINS).stream()
                .sorted(Comparator.<BuildNodeType, String>comparing(type -> nodeId(plainSlot, type)).reversed())
                .forEach(type -> sources.put(type, type == PROCESS_RESOURCES ? alternate : states.get(type)));
        sources.put(REMAP, states.get(REMAP));
        sources.put(RESOLVE_DATABASE, evaluateDatabase(remapSlot));

        var prepared = FixtureNodeState.prepare(plan, plainSlot, PACKAGE, sources);
        var digests = prepared.predecessorDigests();
        sources.clear();
        var ids = sortedNodeIds(plainSlot, COMPILE, PROCESS_RESOURCES, PROCESS_MIXINS);
        var expected = Map.of(nodeId(plainSlot, COMPILE), states.get(COMPILE).fixtureResultSha256(),
                nodeId(plainSlot, PROCESS_RESOURCES), alternateDigest,
                nodeId(plainSlot, PROCESS_MIXINS), states.get(PROCESS_MIXINS).fixtureResultSha256());
        assertNull(prepared.immediate(), "全部实际前置成功时应交给 Worker");
        assertEquals(expected, digests, "应保留传入的摘要，忽略静态未选及传递前置");
        assertEquals(ids, List.copyOf(digests.keySet()), "应按节点 ID 而非输入或类型顺序遍历");
        assertThrows(UnsupportedOperationException.class, () -> digests.put(ids.get(0), alternateDigest),
                "投影不得允许调用方修改映射");
        assertThrows(UnsupportedOperationException.class,
                () -> digests.entrySet().iterator().next().setValue(alternateDigest),
                "投影的条目也必须不可修改");

        // Worker 收到重组后的标量映射时，摘要仍须使用节点 ID 的稳定顺序。
        Map<String, String> reversed = new LinkedHashMap<>();
        ids.stream().sorted(Comparator.reverseOrder()).forEach(id -> reversed.put(id, digests.get(id)));
        var state = runNode(plan, plainSlot, PACKAGE, reversed, false);
        assertState(plainSlot, PACKAGE, state, Status.SUCCEEDED,
                expectedDigest(nodeId(plainSlot, PACKAGE), expected), List.of());
    }

    @Test
    @DisplayName("重映射打包只投影 REMAP，不读取其他槽位的静态 COMPILE 状态")
    void preparesRemappedPackageWithoutUnselectedCompile() {
        var remap = evaluateSlot(remapSlot, Set.of()).get(REMAP);
        var foreignCompile = evaluateSlot(plainSlot, Set.of(COMPILE)).get(COMPILE);
        var prepared = FixtureNodeState.prepare(plan, remapSlot, PACKAGE, Map.of(REMAP, remap, COMPILE, foreignCompile));

        assertNull(prepared.immediate(), "其他槽位的编译失败不得阻断重映射打包");
        assertEquals(Map.of(nodeId(remapSlot, REMAP), remap.fixtureResultSha256()), prepared.predecessorDigests(),
                "REMAP 应是样例打包节点唯一的直接前置");
    }

    @Test
    @DisplayName("Worker 的完整目标标量保留两个显式空后端字段，不补造编译节点")
    void workerPreservesNullableBackendInTargetAndStatus() throws IOException, NoSuchAlgorithmException {
        var inputs = request.targetInputs().stream()
                .map(input -> new PlannerTargetInput(input.recordId(), input.mapping(), input.overlay(), null))
                .toList();
        var policy = new PlannerPolicy(Set.of(DatabaseStatus.UNVERIFIED), true, false, Set.of());
        var noBackend = new PlannerRequest(request.snapshot(), request.database(), inputs,
                request.javaAvailability(), policy);
        wirePlan = buildPlan(noBackend, PLAN_ID);
        plan = FixtureExecutionPlan.verify(wirePlan.jsonBytes(), noBackend, PLAN_ID, List.of(plainSlot, remapSlot));
        planNodes = JSON.readTree(wirePlan.contentBytes()).path("nodes");
        var node = plan.node(plainSlot, RESOLVE_DATABASE).orElseThrow();
        var prepared = FixtureNodeState.prepare(plan, plainSlot, RESOLVE_DATABASE, Map.of());
        var targetJson = FixtureNodeState.encodeTarget(node.target());

        assertNull(prepared.immediate(), "无后端目标的基础节点应进入 Worker");
        assertEquals(Map.of(), prepared.predecessorDigests(), "数据库节点无直接前置");
        assertTrue(targetOf(node.id()).path("backendId").isNull(), "样例必须声明空后端标识");
        assertTrue(targetOf(node.id()).path("backendProfileVersion").isNull(), "样例必须声明空后端配置版本");
        assertEquals(targetOf(node.id()), JSON.readTree(targetJson), "Worker 只接收计划中的完整目标元组，含显式空值");
        var state = FixtureNodeState.run(plan.planId(), plan.planSha256(), plainSlot, RESOLVE_DATABASE,
                node.id(), targetJson, prepared.predecessorDigests(), false);
        assertEquals(node.target(), state.target(), "Worker 还原的目标必须保持完整元组");
        assertState(plainSlot, RESOLVE_DATABASE, state, Status.SUCCEEDED, expectedDigest(node.id(), Map.of()), List.of());
        var unplanned = FixtureNodeState.prepare(plan, plainSlot, COMPILE, Map.of());
        assertState(plainSlot, COMPILE, unplanned.immediate(), Status.NOT_PLANNED, null, List.of());
    }

    @Test
    @DisplayName("Worker 的预期失败应保留原状态字节并且不生成成功摘要")
    void workerReportsExpectedFailureWithoutDigest() throws IOException {
        var database = evaluateDatabase(plainSlot);
        var prepared = FixtureNodeState.prepare(plan, plainSlot, RESOLVE_MAPPING, Map.of(RESOLVE_DATABASE, database));

        assertNull(prepared.immediate(), "有效输入不应在任务侧提前产生失败");
        var state = runNode(plan, plainSlot, RESOLVE_MAPPING, prepared.predecessorDigests(), true);
        assertState(plainSlot, RESOLVE_MAPPING, state, Status.FAILED, null, List.of());
    }

    @Test
    @DisplayName("Worker 参数损坏必须保留基础设施失败，而不能变成预期业务 FAILED")
    void workerRejectsMalformedScalarsEvenWithFixtureFailure() {
        var mapping = plan.node(plainSlot, RESOLVE_MAPPING).orElseThrow();
        var targetJson = targetOf(mapping.id()).toString();
        var incompleteTarget = ((ObjectNode) targetOf(mapping.id())).deepCopy();
        incompleteTarget.remove("backendProfileVersion");
        var foreignTarget = targetOf(nodeId(remapSlot, RESOLVE_MAPPING)).toString();
        var database = evaluateDatabase(plainSlot);
        var validDigests = Map.of(database.nodeId(), database.fixtureResultSha256());
        var invalidDigests = Map.of(database.nodeId(), "不是摘要");

        assertInvalid(() -> FixtureNodeState.run(plan.planId(), plan.planSha256(), plainSlot, RESOLVE_MAPPING,
                mapping.id(), incompleteTarget.toString(), validDigests, true), "必须收到完整目标元组");
        assertInvalid(() -> FixtureNodeState.run(plan.planId(), plan.planSha256(), plainSlot, RESOLVE_MAPPING,
                mapping.id(), foreignTarget, validDigests, true), "目标应与任务槽位一致");
        assertInvalid(() -> FixtureNodeState.run(plan.planId(), plan.planSha256(), plainSlot, RESOLVE_MAPPING,
                mapping.id(), targetJson, invalidDigests, true), "前置结果必须是有效的小写 SHA-256");
    }

    @Test
    @DisplayName("成功摘要按实际直接前置节点的 ID 顺序计算，不纳入未选或传递前置")
    void successDigestUsesOnlyActualDirectPredecessors() throws IOException, NoSuchAlgorithmException {
        var plain = evaluateSlot(plainSlot, Set.of());
        assertSuccessDigest(plainSlot, plain, RESOLVE_DATABASE);
        for (var type : List.of(RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY,
                RESOLVE_MINECRAFT_ARTIFACTS, RESOLVE_LOADER_ARTIFACTS)) {
            assertSuccessDigest(plainSlot, plain, type, RESOLVE_DATABASE);
        }
        assertSuccessDigest(plainSlot, plain, PREPARE_DEVELOPMENT_CLASSPATH,
                RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY, RESOLVE_MINECRAFT_ARTIFACTS, RESOLVE_LOADER_ARTIFACTS);
        assertSuccessDigest(plainSlot, plain, COMPILE, PREPARE_DEVELOPMENT_CLASSPATH);
        assertSuccessDigest(plainSlot, plain, PROCESS_RESOURCES, COMPILE);
        assertSuccessDigest(plainSlot, plain, PROCESS_MIXINS, COMPILE);
        assertSuccessDigest(plainSlot, plain, PACKAGE, COMPILE, PROCESS_RESOURCES, PROCESS_MIXINS);
        assertSuccessDigest(plainSlot, plain, VERIFY, PACKAGE);
        assertState(plainSlot, REMAP, plain.get(REMAP), Status.NOT_PLANNED, null, List.of());

        var remapped = evaluateSlot(remapSlot, Set.of());
        assertSuccessDigest(remapSlot, remapped, RESOLVE_DATABASE);
        assertSuccessDigest(remapSlot, remapped, RESOLVE_MAPPING, RESOLVE_DATABASE);
        assertSuccessDigest(remapSlot, remapped, RESOLVE_SOURCE_OVERLAY, RESOLVE_DATABASE);
        assertSuccessDigest(remapSlot, remapped, PREPARE_DEVELOPMENT_CLASSPATH, RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY);
        assertSuccessDigest(remapSlot, remapped, COMPILE, PREPARE_DEVELOPMENT_CLASSPATH);
        assertSuccessDigest(remapSlot, remapped, REMAP, COMPILE);
        assertSuccessDigest(remapSlot, remapped, PACKAGE, REMAP);
        assertSuccessDigest(remapSlot, remapped, VERIFY, PACKAGE);
        for (var type : List.of(RESOLVE_MINECRAFT_ARTIFACTS, RESOLVE_LOADER_ARTIFACTS,
                PROCESS_RESOURCES, PROCESS_MIXINS)) {
            assertState(remapSlot, type, remapped.get(type), Status.NOT_PLANNED, null, List.of());
        }
    }

    @Test
    @DisplayName("节点应消费实际传入的前置结果摘要，而不是从计划重新推算")
    void consumesProvidedPredecessorResult() throws IOException, NoSuchAlgorithmException {
        var compile = evaluateSlot(remapSlot, Set.of()).get(COMPILE);
        var alternateDigest = differentDigest(compile.fixtureResultSha256());
        var alternate = readEdit(remapSlot, COMPILE, compile,
                json -> json.put("fixtureResultSha256", alternateDigest));
        var remap = evaluateNode(plan, remapSlot, REMAP, false, Map.of(COMPILE, alternate));

        assertState(remapSlot, REMAP, remap, Status.SUCCEEDED,
                expectedDigest(nodeId(remapSlot, REMAP), Map.of(nodeId(remapSlot, COMPILE), alternateDigest)), List.of());
    }

    @Test
    @DisplayName("未计划节点忽略执行失败注入及未选前置，不产生节点身份或结果摘要")
    void notPlannedIgnoresFailureInjectionAndUnselectedPredecessor() throws IOException {
        var foreignCompile = evaluateSlot(remapSlot, Set.of(COMPILE)).get(COMPILE);
        var sources = Map.of(COMPILE, foreignCompile);
        var prepared = FixtureNodeState.prepare(plan, plainSlot, REMAP, sources);

        assertEquals(Map.of(), prepared.predecessorDigests(), "未计划节点不应准备 Worker 参数");
        assertState(plainSlot, REMAP, prepared.immediate(), Status.NOT_PLANNED, null, List.of());
        assertState(plainSlot, REMAP, evaluateNode(plan, plainSlot, REMAP, true, sources),
                Status.NOT_PLANNED, null, List.of());
    }

    @Test
    @DisplayName("多个失败分支只按 ID 排序列出直接阻断者；成功前置和传递失败不进入列表")
    void blockedByListsOnlyFailedDirectPredecessorsInIdOrder() throws IOException {
        var states = evaluateSlot(plainSlot, Set.of(PROCESS_RESOURCES, PROCESS_MIXINS, PACKAGE));
        var prepared = FixtureNodeState.prepare(plan, plainSlot, PACKAGE, states);

        assertState(plainSlot, PROCESS_RESOURCES, states.get(PROCESS_RESOURCES), Status.FAILED, null, List.of());
        assertState(plainSlot, PROCESS_MIXINS, states.get(PROCESS_MIXINS), Status.FAILED, null, List.of());
        assertEquals(Map.of(), prepared.predecessorDigests(), "阻断节点不应准备任何成功前置摘要");
        assertState(plainSlot, PACKAGE, prepared.immediate(), Status.BLOCKED, null,
                sortedNodeIds(plainSlot, PROCESS_RESOURCES, PROCESS_MIXINS));
        assertState(plainSlot, PACKAGE, states.get(PACKAGE), Status.BLOCKED, null,
                sortedNodeIds(plainSlot, PROCESS_RESOURCES, PROCESS_MIXINS));
        assertState(plainSlot, VERIFY, states.get(VERIFY), Status.BLOCKED, null, List.of(nodeId(plainSlot, PACKAGE)));
    }

    @Test
    @DisplayName("多个直接前置既有失败也有阻断时都应列入；重映射打包不直接指向编译")
    void blockedByIncludesBlockedDirectPredecessorsButNotTheirAncestors() throws IOException {
        var plain = evaluateSlot(plainSlot, Set.of(COMPILE));
        var remapped = evaluateSlot(remapSlot, Set.of(COMPILE));

        assertState(plainSlot, PACKAGE, plain.get(PACKAGE), Status.BLOCKED, null,
                sortedNodeIds(plainSlot, COMPILE, PROCESS_RESOURCES, PROCESS_MIXINS));
        assertState(remapSlot, REMAP, remapped.get(REMAP), Status.BLOCKED, null, List.of(nodeId(remapSlot, COMPILE)));
        assertState(remapSlot, PACKAGE, remapped.get(PACKAGE), Status.BLOCKED, null, List.of(nodeId(remapSlot, REMAP)));
    }

    @Test
    @DisplayName("缺失、跨槽位、跨调用或未计划的直接前置状态均报告基础设施错误")
    void rejectsMissingOrMismatchedPredecessorState() {
        var otherDatabase = evaluateDatabase(remapSlot);
        var unplannedRemap = FixtureNodeState.prepare(plan, plainSlot, REMAP, Map.of()).immediate();
        var otherInvocation = "fixture-other-invocation";
        var otherWire = buildPlan(request, otherInvocation);
        var otherPlan = FixtureExecutionPlan.verify(otherWire.jsonBytes(), request, otherInvocation, plan.slots());
        var otherInvocationDatabase = evaluateNode(otherPlan, plainSlot, RESOLVE_DATABASE, false, Map.of());
        assertEquals(plan.planSha256(), otherPlan.planSha256(), "两个调用仅在调用 ID 上不同");

        assertInvalid(() -> FixtureNodeState.prepare(plan, plainSlot, RESOLVE_MAPPING, Map.of()),
                "缺少实际前置时不得写成普通 fixture 失败");
        assertInvalid(() -> FixtureNodeState.prepare(plan, plainSlot, RESOLVE_MAPPING,
                        Map.of(RESOLVE_DATABASE, otherDatabase)),
                "另一槽位的同类型状态不得替代实际前置");
        assertInvalid(() -> FixtureNodeState.prepare(plan, plainSlot, RESOLVE_MAPPING,
                        Map.of(RESOLVE_DATABASE, otherInvocationDatabase)),
                "同槽位同计划内容的其他调用状态也不能替代实际前置");
        assertInvalid(() -> FixtureNodeState.prepare(plan, remapSlot, PACKAGE, Map.of(REMAP, unplannedRemap)),
                "已计划的前置不得由未计划状态代替");
        var failed = evaluateSlot(plainSlot, Set.of(COMPILE)).get(COMPILE);
        assertInvalid(() -> FixtureNodeState.prepare(plan, plainSlot, PACKAGE, Map.of(COMPILE, failed)),
                "一个真实失败前置不能掩盖其他实际前置的缺失");
    }

    @ParameterizedTest(name = "[{index}] 应拒绝{0}")
    @MethodSource("invalidStateFields")
    @DisplayName("状态读取应拒绝错误身份、计划摘要、非法字段与互斥字段组合")
    void rejectsInvalidStateFields(String reason, Consumer<ObjectNode> edit) throws IOException {
        var state = evaluateNode(plan, plainSlot, RESOLVE_MAPPING, false,
                Map.of(RESOLVE_DATABASE, evaluateDatabase(plainSlot)));
        var json = stateJson(state);
        edit.accept(json);
        var bytes = JSON.writeValueAsBytes(json);

        assertInvalid(() -> FixtureNodeState.read(bytes, plan, plainSlot, RESOLVE_MAPPING), reason);
    }

    private static Stream<Arguments> invalidStateFields() {
        return Stream.of(
                invalid("其他调用标识", json -> json.put("planId", "previous-invocation")),
                invalid("不同的计划摘要", json -> json.put("planSha256", differentDigest(json.path("planSha256").asText()))),
                invalid("不同的槽位令牌", json -> json.put("slotToken",
                        FixtureTargetSlot.of("1.21.1", "fabric").token())),
                invalid("不同的版本", json -> json.put("minecraftVersion", "1.21.1")),
                invalid("不同的 Loader", json -> json.put("loaderId", "forge")),
                invalid("不同的节点类型", json -> json.put("type", RESOLVE_DATABASE.name())),
                invalid("不同的节点标识", json -> json.put("nodeId", differentDigest(json.path("nodeId").asText()))),
                invalid("同槽位但映射身份不同", json ->
                        ((ObjectNode) json.at("/target/mappingIdentity")).put("mappingVersion", "different-version")),
                invalid("未知字段", json -> json.put("extra", true)),
                invalid("缺少状态字段", json -> json.remove("status")),
                invalid("未知状态值", json -> json.put("status", "DONE")),
                invalid("非数组的阻断列表", json -> json.put("blockedBy", "")),
                invalid("成功状态缺少摘要", json -> json.putNull("fixtureResultSha256")),
                invalid("非法结果摘要", json -> json.put("fixtureResultSha256", "short")),
                invalid("失败状态带有结果摘要", json -> json.put("status", Status.FAILED.name())),
                invalid("成功状态带有阻断者", json -> json.putArray("blockedBy").add(json.path("nodeId").asText())),
                invalid("阻断状态缺少阻断者", json -> {
                    json.put("status", Status.BLOCKED.name());
                    json.putNull("fixtureResultSha256");
                }),
                invalid("已计划节点伪装成未计划", json -> {
                    json.put("status", Status.NOT_PLANNED.name());
                    json.putNull("nodeId");
                    json.putNull("target");
                    json.putNull("fixtureResultSha256");
                }));
    }

    @ParameterizedTest(name = "[{index}] 坏状态字节应报告基础设施错误")
    @ValueSource(strings = {"", "{", "null", "[]", "{}"})
    @DisplayName("读取空、截断、非对象或缺少字段的状态必须失败")
    void rejectsBadOrEmptyStatusBytes(String input) {
        assertInvalid(() -> FixtureNodeState.read(input.getBytes(UTF_8), plan, plainSlot, RESOLVE_DATABASE),
                "无效状态字节不得变成普通节点状态");
    }

    @Test
    @DisplayName("聚合须读齐每个槽位的全部类型，包括未计划类型，完整无失败才返回空列表")
    void aggregateRequiresEverySlotAndType() {
        var full = evaluateBothSlots(Set.of(), Set.of());
        assertEquals(List.of(), FixtureNodeState.validateAggregate(plan, full), "成功与未计划状态不应报告业务失败");
        assertInvalid(() -> FixtureNodeState.validateAggregate(plan, Map.of(plainSlot, full.get(plainSlot))),
                "缺少整组状态必须拒绝");
        full.get(plainSlot).remove(REMAP);
        assertInvalid(() -> FixtureNodeState.validateAggregate(plan, full), "缺少未计划类型的状态也必须拒绝");
    }

    @Test
    @DisplayName("聚合应只返回失败与阻断，并按槽位令牌和节点类型排序")
    void aggregateReportsFailuresAndBlocksInStableOrder() {
        var states = evaluateBothSlots(Set.of(COMPILE), Set.of(REMAP));
        var expected = List.of(plainSlot, remapSlot).stream()
                .sorted(Comparator.comparing(FixtureTargetSlot::token))
                .flatMap(slot -> (slot.equals(plainSlot)
                        ? Stream.of(COMPILE, PACKAGE, PROCESS_MIXINS, PROCESS_RESOURCES, VERIFY)
                        : Stream.of(PACKAGE, REMAP, VERIFY)).map(type -> nodeId(slot, type)))
                .toList();

        var actual = FixtureNodeState.validateAggregate(plan, states).stream().map(FixtureNodeState::nodeId).toList();
        assertEquals(expected, actual, "聚合不得按输入顺序、状态或拓扑顺序分组，也不得报告成功或未计划节点");
    }

    @Test
    @DisplayName("聚合应拒绝形状正确但内容不符的结果摘要和阻断关系")
    void aggregateChecksDigestAndActualBlockerStatus() throws IOException {
        var successful = evaluateBothSlots(Set.of(), Set.of());
        var verify = successful.get(plainSlot).get(VERIFY);
        successful.get(plainSlot).put(VERIFY, readEdit(plainSlot, VERIFY, verify,
                json -> json.put("fixtureResultSha256", differentDigest(verify.fixtureResultSha256()))));
        assertInvalid(() -> FixtureNodeState.validateAggregate(plan, successful), "没有后继的节点也须校验自身结果摘要");

        var withFailure = evaluateBothSlots(Set.of(PROCESS_MIXINS), Set.of());
        var packaged = withFailure.get(plainSlot).get(PACKAGE);
        withFailure.get(plainSlot).put(PACKAGE, readEdit(plainSlot, PACKAGE, packaged,
                json -> json.putArray("blockedBy").add(nodeId(plainSlot, COMPILE))));
        assertInvalid(() -> FixtureNodeState.validateAggregate(plan, withFailure), "实际成功的直接前置不能被列为阻断者");
    }

    private static PlannerTargetInput withRemapOnlyBackend(PlannerTargetInput input) {
        var original = input.backend();
        var backend = new BackendCapabilitySnapshot(original.backendId(), original.profileVersion(),
                original.capabilities(), Set.of(PREPARE_DEVELOPMENT_CLASSPATH.name(), COMPILE.name(),
                        REMAP.name(), PACKAGE.name(), VERIFY.name()), true);
        return new PlannerTargetInput(input.recordId(), input.mapping(), input.overlay(), backend);
    }

    private static BuildPlan buildPlan(PlannerRequest request, String planId) {
        return assertInstanceOf(BuildPlanResult.Success.class, BuildPlanBuilder.build(request, planId),
                "双目标请求应形成合法计划").plan();
    }

    private FixtureNodeState evaluateDatabase(FixtureTargetSlot slot) {
        return evaluateNode(plan, slot, RESOLVE_DATABASE, false, Map.of());
    }

    private static FixtureNodeState evaluateNode(FixtureExecutionPlan plan, FixtureTargetSlot slot, BuildNodeType type,
            boolean fixtureFailure, Map<BuildNodeType, FixtureNodeState> sources) {
        var prepared = FixtureNodeState.prepare(plan, slot, type, sources);
        return prepared.immediate() == null ? runNode(plan, slot, type, prepared.predecessorDigests(), fixtureFailure)
                : prepared.immediate();
    }

    private static FixtureNodeState runNode(FixtureExecutionPlan plan, FixtureTargetSlot slot, BuildNodeType type,
            Map<String, String> digests, boolean fixtureFailure) {
        var node = plan.node(slot, type).orElseThrow(() -> new AssertionError("测试计划缺少节点：" + type));
        return FixtureNodeState.run(plan.planId(), plan.planSha256(), slot, type, node.id(),
                FixtureNodeState.encodeTarget(node.target()), digests, fixtureFailure);
    }

    private Map<BuildNodeType, FixtureNodeState> evaluateSlot(FixtureTargetSlot slot, Set<BuildNodeType> failures) {
        Map<BuildNodeType, FixtureNodeState> states = new EnumMap<>(BuildNodeType.class);
        for (var type : EVALUATION_ORDER) {
            Map<BuildNodeType, FixtureNodeState> sources = new LinkedHashMap<>();
            // 刻意逆序喂入真实前置，不能由调用方碰巧提供摘要或阻断列表所需的顺序。
            plan.node(slot, type).stream()
                    .flatMap(node -> plan.predecessors(node).stream())
                    .sorted(Comparator.comparing(FixtureExecutionPlan.Node::id).reversed())
                    .forEach(node -> sources.put(node.type(), states.get(node.type())));
            states.put(type, evaluateNode(plan, slot, type, failures.contains(type), sources));
        }
        return states;
    }

    private Map<FixtureTargetSlot, Map<BuildNodeType, FixtureNodeState>> evaluateBothSlots(
            Set<BuildNodeType> plainFailures, Set<BuildNodeType> remapFailures) {
        Map<FixtureTargetSlot, Map<BuildNodeType, FixtureNodeState>> all = new LinkedHashMap<>();
        for (var slot : List.of(plainSlot, remapSlot).stream()
                .sorted(Comparator.comparing(FixtureTargetSlot::token).reversed()).toList()) {
            var states = evaluateSlot(slot, slot.equals(plainSlot) ? plainFailures : remapFailures);
            Map<BuildNodeType, FixtureNodeState> byType = new LinkedHashMap<>();
            Arrays.stream(BuildNodeType.values()).sorted(Comparator.comparing(BuildNodeType::name).reversed())
                    .forEach(type -> byType.put(type, states.get(type)));
            all.put(slot, byType);
        }
        return all;
    }

    private void assertSuccessDigest(FixtureTargetSlot slot, Map<BuildNodeType, FixtureNodeState> states,
            BuildNodeType type, BuildNodeType... directPredecessors) throws IOException, NoSuchAlgorithmException {
        Map<String, String> inputs = new LinkedHashMap<>();
        for (var predecessor : directPredecessors) {
            inputs.put(nodeId(slot, predecessor), states.get(predecessor).fixtureResultSha256());
        }
        assertState(slot, type, states.get(type), Status.SUCCEEDED, expectedDigest(nodeId(slot, type), inputs), List.of());
    }

    private static String expectedDigest(String id, Map<String, String> directResults) throws NoSuchAlgorithmException {
        var digest = MessageDigest.getInstance("SHA-256");
        digest.update(("AICL-FIXTURE-NODE-v1\n" + id + "\n").getBytes(UTF_8));
        for (var entry : new TreeMap<>(directResults).entrySet()) {
            digest.update((entry.getKey() + "=" + entry.getValue() + "\n").getBytes(UTF_8));
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private void assertState(FixtureTargetSlot slot, BuildNodeType type, FixtureNodeState actual,
            Status status, String resultDigest, List<String> blockedBy) throws IOException {
        var id = status == Status.NOT_PLANNED ? null : nodeId(slot, type);
        var expected = JSON.createObjectNode()
                .put("planId", wirePlan.planId())
                .put("planSha256", wirePlan.planSha256())
                .put("slotToken", slot.token())
                .put("minecraftVersion", slot.minecraftVersion())
                .put("loaderId", slot.loaderId().value())
                .put("type", type.name())
                .put("nodeId", id);
        expected.set("target", id == null ? JSON.getNodeFactory().nullNode() : targetOf(id));
        expected.put("status", status.name());
        blockedBy.forEach(expected.putArray("blockedBy")::add);
        expected.put("fixtureResultSha256", resultDigest);
        var context = slot.minecraftVersion() + " 的 " + type;
        assertNotNull(actual, context + " 应产生对应节点状态");
        assertEquals(status, actual.status(), context + " 应返回预期状态");
        byte[] expectedBytes = JSON.writeValueAsBytes(expected);
        byte[] actualBytes = actual.jsonBytes();
        assertArrayEquals(expectedBytes, actualBytes, context + " 应保持既有状态的字段顺序和原始字节");
        var reread = FixtureNodeState.read(actualBytes, plan, slot, type);
        assertArrayEquals(expectedBytes, reread.jsonBytes(), context + " 的完整状态读回后应保持原始字节");
    }

    private String nodeId(FixtureTargetSlot slot, BuildNodeType type) {
        return plan.node(slot, type).orElseThrow(() -> new AssertionError("测试计划缺少节点：" + type)).id();
    }

    private List<String> sortedNodeIds(FixtureTargetSlot slot, BuildNodeType... types) {
        return Arrays.stream(types).map(type -> nodeId(slot, type)).sorted().toList();
    }

    private JsonNode targetOf(String id) {
        for (var node : planNodes) {
            if (id.equals(node.path("id").asText())) {
                return node.path("target");
            }
        }
        throw new AssertionError("编出的 v1 计划缺少对应节点：" + id);
    }

    private FixtureNodeState readEdit(FixtureTargetSlot slot, BuildNodeType type, FixtureNodeState state,
            Consumer<ObjectNode> edit) throws IOException {
        var json = stateJson(state);
        edit.accept(json);
        return FixtureNodeState.read(JSON.writeValueAsBytes(json), plan, slot, type);
    }

    private static ObjectNode stateJson(FixtureNodeState state) throws IOException {
        return assertInstanceOf(ObjectNode.class, JSON.readTree(state.jsonBytes()), "节点状态应是 JSON 对象");
    }

    private static Arguments invalid(String reason, Consumer<ObjectNode> edit) {
        return Arguments.of(reason, edit);
    }

    private static String differentDigest(String digest) {
        var last = digest.length() - 1;
        return digest.substring(0, last) + (digest.charAt(last) == '0' ? '1' : '0');
    }

    private static void assertInvalid(Executable operation, String reason) {
        var exception = assertThrows(FixtureExecutionException.class, operation, reason);
        assertEquals("AICL-EXECUTION-STATE-INVALID", exception.code(), reason + "：应提供稳定状态错误码");
        assertFalse(exception.fieldPath().isBlank(), reason + "：应提供逻辑字段路径");
    }
}
