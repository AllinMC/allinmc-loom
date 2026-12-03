package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.planner.DagFragments;
import cn.allinmc.loom.engine.internal.planner.PlanFields;
import cn.allinmc.loom.engine.internal.planner.PlanJsonEncoding;
import cn.allinmc.loom.model.BuildDag;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildPlan;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.PlannerDiagnostic;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.SkippedTarget;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 只投影同一次规划的具名输入、分组结果和已通过校验的图。 */
final class BuildPlanJson {
    private static final Comparator<LoomTarget> REQUEST_ORDER = Comparator.comparing(LoomTarget::minecraftVersion)
            .thenComparing(target -> target.loader().value());
    private static final Comparator<SkippedRow> SKIP_ORDER = Comparator.comparing(SkippedRow::targetId)
            .thenComparing(SkippedRow::recordId, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(SkippedRow::diagnostics, BuildPlanDiagnostics::compareLists);

    private BuildPlanJson() {
    }

    static BuildPlan write(PlannerRequest request, String planId, DagFragments.Draft draft, BuildDag dag) {
        return PlanJsonEncoding.write(planId, content(request, draft, dag));
    }

    static List<PlannerDiagnostic> portableDiagnostics(List<PlannerDiagnostic> diagnostics) {
        return BuildPlanDiagnostics.portable(diagnostics);
    }

    private static Map<String, Object> content(PlannerRequest request, DagFragments.Draft draft, BuildDag dag) {
        var database = request.database();
        var targetOrder = PlanFields.targetOrder();
        var resolution = draft.resolution();
        Map<String, Object> fields = new HashMap<>();
        fields.put("schemaVersion", 1);
        fields.put("database", PlanFields.database(new BuildNode.Database(database.schema(),
                database.snapshotId(), database.contentSha256())));
        fields.put("requestedTargets", request.snapshot().targets().stream().sorted(REQUEST_ORDER)
                .map(target -> Map.of("minecraftVersion", target.minecraftVersion(), "loaderId", target.loader().value()))
                .toList());
        fields.put("resolvedTargets", resolution.resolvedTargets().stream()
                .sorted(Comparator.comparing(DagFragments::targetOf, targetOrder))
                .map(PlanFields::resolved).toList());
        fields.put("skippedTargets", resolution.skippedTargets().stream().map(SkippedRow::new)
                .sorted(SKIP_ORDER).map(SkippedRow::fields).toList());
        fields.put("excludedTargets", draft.excludedTargets().stream()
                .sorted((left, right) -> targetOrder.compare(left.target(), right.target()))
                .map(excluded -> Map.of("target", PlanFields.target(excluded.target()),
                        "diagnostics", diagnosticRows(portableDiagnostics(excluded.diagnostics())))).toList());
        // 已校验图的节点、边分别按地址、端点和理由有序；拓扑是有语义的另一种顺序，不重新排序。
        fields.put("nodes", dag.nodes().stream().map(node -> Map.of("id", node.id(), "type", node.type().name(),
                "target", PlanFields.target(node.target()))).toList());
        fields.put("edges", dag.edges().stream()
                .map(edge -> Map.of("from", edge.from(), "to", edge.to(), "reason", edge.reason())).toList());
        fields.put("topologicalOrder", dag.topologicalOrder());
        fields.put("diagnostics", diagnosticRows(portableDiagnostics(dag.diagnostics())));
        return fields;
    }

    private static List<Map<String, String>> diagnosticRows(List<PlannerDiagnostic> portable) {
        return portable.stream().map(diagnostic -> Map.of("code", diagnostic.code().value(),
                "targetId", diagnostic.targetId(), "fieldPath", diagnostic.fieldPath(), "message", diagnostic.message()))
                .toList();
    }

    /** 分组排序和写出必须使用同一份已脱敏的诊断，避免从原路径的先后泄漏信息。 */
    private record SkippedRow(String targetId, String recordId, List<PlannerDiagnostic> diagnostics) {
        private SkippedRow(SkippedTarget source) {
            this(source.targetId(), source.recordId(), portableDiagnostics(source.diagnostics()));
        }

        private Map<String, Object> fields() {
            Map<String, Object> fields = new HashMap<>();
            fields.put("targetId", targetId);
            fields.put("recordId", recordId);
            fields.put("diagnostics", diagnosticRows(diagnostics));
            return fields;
        }
    }
}
