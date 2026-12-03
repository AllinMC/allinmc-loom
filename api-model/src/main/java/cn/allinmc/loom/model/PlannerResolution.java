package cn.allinmc.loom.model;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Planner 目标解析的规范化不可变输出。 */
public record PlannerResolution(
        List<ResolvedTarget> resolvedTargets,
        List<SkippedTarget> skippedTargets,
        List<PlannerDiagnostic> diagnostics) {
    public PlannerResolution {
        Objects.requireNonNull(resolvedTargets, "resolvedTargets");
        Objects.requireNonNull(skippedTargets, "skippedTargets");
        Objects.requireNonNull(diagnostics, "diagnostics");
        resolvedTargets = resolvedTargets.stream()
                .sorted(Comparator.comparing(target -> target.identity().sortKey()))
                .toList();
        skippedTargets = skippedTargets.stream()
                .sorted(Comparator.comparing(SkippedTarget::targetId)
                        .thenComparing(target -> target.recordId() == null ? "" : target.recordId()))
                .toList();
        diagnostics = List.copyOf(PlannerDiagnostic.sorted(diagnostics));
    }
}
