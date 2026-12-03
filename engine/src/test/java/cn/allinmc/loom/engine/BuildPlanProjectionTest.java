package cn.allinmc.loom.engine;

import static cn.allinmc.loom.engine.BuildDagBuilderFixture.AVAILABLE;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.BACKEND;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.DATABASE;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.INPUTS;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.MC;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.OTHER;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.OVERLAY;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.PROFILE;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.backend;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.request;
import static cn.allinmc.loom.engine.BuildPlanProjectionFixture.CHANGED_MAPPING;
import static cn.allinmc.loom.engine.BuildPlanProjectionFixture.TOOLCHAIN;
import static cn.allinmc.loom.engine.BuildPlanProjectionFixture.changedMapping;
import static cn.allinmc.loom.engine.BuildPlanProjectionFixture.incidentalMetadata;
import static cn.allinmc.loom.engine.BuildPlanProjectionFixture.orderedRequest;
import static cn.allinmc.loom.engine.BuildPlanProjectionFixture.unverified;
import static cn.allinmc.loom.engine.BuildPlanProjectionFixture.withTargets;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.engine.BuildDagBuilderFixture.Target;
import cn.allinmc.loom.engine.internal.planner.DagFragments;
import cn.allinmc.loom.model.BuildDag;
import cn.allinmc.loom.model.BuildDagResult;
import cn.allinmc.loom.model.BuildEdge;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildPlan;
import cn.allinmc.loom.model.BuildPlanResult;
import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.JavaAvailability;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.PlannerDiagnostic;
import cn.allinmc.loom.model.PlannerPolicy;
import cn.allinmc.loom.model.PlannerRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("从目标解析与已验证图生成可移植的计划正文")
class BuildPlanProjectionTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonNode EMPTY = JSON.createArrayNode();
    private static final String PLAN_ID = "projection-v1";
    private static final String UNBOUND = "0.0-fixture";
    private static final String BACKEND_MISSING = "AICL-BACKEND-CAPABILITY-MISSING";
    private static final String PREREQUISITE = "AICL-PLAN-PREREQUISITE-MISSING";
    private static final String UNVERIFIED = "AICL-TARGET-UNVERIFIED";
    private static final Target BASIC = new Target(MC, backend(false));

    @Nested
    @DisplayName("解析、跳过、排除与图失败的边界")
    class Outcomes {
        @ParameterizedTest(name = "同时保留合法目标：{0}")
        @ValueSource(booleans = {false, true})
        @DisplayName("全部或部分跳过时仍有成功正文；未绑定和已绑定的跳过项保留各自诊断")
        void skippedTargetsKeepNullableRecordAndSingleDiagnostics(boolean keepGood) throws IOException {
            var skipped = new Target(OTHER, null);
            var base = keepGood ? request(BASIC, skipped) : request(skipped);
            var targets = new ArrayList<>(base.snapshot().targets());
            targets.add(new LoomTarget(UNBOUND, LoaderId.FORGE));
            var r = withTargets(base, targets);
            var c = content(plan(r));
            assertDatabase(c);
            var requested = new ArrayList<>(List.of(requested(UNBOUND, "forge"), requested(OTHER, "fabric")));
            if (keepGood) {
                requested.add(requested(MC, "fabric"));
            }
            assertEquals(json(requested), c.path("requestedTargets"), "请求按版本优先排序，不从已绑定的记录反推");
            var a = new PlannerTargetResolver().resolve(r);
            assertEquals(List.of(BACKEND_MISSING, "AICL-TARGET-UNAVAILABLE"),
                    a.diagnostics().stream().map(d -> d.code().value()).toList(), "样例包含一个后端缺失和一个无记录事件");
            var expected = List.of(skipRow(skipped.displayId(), skipped.expectedTarget().recordId(), a.diagnostics().get(0)),
                    skipRow("forge-" + UNBOUND, null, a.diagnostics().get(1)));
            assertEquals(json(expected), c.path("skippedTargets"), "跳过行应保留可空记录标识和完整结构化诊断");
            assertEquals(diagnostics(a.diagnostics()), c.path("diagnostics"), "全局只投影一次解析诊断");
            assertEquals(EMPTY, c.path("excludedTargets"), "跳过不是构图排除");
            assertEquals(keepGood ? 1 : 0, rows(c.path("resolvedTargets")).size(), "解析成功数应与合法目标数一致");
            assertEquals(keepGood ? 3 : 0, rows(c.path("nodes")).size(), "不得为跳过项补基础节点");
            assertGraph(c, dag(r));
        }

        @Test
        @DisplayName("重复请求保留两次声明、两条跳过和两个原始诊断，不伪造显示标识碰撞的成功图")
        void duplicateRequestsRemainDistinctSkippedEvents() throws IOException {
            var t = new LoomTarget(MC, LoaderId.FABRIC);
            var r = withTargets(request(BASIC), List.of(t, t));
            var c = content(plan(r));
            var a = new PlannerTargetResolver().resolve(r);
            assertEquals(List.of("AICL-TARGET-INPUT-DUPLICATE", "AICL-TARGET-INPUT-DUPLICATE"),
                    a.diagnostics().stream().map(d -> d.code().value()).toList(), "重复声明应由公开解析入口逐条拒绝");
            var row = skipRow(BASIC.displayId(), BASIC.expectedTarget().recordId(), a.diagnostics().get(0));
            assertEquals(json(List.of(requested(MC, "fabric"), requested(MC, "fabric"))), c.path("requestedTargets"), "请求不可去重");
            assertEquals(json(List.of(row, row)), c.path("skippedTargets"), "两个声明各有自己的记录和诊断");
            assertEquals(diagnostics(a.diagnostics()), c.path("diagnostics"), "相同事件保留两次，不能合并也不能追加成四次");
            assertEmpty(c, "resolvedTargets", "excludedTargets", "nodes", "edges", "topologicalOrder");
        }

        @Test
        @DisplayName("单个显示标识同时绑定两条不同发行记录时公开解析器拒绝歧义，计划不猜测节点归属")
        void ambiguousDisplayIdDoesNotBecomeTwoSuccessfulTargets() throws IOException {
            var r = BuildPlanProjectionFixture.ambiguousRecords(request(BASIC));
            var c = content(plan(r));
            var a = new PlannerTargetResolver().resolve(r);
            assertEquals(1, a.diagnostics().size(), "单个请求的两条绑定应产生一条歧义事件");
            var error = a.diagnostics().get(0);
            assertEquals("AICL-TARGET-INPUT-DUPLICATE", error.code().value(), "绑定歧义必须由公开解析器拒绝");
            assertEquals("/targetInputs", error.fieldPath(), "本例是同一请求争绑两条记录，并非声明了两次请求");
            assertEquals(json(List.of(requested(MC, "fabric"))), c.path("requestedTargets"), "显示标识相同不增加请求数");
            assertEquals(json(List.of(skipRow(BASIC.displayId(), null, error))), c.path("skippedTargets"), "歧义时不按展示标识任选记录或后端");
            assertEquals(diagnostics(a.diagnostics()), c.path("diagnostics"), "只投影原始歧义事件一次");
            assertEmpty(c, "resolvedTargets", "excludedTargets", "nodes", "edges", "topologicalOrder");
        }

        @ParameterizedTest(name = "另有可构图目标：{0}")
        @ValueSource(booleans = {false, true})
        @DisplayName("整组或部分排除时所有通过解析的目标留在解析栏，仅排除项持有相应构图错误")
        void exclusionsDoNotEraseResolvedTargets(boolean keepGood) throws IOException {
            var noRemap = new Target(OTHER, backend(true));
            var noPrepare = new Target(MC, backend(false, "compile"));
            var good = new Target("1.22-fixture", backend(false));
            var r = keepGood ? request(noPrepare, good, noRemap) : request(noPrepare, noRemap);
            var c = content(plan(r));
            assertDatabase(c);
            assertEquals(EMPTY, c.path("skippedTargets"), "构图声明错误不能倒算为解析跳过");
            var targets = new ArrayList<>(List.of(targetJson(noRemap.expectedTarget()), targetJson(noPrepare.expectedTarget())));
            if (keepGood) {
                targets.add(targetJson(good.expectedTarget()));
            }
            assertEquals(targets, rows(c.path("resolvedTargets")).stream().map(row -> row.path("target")).toList(), "已解析栏不能过滤掉后续被排除的目标");
            var b = dag(r);
            assertEquals(List.of(BACKEND_MISSING, PREREQUISITE), b.diagnostics().stream().map(d -> d.code().value()).toList(), "两个排除原因应独立可见");
            var excluded = List.of(exclusion(noRemap, b.diagnostics().get(0)), exclusion(noPrepare, b.diagnostics().get(1)));
            assertEquals(json(excluded), c.path("excludedTargets"), "排除行按完整元组关联本目标的构图诊断");
            assertEquals(diagnostics(b.diagnostics()), c.path("diagnostics"), "全局诊断不重复添加分组诊断");
            assertEquals(keepGood ? 3 : 0, rows(c.path("nodes")).size(), "排除整段含基础节点，全部排除仍返回成功空图");
            assertGraph(c, b);
        }

        @ParameterizedTest(name = "构图阶段排除该目标：{0}")
        @ValueSource(booleans = {false, true})
        @DisplayName("允许未验证目标时保留原状态和告警；即使随后排除也不把告警错分为排除原因")
        void unverifiedWarningIsNotAnExclusion(boolean excluded) throws IOException {
            var target = excluded ? new Target(MC, backend(false, "compile")) : BASIC;
            var r = unverified(request(INPUTS, new PlannerPolicy(Set.of(DatabaseStatus.STABLE), true, true, Set.of()), target));
            var c = content(plan(r));
            assertEquals("unverified", c.at("/resolvedTargets/0/status").textValue(), "计划不得把未验证目标提升为稳定");
            assertEquals(EMPTY, c.path("skippedTargets"), "显式允许的告警不应阻断解析");
            var b = dag(r);
            var codes = b.diagnostics().stream().map(d -> d.code().value()).toList();
            assertEquals(excluded ? List.of(PREREQUISITE, UNVERIFIED) : List.of(UNVERIFIED), codes, "顶层按码保留每个原始事件一次");
            assertEquals(diagnostics(b.diagnostics()), c.path("diagnostics"), "应逐字段透传构图器合并后的诊断");
            assertEquals(excluded ? json(List.of(exclusion(target, b.diagnostics().get(0)))) : EMPTY,
                    c.path("excludedTargets"), "同目标上的解析告警不是构图错误");
            assertEquals(excluded ? 0 : 3, rows(c.path("nodes")).size(), "只有有效声明产生节点");
        }

        @ParameterizedTest(name = "注入非法原始数据：{0}")
        @ValueSource(strings = {"重复节点", "未知端点"})
        @DisplayName("非法原始图只能返回与独立校验器相同的有序诊断，不能暴露正文、摘要或拓扑前缀")
        void invalidRawGraphReturnsDiagnosticsOnly(String defect) {
            var r = request(BASIC, new Target(OTHER, null), new Target("1.19-fixture", backend(false, "compile")));
            var draft = DagFragments.prepare(r);
            var nodes = new ArrayList<>(draft.nodes());
            var edges = new ArrayList<>(draft.edges());
            boolean duplicate = defect.equals("重复节点");
            if (duplicate) {
                nodes.add(nodes.get(0));
            } else {
                edges.add(unknownEdge(nodes));
            }
            var expected = assertInstanceOf(BuildDagResult.Failure.class, BuildDagValidator.validate(draft.context(), nodes, edges), "非法样例必须被独立校验器拒绝");
            var failure = assertInstanceOf(BuildPlanResult.Failure.class, assemble(r, draft, nodes, edges), "不得为通过解析的其余片段发布半份计划");
            assertEquals(expected.diagnostics(), failure.diagnostics(), "应完整保留图错误、已收集的解析和排除诊断及其顺序");
            var codes = failure.diagnostics().stream().map(d -> d.code().value()).toList();
            assertTrue(codes.containsAll(List.of(BACKEND_MISSING, PREREQUISITE, duplicate ? "AICL-PLAN-NODE-DUPLICATE" : "AICL-PLAN-EDGE-UNKNOWN")), "不得把图错误吞掉或丢失既有诊断");
            var payload = Set.of("plan", "dag", "content", "contentBytes", "jsonBytes", "planSha256", "planId", "nodes", "edges", "topologicalOrder");
            assertTrue(Arrays.stream(failure.getClass().getMethods()).map(Method::getName).noneMatch(payload::contains), "失败类型不能公开计划数据访问器");
        }
    }

    @Nested
    @DisplayName("具名输入与内容身份")
    class NamedInputs {
        @ParameterizedTest(name = "提供显式后端：{0}")
        @ValueSource(booleans = {false, true})
        @DisplayName("逐字段输出数据库、目标、工具链、映射决策与覆盖摘要；无后端仍保留三类基础节点")
        void projectsOnlyNamedFieldsAndFullNodeTarget(boolean present) throws IOException {
            var target = new Target(MC, present ? backend(true, "PREPARE_DEVELOPMENT_CLASSPATH", "COMPILE", "REMAP") : null);
            var r = request(INPUTS, new PlannerPolicy(Set.of(DatabaseStatus.STABLE), false, false, Set.of()), target);
            var c = content(plan(r));
            assertDatabase(c);
            assertEquals(json(1), c.path("schemaVersion"), "版本应为整数一");
            assertEquals(json(List.of(requested(MC, "fabric"))), c.path("requestedTargets"), "请求行只含两个输入标识");
            assertEmpty(c, "skippedTargets", "excludedTargets", "diagnostics");
            var expectedJava = JSON.readTree("""
                    {"host":{"required":17,"available":23},"compiler":{"required":11,"available":[11,17]},
                     "worker":{"required":null,"available":[8,17]},"runtime":{"required":21,"available":[21,22]}}
                    """);
            var decisionHash = MappingResolutionDecisionSerializer.canonicalSha256(r.targetInputs().get(0).mapping());
            var mapping = Map.of("resolverVersion", "resolver", "selectionMode", "AUTO", "scorePolicyId", "declared-priority-v1",
                    "selectedScore", 1, "decisionSha256", decisionHash);
            var tuple = targetJson(target.expectedTarget());
            var expected = JSON.createObjectNode().put("status", "stable").put("toolchainProfile", "fixture").put("overlaySha256", OVERLAY);
            expected.set("target", tuple);
            expected.set("java", expectedJava);
            expected.set("mapping", json(mapping));
            expected.set("backend", present ? json(Map.of("backendId", BACKEND, "profileVersion", PROFILE, "remapRequired", true)) : JSON.getNodeFactory().nullNode());
            assertEquals(List.of(expected), rows(c.path("resolvedTargets")), "仅允许具名字段；要求、候选和不同的摘要身份不能互换");
            var nodes = rows(c.path("nodes"));
            assertEquals(present ? 6 : 3, nodes.size(), "不得从能力字符串为无后端目标添加执行节点");
            assertTrue(nodes.stream().allMatch(n -> tuple.equals(n.path("target"))), "每个节点均关联含映射五字段和可空后端字段的完整元组");
            assertGraph(c, dag(r));
        }

        @Test
        @DisplayName("三个非主机角色均未指定要求且无候选时写明空值和空数组")
        void optionalJavaRolesCanBeEmpty() throws IOException {
            var facts = new BuildNode.Inputs(DATABASE, OVERLAY, new JavaRoleRequirements(17, null, null, null),
                    new JavaAvailability(AVAILABLE.hostJava(), Set.of(), Set.of(), Set.of()));
            var c = content(plan(request(facts, PlannerPolicy.defaultPolicy(), BASIC)));
            var emptyRole = JSON.readTree("{\"required\":null,\"available\":[]}");
            for (String role : List.of("compiler", "worker", "runtime")) {
                assertEquals(emptyRole, c.at("/resolvedTargets/0/java/" + role), "不能省略角色或把无候选误写成已选择版本：" + role);
            }
        }

        @ParameterizedTest(name = "单独改变输入 {0}")
        @MethodSource("cn.allinmc.loom.engine.BuildPlanProjectionFixture#factChanges")
        @DisplayName("数据库、覆盖及每一栏 Java 输入的单独变化只更新正文对应字段及计划摘要")
        void eachNamedFactChangesOnlyItsOwnField(String pointer, Object value, BuildNode.Inputs changed) throws IOException {
            var before = plan(request(BASIC));
            var after = plan(request(changed, PlannerPolicy.defaultPolicy(), BASIC));
            var expected = content(before);
            assertNotEquals(json(value), expected.at(pointer), "样例必须真正改变这个字段：" + pointer);
            int split = pointer.lastIndexOf('/');
            var owner = assertInstanceOf(ObjectNode.class, expected.at(pointer.substring(0, split)), "变化字段必须属于已存在的对象");
            owner.set(pointer.substring(split + 1), json(value));
            assertEquals(expected, content(after), "除该具名输入外，目标元组、节点地址、图、诊断及其余输入必须逐项不变");
            assertNotEquals(before.planSha256(), after.planSha256(), "正文具名输入变化必须影响整份计划摘要");
        }

        @ParameterizedTest(name = "改变映射的{0}")
        @ValueSource(strings = {"评估说明", "锁定模式", "映射内容"})
        @DisplayName("计划绑定完整决策，只有选中映射身份改变才改变节点元组和地址")
        void mappingDecisionAndSelectedContentHaveSeparateIdentities(String change) throws IOException {
            var base = request(BASIC);
            var changed = changedMapping(base, change);
            var before = plan(base);
            var after = plan(changed);
            var left = content(before);
            var right = content(after);
            String mapping = "/resolvedTargets/0/mapping/";
            var expectedHash = MappingResolutionDecisionSerializer.canonicalSha256(changed.targetInputs().get(0).mapping());
            assertEquals(expectedHash, right.at(mapping + "decisionSha256").textValue(), "应取既有决策投影的摘要，不用映射文件摘要替代");
            assertNotEquals(left.at(mapping + "decisionSha256"), right.at(mapping + "decisionSha256"), "每种变化均应进入决策摘要");
            assertNotEquals(before.planSha256(), after.planSha256(), "决策变化必须进入计划摘要");
            if (change.equals("映射内容")) {
                assertEquals(CHANGED_MAPPING, right.at("/resolvedTargets/0/target/mappingIdentity/contentSha256").textValue(), "目标元组应取新映射文件摘要");
                assertTrue(Collections.disjoint(values(left.path("nodes"), "/id"), values(right.path("nodes"), "/id")), "选中映射变更后不应复用旧节点地址");
                assertGraph(right, dag(changed));
            } else {
                var decision = (ObjectNode) left.at("/resolvedTargets/0/mapping");
                decision.put("decisionSha256", expectedHash);
                if (change.equals("锁定模式")) {
                    decision.put("selectionMode", "LOCKED");
                }
                assertEquals(left, right, "选中映射不变时仅更新决策摘要及实际变化的模式，整个图应原样保留");
            }
        }

        @Test
        @DisplayName("仅改变可生成的节点时，图与计划摘要改变，所有目标声明和具名输入不变")
        void graphChangeAffectsDigestWithoutChangingResolvedInputs() throws IOException {
            var before = plan(request(BASIC));
            var expanded = request(new Target(MC, backend(false, "PREPARE_DEVELOPMENT_CLASSPATH", "compile")));
            var after = plan(expanded);
            var left = content(before);
            var right = content(after);
            assertEquals(3, rows(left.path("nodes")).size(), "基线必须是三个基础节点");
            assertEquals(5, rows(right.path("nodes")).size(), "新图应增加准备和编译节点");
            assertGraph(right, dag(expanded));
            for (String field : List.of("nodes", "edges", "topologicalOrder")) {
                assertNotEquals(left.path(field), right.path(field), "本次扩图确实改变字段：" + field);
                left.remove(field);
                right.remove(field);
            }
            assertEquals(left, right, "图外所有字段都必须不变，不能额外输出后端原始声明");
            assertNotEquals(before.planSha256(), after.planSha256(), "仅图变化也必须改变计划摘要");
        }

        @Test
        @DisplayName("快照和来源时间、机器证据及源工作区只作上下文，迁移不能改变任何计划字节")
        void incidentalTimeEvidenceAndWorkspaceNeverEnterContent() throws IOException {
            var base = request(BASIC);
            var left = plan(incidentalMetadata(base, "2031-01-02T03:04:05Z", "fixture-host-left"));
            var right = plan(incidentalMetadata(base, "2042-09-08T07:06:05Z", "fixture-host-right"));
            assertEquals(1, rows(content(right).path("resolvedTargets")).size(), "迁移后目标仍应合法");
            assertArrayEquals(left.contentBytes(), right.contentBytes(), "迁移后的正文须逐字节不变，不能泄露工作区来源");
            assertEquals(left.planSha256(), right.planSha256(), "时间、机器目录和来源明细不能间接影响计划摘要");
            assertArrayEquals(left.jsonBytes(), right.jsonBytes(), "相同调用标识的完整文件也应不变");
            var text = new String(left.jsonBytes(), StandardCharsets.UTF_8);
            assertFalse(text.contains("fixture-host-") || text.contains("2031-01-02"), "完整文件中不应出现机器标记或时间");
        }
    }

    @Nested
    @DisplayName("规范排序与诊断可移植性")
    class Portability {
        @Test
        @ResourceLock(Resources.LOCALE)
        @DisplayName("反转请求、记录、绑定、原始节点和边并更换默认语言环境后，正文与摘要不变")
        void localeAndPermutationPreserveCanonicalProjection() throws IOException {
            var original = Locale.getDefault();
            var format = Locale.getDefault(Locale.Category.FORMAT);
            var display = Locale.getDefault(Locale.Category.DISPLAY);
            try {
                Locale.setDefault(Locale.ROOT);
                var r = orderedRequest(false);
                var left = plan(r);
                var c = content(left);
                assertEquals(List.of("a-kept", "b-excluded", "m-kept", "z-excluded"), values(c.path("resolvedTargets"), "/target/recordId"), "解析行按完整元组而非显示标识排序");
                assertEquals(List.of("b-excluded", "z-excluded"), values(c.path("excludedTargets"), "/target/recordId"), "排除行同样按记录标识优先排序");
                assertEquals(json(List.of(requested("1.19-fixture", "neoforge"), requested(OTHER, "forge"), requested(OTHER, "neoforge"),
                        requested(MC, "fabric"), requested("1.22-fixture", "fabric"))), c.path("requestedTargets"), "请求按版本再按加载器排序");
                assertEquals(TOOLCHAIN, c.at("/resolvedTargets/0/toolchainProfile").textValue(), "带引号和组合字符的工具链身份不能归一化或改写");
                var b = dag(r);
                assertGraph(c, b);
                assertNotEquals(values(c.path("nodes"), "/id"), b.topologicalOrder(), "本样例能够区分节点地址序与有依赖意义的拓扑序");
                assertEquals(diagnostics(b.diagnostics()), c.path("diagnostics"), "不能按排除和跳过的分组顺序拼接全局诊断");
                assertSortedKeys(c);
                Locale.setDefault(Locale.forLanguageTag("tr-TR"));
                var reverse = orderedRequest(true);
                var draft = DagFragments.prepare(reverse);
                var nodes = new ArrayList<>(draft.nodes());
                var edges = new ArrayList<>(draft.edges());
                Collections.reverse(nodes);
                Collections.reverse(edges);
                var permuted = assertInstanceOf(BuildPlanResult.Success.class, assemble(reverse, draft, nodes, edges), "反序提交合法原图不能导致失败").plan();
                for (var other : List.of(plan(reverse), permuted)) {
                    assertArrayEquals(left.contentBytes(), other.contentBytes(), "输入顺序与默认语言均不能影响正文规范字节");
                    assertEquals(left.planSha256(), other.planSha256(), "输入顺序与默认语言均不能影响内容身份");
                }
            } finally {
                Locale.setDefault(original);
                Locale.setDefault(Locale.Category.FORMAT, format);
                Locale.setDefault(Locale.Category.DISPLAY, display);
            }
        }

        @Test
        @DisplayName("合法片段遇到结构错误时，失败结果保留既有声明诊断而不恢复源机器路径")
        void graphFailureDoesNotRestoreSensitiveDeclarations() throws IOException {
            var r = pathRequest("file:///original/LEAK_MARK/node");
            var expected = content(plan(r)).path("diagnostics");
            var draft = DagFragments.prepare(r);
            var edges = new ArrayList<>(draft.edges());
            edges.add(unknownEdge(draft.nodes()));
            var failed = assertInstanceOf(BuildPlanResult.Failure.class, assemble(r, draft, draft.nodes(), edges), "非法边必须使整图失败");
            var errors = failed.diagnostics();
            assertTrue(errors.stream().anyMatch(d -> d.code().value().equals("AICL-PLAN-EDGE-UNKNOWN")), "应同时保留图本身的错误");
            var declarations = errors.stream().filter(d -> d.targetId().equals(BASIC.displayId())).toList();
            assertEquals(expected, diagnostics(declarations), "失败结果对相同声明仍只返回已脱敏且有序的诊断");
        }

        @ParameterizedTest(name = "未知声明取路径形式：{0}")
        @ValueSource(strings = {"/work/LEAK_MARK/node", "Q:\\work\\LEAK_MARK\\node", "\\\\LEAK_MARK\\share\\node", "file:///work/LEAK_MARK/node"})
        @DisplayName("机器路径不进入顶层或排除诊断；重定位内容不变，脱敏后相同的事件仍逐条保留")
        void pathDeclarationsProducePortableDiagnosticsWithoutLosingEvents(String declaration) throws IOException {
            var r = pathRequest(declaration);
            var b = dag(r);
            assertTrue(b.diagnostics().stream().anyMatch(d -> d.fieldPath().endsWith(declaration) && d.message().contains(declaration)), "已有构图接口仍保留原始声明，修正仅属计划投影");
            var source = b.diagnostics().stream().filter(d -> d.fieldPath().endsWith(".ZZZ_LOGICAL")).findFirst().orElseThrow();
            var result = plan(r);
            var c = content(result);
            var diagnostics = rows(c.path("diagnostics"));
            assertEquals(3, diagnostics.size(), "两个路径错误和一个普通错误必须各计一次");
            assertEquals(c.path("diagnostics"), c.at("/excludedTargets/0/diagnostics"), "同目标的分组和全局均须使用相同的可移植诊断");
            assertTrue(diagnostics.contains(diagnosticJson(source)), "普通逻辑声明的字段和中文消息应原样保留");
            var scrubbed = diagnostics.stream().filter(d -> !d.equals(diagnosticJson(source))).toList();
            assertEquals(2, scrubbed.size(), "两个不同的敏感声明不能在规范化时被折叠");
            assertEquals(scrubbed.get(0), scrubbed.get(1), "路径错误统一使用固定字段路径和不含原始值的消息");
            var clean = scrubbed.get(0);
            assertEquals(BACKEND_MISSING, clean.path("code").textValue(), "脱敏不能改写声明错误码");
            assertEquals(BASIC.displayId(), clean.path("targetId").textValue(), "脱敏不能改变目标归属");
            assertTrue(clean.path("fieldPath").asText().contains("plannedNodeTypes"), "脱敏后仍能定位后端节点声明字段");
            assertTrue(clean.path("message").asText().codePoints().anyMatch(cn -> Character.UnicodeScript.of(cn) == Character.UnicodeScript.HAN), "脱敏后仍有中文诊断说明");
            assertEquals(diagnostics.stream().sorted(Comparator.comparing((JsonNode d) -> d.path("fieldPath").asText())
                    .thenComparing(d -> d.path("message").asText())).toList(), diagnostics, "同目标同码事件须按脱敏后的字段和消息重排");
            assertFalse(new String(result.jsonBytes(), StandardCharsets.UTF_8).contains("LEAK_MARK"), "完整文件任何位置都不能出现机器位置标记");
            var relocated = plan(pathRequest("/another-private-location/declaration"));
            assertArrayEquals(relocated.contentBytes(), result.contentBytes(), "搬迁未知节点声明的机器位置不应留下不同字节");
            assertEquals(relocated.planSha256(), result.planSha256(), "脱敏位置不能间接渗入摘要");
        }
    }

    private static PlannerRequest pathRequest(String path) {
        return request(new Target(MC, backend(false, path, "/second/LEAK_MARK/other", "ZZZ_LOGICAL")),
                new Target(OTHER, backend(false)));
    }

    private static BuildPlan plan(PlannerRequest r) {
        return assertInstanceOf(BuildPlanResult.Success.class, BuildPlanBuilder.build(r, PLAN_ID), "声明跳过或排除不等于整图失败").plan();
    }

    private static ObjectNode content(BuildPlan plan) throws IOException {
        return assertInstanceOf(ObjectNode.class, JSON.readTree(new String(plan.contentBytes(), StandardCharsets.UTF_8)), "正文应是单独的 UTF-8 对象");
    }

    private static BuildDag dag(PlannerRequest r) {
        return assertInstanceOf(BuildDagResult.Success.class, BuildDagBuilder.build(r), "未破坏的样例应有合法内存图").dag();
    }

    private static BuildPlanResult assemble(PlannerRequest r, DagFragments.Draft draft, List<BuildNode> nodes, List<BuildEdge> edges) {
        return BuildPlanBuilder.assemble(r, PLAN_ID, new DagFragments.Draft(draft.context(), nodes, edges, draft.resolution(), draft.excludedTargets()));
    }

    private static BuildEdge unknownEdge(List<BuildNode> nodes) {
        return new BuildEdge(nodes.get(0).id(), "v1:" + "0".repeat(64), "测试缺失端点");
    }

    private static ObjectNode targetJson(BuildNode.Target t) {
        var out = JSON.createObjectNode().put("recordId", t.recordId()).put("minecraftVersion", t.minecraftVersion())
                .put("loaderId", t.loaderId().value()).put("loaderVersion", t.loaderVersion())
                .put("backendId", t.backendId()).put("backendProfileVersion", t.backendProfileVersion());
        var m = t.mappingIdentity();
        out.set("mappingIdentity", json(Map.of("providerId", m.providerId(), "mappingVersion", m.mappingVersion(),
                "sourceNamespace", m.sourceNamespace(), "targetNamespace", m.targetNamespace(), "contentSha256", m.contentSha256())));
        return out;
    }

    private static Map<String, String> requested(String version, String loader) {
        return Map.of("minecraftVersion", version, "loaderId", loader);
    }

    private static ObjectNode skipRow(String targetId, String recordId, PlannerDiagnostic diagnostic) {
        var row = JSON.createObjectNode().put("targetId", targetId).put("recordId", recordId);
        row.set("diagnostics", diagnostics(List.of(diagnostic)));
        return row;
    }

    private static JsonNode exclusion(Target t, PlannerDiagnostic diagnostic) {
        return json(Map.of("target", targetJson(t.expectedTarget()), "diagnostics", diagnostics(List.of(diagnostic))));
    }

    private static JsonNode diagnostics(List<PlannerDiagnostic> sequence) {
        return json(sequence.stream().map(BuildPlanProjectionTest::diagnosticJson).toList());
    }

    private static JsonNode diagnosticJson(PlannerDiagnostic d) {
        return json(Map.of("code", d.code().value(), "targetId", d.targetId(), "fieldPath", d.fieldPath(), "message", d.message()));
    }

    private static JsonNode json(Object value) {
        return JSON.valueToTree(value);
    }

    private static List<JsonNode> rows(JsonNode array) {
        assertTrue(array.isArray(), "计划列表须为数组，不能省略或写为对象");
        return StreamSupport.stream(array.spliterator(), false).toList();
    }

    private static List<String> values(JsonNode array, String pointer) {
        return rows(array).stream().map(row -> row.at(pointer).textValue()).toList();
    }

    private static void assertDatabase(JsonNode c) {
        assertEquals(json(Map.of("schema", DATABASE.schema(), "snapshotId", DATABASE.snapshotId(), "contentSha256", DATABASE.contentSha256())),
                c.path("database"), "即使没有保留节点，也必须从请求投影完整数据库身份");
    }

    private static void assertEmpty(JsonNode c, String... fields) {
        for (String field : fields) {
            assertEquals(EMPTY, c.path(field), "该栏必须存在且为空数组：" + field);
        }
    }

    private static void assertGraph(JsonNode c, BuildDag b) {
        var nodes = b.nodes().stream().map(n -> Map.of("id", n.id(), "target", targetJson(n.target()), "type", n.type().name())).toList();
        var edges = b.edges().stream().map(e -> Map.of("from", e.from(), "to", e.to(), "reason", e.reason())).toList();
        assertEquals(json(nodes), c.path("nodes"), "每行只允许地址、完整目标元组与类型，按节点地址排序");
        assertEquals(json(edges), c.path("edges"), "精确投影已校验的直接边、原因及顺序");
        assertEquals(json(b.topologicalOrder()), c.path("topologicalOrder"), "不得把确定性就绪顺序改排为地址顺序");
    }

    private static void assertSortedKeys(JsonNode node) {
        if (node.isObject()) {
            var names = new ArrayList<String>();
            node.fieldNames().forEachRemaining(names::add);
            assertEquals(names.stream().sorted().toList(), names, "各层对象键都须按 Java 字符串自然顺序输出");
        }
        node.forEach(BuildPlanProjectionTest::assertSortedKeys);
    }
}
