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
import static cn.allinmc.loom.model.BuildNodeType.RESOLVE_SOURCE_OVERLAY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.engine.internal.planner.DagRules;
import cn.allinmc.loom.model.BuildDag;
import cn.allinmc.loom.model.BuildDagContext;
import cn.allinmc.loom.model.BuildDagResult;
import cn.allinmc.loom.model.BuildEdge;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildNodeType;
import cn.allinmc.loom.model.JavaAvailability;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.PlannerDiagnostic;
import cn.allinmc.loom.model.PlannerDiagnosticCode;
import cn.allinmc.loom.model.PlannerMappingIdentity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("独立校验候选构建图")
class BuildDagValidatorTest {
    private static final BuildNode.Database DATABASE = new BuildNode.Database(1, "snapshot", "a".repeat(64));
    private static final BuildNode.Inputs INPUTS = new BuildNode.Inputs(DATABASE, "b".repeat(64),
            new JavaRoleRequirements(17, 21, 21, 17), new JavaAvailability(21, Set.of(21), Set.of(21), Set.of(17)));
    private static final BuildNode.Target FIRST = target("0.16.9");
    private static final BuildNode.Target SECOND = target("0.16.10");
    private static final Set<BuildNodeType> BASE = Set.of(RESOLVE_DATABASE, RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY);
    private static final Set<BuildNodeType> PIPELINE = Set.of(RESOLVE_DATABASE, RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY,
            PREPARE_DEVELOPMENT_CLASSPATH, COMPILE, PROCESS_RESOURCES, PROCESS_MIXINS, PACKAGE);
    private static final PlannerDiagnostic DECLARATION = new PlannerDiagnostic(
            PlannerDiagnosticCode.BACKEND_CAPABILITY_MISSING, "skipped-z", "backend.plannedNodeTypes", "另一个目标缺少声明");
    private static final PlannerDiagnostic SKIPPED = new PlannerDiagnostic(
            PlannerDiagnosticCode.TARGET_UNAVAILABLE, "skipped-a", "recordId", "目标记录不存在");

    @Test
    @DisplayName("同一完整元组被声明两次不能按先到或后到覆盖，倒置声明仍得到相同失败")
    void rejectsConflictingPlansRegardlessOfOrder() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        var original = plan(FIRST, BASE);
        var alteredInputs = new BuildNode.Inputs(DATABASE, "d".repeat(64), INPUTS.javaRequirements(), INPUTS.javaAvailability());
        var conflicting = new BuildDagContext.TargetPlan(target("0.16.9"), alteredInputs, BASE, false);
        var forward = checkedFailure(raw, original, conflicting);
        var reversed = checkedFailure(raw, conflicting, original);
        assertEquals(forward, reversed, "候选节点只匹配第一份输入时，反转冲突计划也不能改变完整失败结果");
        assertTrue(forward.diagnostics().stream().anyMatch(d -> d.code().value().equals("AICL-PLAN-IDENTITY-MISMATCH")
                && d.fieldPath().contains(id(FIRST, RESOLVE_DATABASE))), "诊断应能按稳定目标标识定位到声明冲突");
    }

    @Test
    @DisplayName("节点与目标计划一致也不能绕过图级数据库快照身份")
    void rejectsPlanDatabaseDifferentFromContextDatabase() {
        var other = new BuildNode.Database(DATABASE.schema(), "other-snapshot", DATABASE.contentSha256());
        var inputs = new BuildNode.Inputs(other, INPUTS.overlaySha256(), INPUTS.javaRequirements(), INPUTS.javaAvailability());
        var raw = new RawGraph();
        raw.addBase(FIRST);
        raw.nodes.replaceAll(n -> new BuildNode(n.id(), n.targetId(), n.target(), n.type(), inputs));
        failure(raw, "AICL-PLAN-IDENTITY-MISMATCH", new BuildDagContext.TargetPlan(FIRST, inputs, BASE, false));
    }

    @Test
    @DisplayName("计划和候选图同时漏掉基础覆盖节点，仍应报告缺少必需前置")
    void rejectsContextOmittingBaseType() {
        var raw = new RawGraph();
        raw.nodes.addAll(List.of(node(FIRST, RESOLVE_DATABASE), node(FIRST, RESOLVE_MAPPING)));
        raw.edges.add(edge(FIRST, RESOLVE_DATABASE, RESOLVE_MAPPING));
        failure(raw, "AICL-PLAN-PREREQUISITE-MISSING", plan(FIRST, Set.of(RESOLVE_DATABASE, RESOLVE_MAPPING)));
    }

    @Test
    @DisplayName("无后端目标不能通过自行声明合法的可选节点来授权该节点")
    void rejectsOptionalNodeInBackendlessPlan() {
        var target = new BuildNode.Target(FIRST.recordId(), FIRST.minecraftVersion(), FIRST.loaderId(), FIRST.loaderVersion(),
                null, null, FIRST.mappingIdentity());
        var raw = new RawGraph();
        raw.addBase(target);
        raw.nodes.add(node(target, RESOLVE_LOADER_ARTIFACTS));
        raw.edges.add(edge(target, RESOLVE_DATABASE, RESOLVE_LOADER_ARTIFACTS));
        failure(raw, "AICL-BACKEND-CAPABILITY-MISSING", plan(target,
                Set.of(RESOLVE_DATABASE, RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY, RESOLVE_LOADER_ARTIFACTS)));
    }

    @ParameterizedTest(name = "重映射要求为 {0}，有效节点集合相反")
    @ValueSource(booleans = {true, false})
    @DisplayName("重映射要求与有效类型必须双向一致，即使候选节点与类型声明吻合")
    void rejectsContradictoryRemapRequirement(boolean required) {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        var types = EnumSet.copyOf(BASE);
        if (!required) {
            types.addAll(List.of(PREPARE_DEVELOPMENT_CLASSPATH, COMPILE, REMAP));
            raw.nodes.addAll(List.of(node(FIRST, PREPARE_DEVELOPMENT_CLASSPATH), node(FIRST, COMPILE), node(FIRST, REMAP)));
            raw.edges.addAll(List.of(edge(FIRST, RESOLVE_MAPPING, PREPARE_DEVELOPMENT_CLASSPATH),
                    edge(FIRST, RESOLVE_SOURCE_OVERLAY, PREPARE_DEVELOPMENT_CLASSPATH),
                    edge(FIRST, PREPARE_DEVELOPMENT_CLASSPATH, COMPILE), edge(FIRST, COMPILE, REMAP)));
        }
        failure(raw, "AICL-BACKEND-CAPABILITY-MISSING", new BuildDagContext.TargetPlan(FIRST, INPUTS, types, required));
    }

    @Test
    @DisplayName("重复边不能被提交边集合静默去重")
    void rejectsRepeatedDirectEdge() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        raw.edges.add(edge(FIRST, RESOLVE_DATABASE, RESOLVE_MAPPING));
        failure(raw, "AICL-PLAN-IDENTITY-MISMATCH", plan(FIRST, BASE));
    }

    @Test
    @DisplayName("边端点存在且方向正确也不能用另一条规则的原因替换")
    void rejectsWrongReasonForExistingEdge() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        raw.edges.set(0, new BuildEdge(id(FIRST, RESOLVE_DATABASE), id(FIRST, RESOLVE_MAPPING),
                "RESOLVE_DATABASE->RESOLVE_SOURCE_OVERLAY"));
        failure(raw, "AICL-PLAN-IDENTITY-MISMATCH", plan(FIRST, BASE));
    }

    @Test
    @DisplayName("原始列表中的重复节点即使完全相同也应使整图失败")
    void rejectsDuplicateIdBeforeIndexing() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        raw.nodes.add(raw.nodes.get(0));
        failure(raw, "AICL-PLAN-NODE-DUPLICATE", plan(FIRST, BASE));
    }

    @ParameterizedTest(name = "未知端点位于起点：{0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("任一端点不存在都应拒绝提交图")
    void rejectsUnknownEndpoint(boolean unknownSource) {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        String unknown = id(SECOND, unknownSource ? RESOLVE_DATABASE : RESOLVE_MAPPING);
        raw.edges.add(new BuildEdge(unknownSource ? unknown : id(FIRST, RESOLVE_DATABASE),
                unknownSource ? id(FIRST, RESOLVE_MAPPING) : unknown, "RESOLVE_DATABASE->RESOLVE_MAPPING"));
        failure(raw, "AICL-PLAN-EDGE-UNKNOWN", plan(FIRST, BASE));
    }

    @Test
    @DisplayName("自环使用专用诊断，不能当成无影响的冗余边")
    void rejectsSelfLoop() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        raw.edges.add(edge(FIRST, RESOLVE_MAPPING, RESOLVE_MAPPING));
        failure(raw, "AICL-PLAN-SELF-CYCLE", plan(FIRST, BASE));
    }

    @Test
    @DisplayName("环诊断只列出准备和编译，不含被阻塞的打包、资源分支或独立目标")
    void reportsOnlyMembersOfStronglyConnectedComponent() {
        var raw = pipeline();
        raw.addBase(SECOND);
        raw.edges.add(edge(FIRST, COMPILE, PREPARE_DEVELOPMENT_CLASSPATH));
        var diagnostics = failure(raw, "AICL-PLAN-CYCLE", plan(FIRST, PIPELINE), plan(SECOND, BASE));
        var pattern = Pattern.compile("v1:[0-9a-f]{64}");
        var members = diagnostics.stream().flatMap(diagnostic -> pattern.matcher(
                        diagnostic.fieldPath() + " " + diagnostic.message()).results())
                .map(match -> match.group()).collect(Collectors.toSet());
        assertEquals(Set.of(id(FIRST, PREPARE_DEVELOPMENT_CLASSPATH), id(FIRST, COMPILE)), members,
                "只能把真正强连通的节点标识列为环成员");
    }

    @Test
    @DisplayName("两个独立目标各自成环时分开报告，成员按标识排序且置换输入不改变诊断")
    void reportsIndependentCyclesSeparatelyAndInStableOrder() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        raw.addBase(SECOND);
        raw.edges.add(edge(FIRST, RESOLVE_MAPPING, RESOLVE_DATABASE));
        raw.edges.add(edge(SECOND, RESOLVE_SOURCE_OVERLAY, RESOLVE_DATABASE));
        var first = plan(FIRST, BASE);
        var second = plan(SECOND, BASE);
        var forward = checkedFailure(raw, first, second);
        var components = forward.diagnostics().stream().filter(d -> d.code().value().equals("AICL-PLAN-CYCLE"))
                .map(d -> Pattern.compile("v1:[0-9a-f]{64}").matcher(d.message()).results().map(m -> m.group()).toList())
                .toList();
        assertEquals(2, components.size(), "每个独立强连通分量应产生且仅产生一条环诊断");
        var expected = Set.of(List.of(id(FIRST, RESOLVE_MAPPING), id(FIRST, RESOLVE_DATABASE)).stream().sorted().toList(),
                List.of(id(SECOND, RESOLVE_SOURCE_OVERLAY), id(SECOND, RESOLVE_DATABASE)).stream().sorted().toList());
        assertEquals(expected, Set.copyOf(components), "每条诊断应按标识升序列出本目标的两个成员，不应混入另一个目标或下游");
        Collections.reverse(raw.nodes);
        Collections.reverse(raw.edges);
        assertEquals(forward, checkedFailure(raw, second, first), "置换节点、边和目标后全部失败诊断应逐项一致");
    }

    @Test
    @DisplayName("显示标识相同但加载器版本不同的目标不能相互借用前置")
    void rejectsEdgeAcrossFullTargetTuples() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        raw.addBase(SECOND);
        assertEquals(FIRST.displayId(), SECOND.displayId(), "两个目标应故意共用显示标识");
        raw.edges.add(new BuildEdge(id(FIRST, RESOLVE_DATABASE), id(SECOND, RESOLVE_MAPPING),
                "RESOLVE_DATABASE->RESOLVE_MAPPING"));
        failure(raw, "AICL-PLAN-CROSS-TARGET-DEPENDENCY", plan(FIRST, BASE), plan(SECOND, BASE));
    }

    @Test
    @DisplayName("冒用另一元组的规范节点标识，即使边端点都存在也应失败")
    void rejectsImpersonatedNodeId() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        String forged = id(SECOND, RESOLVE_MAPPING);
        raw.nodes.set(1, new BuildNode(forged, FIRST.displayId(), FIRST, RESOLVE_MAPPING, INPUTS));
        raw.edges.set(0, new BuildEdge(id(FIRST, RESOLVE_DATABASE), forged, "RESOLVE_DATABASE->RESOLVE_MAPPING"));
        failure(raw, "AICL-PLAN-IDENTITY-MISMATCH", plan(FIRST, BASE));
    }

    @Test
    @DisplayName("节点地址正确但覆盖摘要与可信上下文不同也应失败")
    void rejectsMismatchedInputMetadata() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        var altered = new BuildNode.Inputs(DATABASE, "d".repeat(64), INPUTS.javaRequirements(), INPUTS.javaAvailability());
        raw.nodes.set(1, new BuildNode(id(FIRST, RESOLVE_MAPPING), FIRST.displayId(), FIRST, RESOLVE_MAPPING, altered));
        failure(raw, "AICL-PLAN-IDENTITY-MISMATCH", plan(FIRST, BASE));
    }

    @Test
    @DisplayName("节点类型未经目标声明时，即使前置齐全也必须报告能力缺失")
    void rejectsUnauthorizedNodeType() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        raw.nodes.add(node(FIRST, RESOLVE_LOADER_ARTIFACTS));
        raw.edges.add(edge(FIRST, RESOLVE_DATABASE, RESOLVE_LOADER_ARTIFACTS));
        failure(raw, "AICL-BACKEND-CAPABILITY-MISSING", plan(FIRST, BASE));
    }

    @Test
    @DisplayName("删除承诺生成的叶节点及其入边，不能把剩余片段视为完整")
    void rejectsMissingExpectedNodeWithoutDanglingEdges() {
        var raw = pipeline();
        raw.nodes.removeIf(node -> node.type() == PACKAGE);
        raw.edges.removeIf(edge -> edge.to().equals(id(FIRST, PACKAGE)));
        failure(raw, "AICL-PLAN-PREREQUISITE-MISSING", plan(FIRST, PIPELINE));
    }

    @Test
    @DisplayName("双分支直接汇入打包时可发布完整图，删除编译的直接前置后必须失败")
    void requiresDirectPreparationBeforeCompilation() {
        var raw = pipeline();
        var expected = plan(FIRST, PIPELINE);
        var dag = success(raw, List.of(expected), List.of(DECLARATION));
        assertEquals(PIPELINE.size(), dag.topologicalOrder().size(), "合法基线应覆盖全部已声明节点");
        assertTrue(raw.edges.remove(edge(FIRST, PREPARE_DEVELOPMENT_CLASSPATH, COMPILE)), "基线中应包含准备到编译的直接边");
        failure(raw, "AICL-PLAN-PREREQUISITE-MISSING", expected);
    }

    @ParameterizedTest(name = "删除 {0} 到打包的直接边")
    @EnumSource(value = BuildNodeType.class, names = {"COMPILE", "PROCESS_RESOURCES", "PROCESS_MIXINS"})
    @DisplayName("打包必须接收每条直接边；其他分支或经资源节点可达都不能替代")
    void rejectsMissingDirectPackageEdge(BuildNodeType predecessor) {
        var raw = pipeline();
        assertTrue(raw.edges.remove(edge(FIRST, predecessor, PACKAGE)), "基线中应有待删除的直接边");
        failure(raw, "AICL-PLAN-PREREQUISITE-MISSING", plan(FIRST, PIPELINE));
    }

    @Test
    @DisplayName("就绪集合每步取最小标识，置换输入不影响节点、边、诊断和完整拓扑序")
    void selectsSmallestReadyIdAfterEveryRemoval() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        raw.addBase(SECOND);
        var first = plan(FIRST, BASE);
        var second = plan(SECOND, BASE);
        var dag = success(raw, List.of(first, second), List.of(DECLARATION, SKIPPED));
        // 首个数据库完成后，新就绪的映射、覆盖标识都比仍在等待的第二个数据库小。
        var order = List.of(id(FIRST, RESOLVE_DATABASE), id(FIRST, RESOLVE_MAPPING), id(FIRST, RESOLVE_SOURCE_OVERLAY),
                id(SECOND, RESOLVE_DATABASE), id(SECOND, RESOLVE_MAPPING), id(SECOND, RESOLVE_SOURCE_OVERLAY));
        assertEquals(order, dag.topologicalOrder(), "新就绪的更小标识必须抢在原有就绪节点之前出队");
        var nodes = raw.nodes.stream().sorted(Comparator.comparing(BuildNode::id)).toList();
        var edges = raw.edges.stream().sorted(Comparator.comparing(BuildEdge::from)
                .thenComparing(BuildEdge::to).thenComparing(BuildEdge::reason)).toList();
        assertEquals(nodes, dag.nodes(), "节点列表按标识排列，而不是使用拓扑顺序");
        assertEquals(edges, dag.edges(), "边按起点、终点和原因排列");
        assertEquals(List.of(SKIPPED, DECLARATION), dag.diagnostics(), "诊断应完整保留并规范排序");

        Collections.reverse(raw.nodes);
        Collections.reverse(raw.edges);
        var permuted = success(raw, List.of(second, first), List.of(SKIPPED, DECLARATION));
        raw.nodes.clear();
        raw.edges.clear();
        assertEquals(nodes, permuted.nodes(), "置换或清空原始节点列表不应改变输出");
        assertEquals(edges, permuted.edges(), "置换或清空原始边列表不应改变输出");
        assertEquals(dag.diagnostics(), permuted.diagnostics(), "置换上下文诊断不应改变输出");
        assertEquals(order, permuted.topologicalOrder(), "置换目标、节点和边不应改变出队次序");
        assertThrows(UnsupportedOperationException.class, permuted.nodes()::clear, "已公布的节点不可修改");
        assertThrows(UnsupportedOperationException.class, permuted.edges()::clear, "已公布的边不可修改");
        assertThrows(UnsupportedOperationException.class, permuted.diagnostics()::clear, "已公布的诊断不可修改");
        assertThrows(UnsupportedOperationException.class, permuted.topologicalOrder()::clear, "已公布的拓扑顺序不可修改");
    }

    private static BuildNode.Target target(String loaderVersion) {
        return new BuildNode.Target("fixture-record", "1.21.1", LoaderId.FABRIC, loaderVersion, "fixture-backend", "p1",
                new PlannerMappingIdentity("fixture", "v1", "official", "named", "c".repeat(64)));
    }

    private static BuildDagContext.TargetPlan plan(BuildNode.Target target, Set<BuildNodeType> expected) {
        return new BuildDagContext.TargetPlan(target, INPUTS, expected, false);
    }

    private static String id(BuildNode.Target target, BuildNodeType type) {
        return DagRules.nodeId(target, type);
    }

    private static BuildNode node(BuildNode.Target target, BuildNodeType type) {
        return new BuildNode(id(target, type), target.displayId(), target, type, INPUTS);
    }

    private static BuildEdge edge(BuildNode.Target target, BuildNodeType from, BuildNodeType to) {
        return new BuildEdge(id(target, from), id(target, to), from.name() + "->" + to.name());
    }

    // 候选列表按规格手写，不从上下文、构建器或生产前置规则推导。
    private static class RawGraph {
        private final List<BuildNode> nodes = new ArrayList<>();
        private final List<BuildEdge> edges = new ArrayList<>();

        private void addBase(BuildNode.Target target) {
            nodes.add(node(target, RESOLVE_DATABASE));
            nodes.add(node(target, RESOLVE_MAPPING));
            nodes.add(node(target, RESOLVE_SOURCE_OVERLAY));
            edges.add(edge(target, RESOLVE_DATABASE, RESOLVE_MAPPING));
            edges.add(edge(target, RESOLVE_DATABASE, RESOLVE_SOURCE_OVERLAY));
        }
    }

    private static RawGraph pipeline() {
        var raw = new RawGraph();
        raw.addBase(FIRST);
        for (var type : List.of(PREPARE_DEVELOPMENT_CLASSPATH, COMPILE, PROCESS_RESOURCES, PROCESS_MIXINS, PACKAGE)) {
            raw.nodes.add(node(FIRST, type));
        }
        raw.edges.addAll(List.of(edge(FIRST, RESOLVE_MAPPING, PREPARE_DEVELOPMENT_CLASSPATH),
                edge(FIRST, RESOLVE_SOURCE_OVERLAY, PREPARE_DEVELOPMENT_CLASSPATH),
                edge(FIRST, PREPARE_DEVELOPMENT_CLASSPATH, COMPILE), edge(FIRST, COMPILE, PROCESS_RESOURCES),
                edge(FIRST, COMPILE, PROCESS_MIXINS), edge(FIRST, COMPILE, PACKAGE),
                edge(FIRST, PROCESS_RESOURCES, PACKAGE), edge(FIRST, PROCESS_MIXINS, PACKAGE)));
        return raw;
    }

    private static BuildDag success(RawGraph raw, List<BuildDagContext.TargetPlan> plans, List<PlannerDiagnostic> diagnostics) {
        var context = new BuildDagContext(DATABASE, plans, diagnostics);
        var result = BuildDagValidator.validate(context, raw.nodes, raw.edges);
        return assertInstanceOf(BuildDagResult.Success.class, result, "合法图应成功：" + result.diagnostics()).dag();
    }

    private static BuildDagResult.Failure checkedFailure(RawGraph raw, BuildDagContext.TargetPlan... plans) {
        var context = new BuildDagContext(DATABASE, List.of(plans), List.of(DECLARATION));
        var result = BuildDagValidator.validate(context, raw.nodes, raw.edges);
        var failure = assertInstanceOf(BuildDagResult.Failure.class, result, "结构失败不能发布部分图或拓扑前缀");
        var diagnostics = failure.diagnostics();
        assertEquals(1, Collections.frequency(diagnostics, DECLARATION), "整图失败必须原样保留恰好一份已有声明诊断");
        assertEquals(PlannerDiagnostic.sorted(diagnostics), diagnostics, "全部失败诊断应按稳定顺序排列");
        return failure;
    }

    private static List<PlannerDiagnostic> failure(RawGraph raw, String code, BuildDagContext.TargetPlan... plans) {
        var diagnostics = checkedFailure(raw, plans).diagnostics();
        var matching = diagnostics.stream().filter(diagnostic -> !diagnostic.equals(DECLARATION))
                .filter(diagnostic -> diagnostic.code().value().equals(code)).toList();
        assertTrue(!matching.isEmpty(), () -> "应有独立的结构诊断 " + code + "，实际为：" + diagnostics);
        return matching;
    }
}
