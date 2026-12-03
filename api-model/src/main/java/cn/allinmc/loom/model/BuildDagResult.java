package cn.allinmc.loom.model;

import java.util.List;
import java.util.Objects;

/** 图构建或校验的互斥结果。只有成功分支提供图和完整拓扑序。 */
public sealed interface BuildDagResult permits BuildDagResult.Success, BuildDagResult.Failure {
    /** 按规划诊断的稳定顺序返回不可修改的诊断列表。 */
    List<PlannerDiagnostic> diagnostics();

    /** 图结构有效；即使部分目标因声明问题被排除，也可发布其余目标的图。 */
    record Success(BuildDag dag) implements BuildDagResult {
        public Success {
            Objects.requireNonNull(dag, "dag");
        }

        @Override
        public List<PlannerDiagnostic> diagnostics() {
            return dag.diagnostics();
        }
    }

    /** 图结构无效；仅保留诊断，不发布部分图或拓扑前缀。 */
    record Failure(List<PlannerDiagnostic> diagnostics) implements BuildDagResult {
        public Failure {
            diagnostics = PlannerDiagnostic.sorted(List.copyOf(diagnostics));
            if (diagnostics.isEmpty()) {
                throw new IllegalArgumentException("构建图失败时至少需要一条诊断");
            }
        }
    }
}
