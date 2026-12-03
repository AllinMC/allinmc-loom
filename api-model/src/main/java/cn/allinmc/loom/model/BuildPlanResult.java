package cn.allinmc.loom.model;

import java.util.List;
import java.util.Objects;

/** 计划构建的互斥结果；只有整图校验成功时才提供计划。 */
public sealed interface BuildPlanResult permits BuildPlanResult.Success, BuildPlanResult.Failure {
    /** 合法图的计划，包括全部目标被跳过或排除时的空图计划。 */
    record Success(BuildPlan plan) implements BuildPlanResult {
        public Success {
            Objects.requireNonNull(plan, "plan");
        }
    }

    /** 整图失败时仅保留有序诊断，不提供部分计划。 */
    record Failure(List<PlannerDiagnostic> diagnostics) implements BuildPlanResult {
        public Failure {
            diagnostics = PlannerDiagnostic.sorted(List.copyOf(diagnostics));
            if (diagnostics.isEmpty()) {
                throw new IllegalArgumentException("构建计划失败时至少需要一条诊断");
            }
        }
    }
}
