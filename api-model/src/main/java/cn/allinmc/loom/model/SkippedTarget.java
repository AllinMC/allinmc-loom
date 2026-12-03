package cn.allinmc.loom.model;

import java.util.List;

/** Planner 因能力或输入问题跳过的目标。 */
public record SkippedTarget(
        String targetId,
        String recordId,
        List<PlannerDiagnostic> diagnostics) {
    public SkippedTarget {
        if (targetId == null || targetId.isBlank()) {
            throw new IllegalArgumentException("targetId 不能为空");
        }
        if (diagnostics == null || diagnostics.isEmpty()) {
            throw new IllegalArgumentException("跳过目标至少需要一条诊断");
        }
        diagnostics = List.copyOf(PlannerDiagnostic.sorted(diagnostics));
    }
}
