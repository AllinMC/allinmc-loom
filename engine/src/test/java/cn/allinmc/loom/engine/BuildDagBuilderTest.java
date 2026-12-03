package cn.allinmc.loom.engine;

import static cn.allinmc.loom.engine.BuildDagBuilderFixture.AVAILABLE;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.BACKEND;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.DATABASE;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.INPUTS;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.MC;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.OTHER;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.OVERLAY;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.PROFILE;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.REQUIRED;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.Target;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.backend;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.BackendCapabilitySnapshot;
import cn.allinmc.loom.model.BuildDag;
import cn.allinmc.loom.model.BuildDagResult;
import cn.allinmc.loom.model.BuildEdge;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.JavaAvailability;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.PlannerPolicy;
import cn.allinmc.loom.model.PlannerRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("从已解析目标构建确定性内存图")
class BuildDagBuilderTest {
    private static final String PREPARE = "PREPARE_DEVELOPMENT_CLASSPATH";
    private static final List<String> BASE = List.of("RESOLVE_DATABASE->RESOLVE_MAPPING",
            "RESOLVE_DATABASE->RESOLVE_SOURCE_OVERLAY");
    private static final List<String> COMPILE_PATH = List.of("RESOLVE_MAPPING->PREPARE_DEVELOPMENT_CLASSPATH",
            "RESOLVE_SOURCE_OVERLAY->PREPARE_DEVELOPMENT_CLASSPATH", "PREPARE_DEVELOPMENT_CLASSPATH->COMPILE");

    @ParameterizedTest(name = "不完整声明 {0}，要求重映射：{1}")
    @CsvSource({
        "compile,false,AICL-PLAN-PREREQUISITE-MISSING",
        "PACKAGE,false,AICL-PLAN-PREREQUISITE-MISSING",
        "VERIFY,false,AICL-PLAN-PREREQUISITE-MISSING",
        "prepare,false,AICL-BACKEND-CAPABILITY-MISSING",
        "compıle,false,AICL-BACKEND-CAPABILITY-MISSING",
        "PREPARE_DEVELOPMENT_CLASSPATH compile PACKAGE,true,AICL-BACKEND-CAPABILITY-MISSING"
    })
    @DisplayName("声明错误应连基础节点一起排除，保留独立目标的全部直接边")
    void invalidDeclarationDiscardsOnlyItsTarget(String declaration, boolean remap, String code) {
        var good = new Target(MC, backend(false, PREPARE, "compile", "PACKAGE"));
        var bad = new Target(OTHER, backend(remap, declaration.split(" ")));
        var request = request(bad, good);
        assertEquals(2, new PlannerTargetResolver().resolve(request).resolvedTargets().size(), "两个目标均应通过前一阶段");
        var dag = build(request);
        assertSingleTarget(dag, good, INPUTS, Stream.of(BASE, COMPILE_PATH, List.of("COMPILE->PACKAGE"))
                .flatMap(List::stream).toList());
        assertTrue(dag.diagnostics().stream().anyMatch(d -> d.code().value().equals(code)), "应报告声明错误的稳定诊断码");
        assertTrue(dag.diagnostics().stream().allMatch(d -> d.targetId().equals(bad.displayId())), "诊断只能归属错误目标");
        var excluded = build(request(bad));
        assertEmptyGraph(excluded);
        assertEquals(dag.diagnostics(), excluded.diagnostics(), "独立目标不应影响错误目标的诊断");
    }

    @Test
    @DisplayName("空请求应得到无节点、无边、无诊断的成功图")
    void emptyRequestReturnsEmptyDag() {
        var dag = build(request());
        assertEmptyGraph(dag);
        assertTrue(dag.diagnostics().isEmpty(), "空请求没有诊断");
    }

    @ParameterizedTest(name = "包含另一个有效目标：{0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("全部或部分目标被解析器跳过时，其诊断应原样透传一次")
    void skippedTargetDiagnosticsPassThroughOnce(boolean includeGood) {
        var good = new Target(MC, backend(false));
        var skipped = new Target(OTHER, null);
        var request = includeGood ? request(good, skipped) : request(skipped);
        var resolution = new PlannerTargetResolver().resolve(request);
        assertEquals(1, resolution.skippedTargets().size(), "样例应恰好跳过一个目标");
        assertEquals(1, resolution.diagnostics().size(), "缺后端应产生一条解析诊断");
        var dag = build(request);
        assertEquals(resolution.diagnostics(), dag.diagnostics(), "不能漏传、重复追加或重写解析诊断");
        if (includeGood) {
            assertSingleTarget(dag, good, INPUTS, BASE);
        } else {
            assertEmptyGraph(dag);
        }
    }

    @ParameterizedTest(name = "显式提供后端：{0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("合法无后端或仅具备编译能力未声明节点时应只有三个基础节点和两条边")
    void onlyPlannedTypesCanAddBackendNodes(boolean present) {
        var target = new Target(MC, present ? backend(false) : null);
        var policy = new PlannerPolicy(Set.of(DatabaseStatus.STABLE), false, false, Set.of());
        var dag = build(request(INPUTS, policy, target));
        assertTrue(dag.diagnostics().isEmpty(), "空声明及允许缺后端都不应报错");
        assertSingleTarget(dag, target, INPUTS, BASE);
    }

    @ParameterizedTest(name = "重映射 {0}，资源 {1}，混入 {2}，游戏制品 {3}，加载器制品 {4}")
    @CsvSource({"true,true,true,true,true", "false,true,true,true,true", "true,true,false,true,false",
            "false,false,true,false,true", "false,false,false,false,false", "true,false,false,false,false"})
    @DisplayName("直接边应精确匹配独立制品、准备、编译、重映射及打包分支合流")
    void declaredBranchesHaveExactlyTheirDirectEdges(boolean remap, boolean resources, boolean mixins,
            boolean minecraftArtifact, boolean loaderArtifact) {
        var declared = new ArrayList<>(List.of("resolve_Database", PREPARE, "compile", "REMAP", "Package", "VERIFY"));
        var expected = new ArrayList<>(BASE);
        expected.addAll(COMPILE_PATH);
        if (minecraftArtifact) {
            declared.add("resolve_minecraft_artifacts");
            expected.add("RESOLVE_DATABASE->RESOLVE_MINECRAFT_ARTIFACTS");
            expected.add("RESOLVE_MINECRAFT_ARTIFACTS->PREPARE_DEVELOPMENT_CLASSPATH");
        }
        if (loaderArtifact) {
            declared.add("resolve_loader_artifacts");
            expected.add("RESOLVE_DATABASE->RESOLVE_LOADER_ARTIFACTS");
            expected.add("RESOLVE_LOADER_ARTIFACTS->PREPARE_DEVELOPMENT_CLASSPATH");
        }
        if (resources) {
            declared.add("PROCESS_RESOURCES");
            expected.add("COMPILE->PROCESS_RESOURCES");
            expected.add("PROCESS_RESOURCES->PACKAGE");
        }
        if (mixins) {
            declared.add("PROCESS_MIXINS");
            expected.add("COMPILE->PROCESS_MIXINS");
            expected.add("PROCESS_MIXINS->PACKAGE");
        }
        if (remap) {
            expected.add("COMPILE->REMAP");
            expected.add("REMAP->PACKAGE");
        } else {
            expected.add("COMPILE->PACKAGE");
        }
        expected.add("PACKAGE->VERIFY");
        var target = new Target(MC, backend(remap, declared.toArray(String[]::new)));
        var dag = build(request(target));
        assertTrue(dag.diagnostics().isEmpty(), "合法节点声明不应报告任何诊断");
        assertSingleTarget(dag, target, INPUTS, expected);
    }

    @Test
    @ResourceLock(Resources.LOCALE)
    @DisplayName("目标与能力声明顺序反转并切换到土耳其语时节点、边、诊断和拓扑序不变")
    void permutedInputsAndTurkishLocalePreserveOrderedOutputs() {
        var original = Locale.getDefault();
        var format = Locale.getDefault(Locale.Category.FORMAT);
        var display = Locale.getDefault(Locale.Category.DISPLAY);
        try {
            Locale.setDefault(Locale.ROOT);
            var left = build(permutedRequest(false));
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            var right = build(permutedRequest(true));
            assertEquals(9, left.nodes().size(), "六个节点的编译打包目标和三个基础节点的目标均应保留");
            assertEquals(2, left.diagnostics().size(), "两个独立的错误目标各有一条诊断");
            assertEquals(left.nodes(), right.nodes(), "节点及其顺序应保持一致");
            assertEquals(left.edges(), right.edges(), "边及其顺序应保持一致");
            assertEquals(left.diagnostics(), right.diagnostics(), "诊断及其顺序应保持一致");
            assertEquals(left.topologicalOrder(), right.topologicalOrder(), "多个可就绪目标的拓扑序应保持一致");
        } finally {
            Locale.setDefault(original);
            Locale.setDefault(Locale.Category.FORMAT, format);
            Locale.setDefault(Locale.Category.DISPLAY, display);
        }
    }

    private static PlannerRequest permutedRequest(boolean reverse) {
        var types = new ArrayList<>(List.of(PREPARE, "compile", "package"));
        var capabilities = new ArrayList<>(List.of("compile", "verify", "fixture"));
        if (reverse) {
            Collections.reverse(types);
            Collections.reverse(capabilities);
        }
        var backend = new BackendCapabilitySnapshot(BACKEND, PROFILE, new LinkedHashSet<>(capabilities),
                new LinkedHashSet<>(types), false);
        var first = new Target(MC, backend);
        var second = new Target(OTHER, backend(false));
        var excluded = new Target("1.20.2", backend(false, "VERIFY"));
        var skipped = new Target("1.20.3", null);
        return reverse ? request(skipped, excluded, second, first) : request(first, second, excluded, skipped);
    }

    @ParameterizedTest(name = "独立改变输入：{0}")
    @ValueSource(strings = {"数据库", "覆盖摘要", "主机候选", "编译候选", "运行候选", "工作候选", "工作要求"})
    @DisplayName("数据库、覆盖摘要或单个 Java 角色改变时全部类型均更新具名输入而不改变身份")
    void changingNamedInputsPreservesEveryNodeId(String change) {
        var target = new Target(MC, backend(true, PREPARE, "COMPILE", "PROCESS_RESOURCES", "PROCESS_MIXINS",
                "REMAP", "PACKAGE", "VERIFY", "RESOLVE_MINECRAFT_ARTIFACTS", "RESOLVE_LOADER_ARTIFACTS"));
        var before = build(request(target));
        var changed = changedInputs(change);
        var after = build(request(changed, PlannerPolicy.defaultPolicy(), target));
        assertNotEquals(INPUTS, changed, "样例应实际改变输入");
        assertEquals(12, before.nodes().size(), "应覆盖全部十二种节点");
        assertEquals(12L, before.nodes().stream().map(BuildNode::type).distinct().count(), "节点应覆盖十二个不同类型");
        assertEquals(typeIds(before), typeIds(after), "所有类型的节点地址均应独立于具名输入");
        assertEquals(before.edges(), after.edges(), "输入更换不改变依赖");
        assertTrue(before.nodes().stream().allMatch(n -> n.inputs().equals(INPUTS)), "原图应精确保留原始输入");
        assertTrue(after.nodes().stream().allMatch(n -> n.inputs().equals(changed)), "新图应精确保留更换后的各角色与候选");
    }

    private static BuildNode.Inputs changedInputs(String change) {
        var db = change.equals("数据库") ? new BuildNode.Database(2, "other-db", "d".repeat(64)) : DATABASE;
        var overlay = change.equals("覆盖摘要") ? "e".repeat(64) : OVERLAY;
        var roles = change.equals("工作要求") ? new JavaRoleRequirements(17, 11, 21, 8) : REQUIRED;
        var java = new JavaAvailability(change.equals("主机候选") ? 24 : AVAILABLE.hostJava(),
                change.equals("编译候选") ? Set.of(11, 18) : AVAILABLE.compilerJavas(),
                change.equals("运行候选") ? Set.of(21, 23) : AVAILABLE.runtimeJavas(),
                change.equals("工作候选") ? Set.of(8, 19) : AVAILABLE.workerJavas());
        return new BuildNode.Inputs(db, overlay, roles, java);
    }

    private static BuildDag build(PlannerRequest request) {
        var result = BuildDagBuilder.build(request);
        return assertInstanceOf(BuildDagResult.Success.class, result, "应返回已验证的成功图：" + result).dag();
    }

    private static void assertEmptyGraph(BuildDag dag) {
        assertTrue(dag.nodes().isEmpty(), "空图不能保留基础节点");
        assertTrue(dag.edges().isEmpty(), "空图不能保留直接边");
        assertTrue(dag.topologicalOrder().isEmpty(), "空图不能保留拓扑前缀");
    }

    private static Map<String, String> typeIds(BuildDag dag) {
        Map<String, String> ids = new HashMap<>();
        for (var node : dag.nodes()) {
            ids.put(node.type().name(), node.id());
        }
        assertEquals(dag.nodes().size(), ids.size(), "单个目标每种类型只能有一个节点");
        assertEquals(ids.size(), Set.copyOf(ids.values()).size(), "不同类型不得复用地址");
        return ids;
    }

    private static void assertSingleTarget(BuildDag dag, Target target, BuildNode.Inputs inputs, List<String> rules) {
        var ids = typeIds(dag);
        var expectedTypes = rules.stream().flatMap(rule -> Arrays.stream(rule.split("->"))).collect(Collectors.toSet());
        assertEquals(expectedTypes, ids.keySet(), "所有类型（含基础节点）必须无缺漏、无多余");
        for (var node : dag.nodes()) {
            assertEquals(target.displayId(), node.targetId(), "显示标识应属于保留目标");
            assertEquals(target.expectedTarget(), node.target(), "完整目标元组应来自保留目标");
            assertEquals(inputs, node.inputs(), "节点应保留各栏具名输入");
        }
        var expectedEdges = rules.stream().map(rule -> {
            var types = rule.split("->");
            return new BuildEdge(ids.get(types[0]), ids.get(types[1]), rule);
        }).toList();
        assertEquals(expectedEdges.size(), dag.edges().size(), "不得重复或遗漏直接边");
        assertEquals(Set.copyOf(expectedEdges), Set.copyOf(dag.edges()), "每条边的起止地址和理由都应与规格一致");
    }
}
