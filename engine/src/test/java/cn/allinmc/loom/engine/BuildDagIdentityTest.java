package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.engine.internal.planner.DagRules;
import cn.allinmc.loom.model.BuildDagContext;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildNodeType;
import cn.allinmc.loom.model.JavaAvailability;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.PlannerDiagnostic;
import cn.allinmc.loom.model.PlannerDiagnosticCode;
import cn.allinmc.loom.model.PlannerMappingIdentity;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("构建图的节点身份与上下文快照")
class BuildDagIdentityTest {
    private static final BuildNodeType TYPE = BuildNodeType.RESOLVE_MAPPING;

    private static String[] fields() {
        return new String[] {"记录|é", "1.21.1", "fabric", "0.16.9", "引擎:甲", "配置@乙",
                "映射\uD83E\uDDF5", "版@二", "源", "名", "ab".repeat(32)};
    }

    private static BuildNode.Target target(String[] fields) {
        return new BuildNode.Target(fields[0], fields[1], LoaderId.tryParse(fields[2]).orElseThrow(),
                fields[3], fields[4], fields[5], new PlannerMappingIdentity(
                        fields[6], fields[7], fields[8], fields[9], fields[10]));
    }

    private static BuildNode.Target withBackend(String id, String profile) {
        String[] fields = fields();
        fields[4] = id;
        fields[5] = profile;
        return target(fields);
    }

    @Test
    @DisplayName("多字节原文、空后端及空串后端应分别命中固定摘要")
    void nodeIdMatchesIndependentUtf8GoldenVectors() {
        // 离线用 Python 独立计算：hashlib.sha256 先读 ASCII 前缀 AICL-DAG-v1，不加分隔符；
        // 对上述顺序的各字段及末尾的 RESOLVE_MAPPING，用 struct.pack('>i', len(原文.encode('utf-8')))
        // 后接原文字节；遇到空引用只写 struct.pack('>i', -1)。期望值不复用 Java 编码器。
        assertEquals("v1:aec2bf26dd5be8267068a093aef95b25f537bc507c147479d297210db83acd69",
                DagRules.nodeId(target(fields()), TYPE), "多字节字段按原文 UTF-8 字节数编码后应命中已知摘要");
        assertEquals("v1:f88a7c0f4a57c491a1426e9476515cb7355782da33244ab4455a04ab3231f5b5",
                DagRules.nodeId(withBackend(null, null), TYPE), "两个缺失的后端字段应各以长度 -1 编码");
        assertEquals("v1:6152d1af064696898f667a2d9c8ef2f9ec84e463047fa9e5904b752e40699118",
                DagRules.nodeId(withBackend("", ""), TYPE), "两个空串后端字段应各以长度 0 编码");
    }

    @Test
    @DisplayName("各元组字段单独变化时即使显示身份相同也必须改变节点身份")
    void changingAnyTargetFieldChangesNodeId() {
        var original = target(fields());
        String originalId = DagRules.nodeId(original, TYPE);
        String[] replacements = {"另一记录", "1.21.2", "forge", "0.16.10", "另一引擎", "另一配置",
                "另一提供者", "另一版", "另一源", "另一名", "cd".repeat(32)};
        for (int index = 0; index < replacements.length; index++) {
            var changed = fields();
            changed[index] = replacements[index];
            var variant = target(changed);
            if (index != 1 && index != 2) {
                assertEquals(original.displayId(), variant.displayId(), "该字段不参与显示身份：" + index);
            }
            assertNotEquals(originalId, DagRules.nodeId(variant, TYPE), "节点身份漏掉字段：" + index);
        }
    }

    @Test
    @DisplayName("同一元组上每种节点类型都应有不同身份")
    void nodeTypesHaveDistinctIdsForSameTarget() {
        var target = target(fields());
        var ids = new HashSet<String>();
        for (var type : BuildNodeType.values()) {
            assertTrue(ids.add(DagRules.nodeId(target, type)), "节点身份重复：" + type);
        }
    }

    @Test
    @DisplayName("后端字段内的分隔符不能与字段边界混淆，原文也不能被规范化")
    void backendBoundariesAndUnicodeSpellingArePreserved() {
        var left = withBackend("a:b", "c");
        var right = withBackend("a", "b:c");
        assertEquals(left.displayId(), right.displayId(), "改变后端字段边界不应改变显示身份");
        assertNotEquals(DagRules.nodeId(left, TYPE), DagRules.nodeId(right, TYPE),
                "冒号位于不同的后端字段时，节点身份应不同");
        var composed = withBackend("é", "版本");
        var decomposed = withBackend("e\u0301", "版本");
        assertNotEquals(DagRules.nodeId(composed, TYPE), DagRules.nodeId(decomposed, TYPE),
                "同一字符的预组形式与分解形式应保留各自的节点身份");
    }

    @Test
    @DisplayName("修改原集合不应影响上下文，目标、诊断、期望类型及 Java 候选视图均不可写")
    void contextSnapshotsCollectionsAndExposesReadOnlyViews() {
        var database = new BuildNode.Database(1, "快照", "ab".repeat(32));
        var compiler = new HashSet<>(Set.of(17, 21));
        var runtime = new HashSet<>(Set.of(11));
        var worker = new HashSet<>(Set.of(22));
        var inputs = new BuildNode.Inputs(database, "cd".repeat(32), new JavaRoleRequirements(17, 17, 11, 22),
                new JavaAvailability(21, compiler, runtime, worker));
        var types = EnumSet.of(BuildNodeType.RESOLVE_DATABASE, TYPE, BuildNodeType.RESOLVE_SOURCE_OVERLAY);
        var plan = new BuildDagContext.TargetPlan(target(fields()), inputs, types, false);
        var targets = new ArrayList<>(List.of(plan));
        var diagnostic = new PlannerDiagnostic(PlannerDiagnosticCode.TARGET_UNAVAILABLE, "另一目标", "record", "目标不可用");
        var diagnostics = new ArrayList<>(List.of(diagnostic));
        var context = new BuildDagContext(database, targets, diagnostics);

        targets.clear();
        diagnostics.clear();
        types.clear();
        compiler.clear();
        runtime.clear();
        worker.clear();

        assertEquals(List.of(plan), context.targets(), "清空原目标列表不应移除上下文中的目标");
        assertEquals(List.of(diagnostic), context.diagnostics(), "清空原诊断列表不应移除上下文中的诊断");
        var stored = context.targets().get(0);
        assertEquals(Set.of(BuildNodeType.RESOLVE_DATABASE, TYPE, BuildNodeType.RESOLVE_SOURCE_OVERLAY),
                stored.expectedTypes(), "目标应保留构造时声明的三种节点类型");
        var availability = stored.inputs().javaAvailability();
        assertEquals(List.of(17, 21), List.copyOf(availability.compilerJavas()), "编译器候选版本应按升序保留");
        assertEquals(Set.of(11), availability.runtimeJavas(), "运行时应保留原候选版本 11");
        assertEquals(Set.of(22), availability.workerJavas(), "工作进程应保留原候选版本 22");
        assertThrows(UnsupportedOperationException.class, () -> context.targets().clear(), "目标列表不应允许清空");
        assertThrows(UnsupportedOperationException.class, () -> context.diagnostics().clear(), "诊断列表不应允许清空");
        assertThrows(UnsupportedOperationException.class, () -> stored.expectedTypes().clear(), "期望节点类型不应允许清空");
        assertThrows(UnsupportedOperationException.class, () -> availability.compilerJavas().clear(), "编译器候选集合不应允许清空");
        assertThrows(UnsupportedOperationException.class, () -> availability.runtimeJavas().clear(), "运行时候选集合不应允许清空");
        assertThrows(UnsupportedOperationException.class, () -> availability.workerJavas().clear(), "工作进程候选集合不应允许清空");
    }
}
