package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.diagnostics.DiagnosticPaths;
import cn.allinmc.loom.model.PlannerDiagnostic;
import cn.allinmc.loom.model.PlannerDiagnosticCode;
import java.util.Comparator;
import java.util.List;

/** 计划的诊断投影；原始图和解析器诊断不变。 */
final class BuildPlanDiagnostics {
    private static final String DECLARATIONS = "backend.plannedNodeTypes";
    private static final String DECLARATION_PREFIX = DECLARATIONS + ".";
    // 与 PlannerDiagnostic.sorted 的逐字段规则一致，也用于跳过项诊断序列的字典序比较。
    private static final Comparator<PlannerDiagnostic> ORDER = Comparator.comparing(PlannerDiagnostic::targetId)
            .thenComparing(diagnostic -> diagnostic.code().value())
            .thenComparing(PlannerDiagnostic::fieldPath)
            .thenComparing(PlannerDiagnostic::message);

    private BuildPlanDiagnostics() {
    }

    static List<PlannerDiagnostic> portable(List<PlannerDiagnostic> diagnostics) {
        return diagnostics.stream().map(BuildPlanDiagnostics::portable).sorted(ORDER).toList();
    }

    private static PlannerDiagnostic portable(PlannerDiagnostic diagnostic) {
        String field = diagnostic.fieldPath();
        if (diagnostic.code() == PlannerDiagnosticCode.BACKEND_CAPABILITY_MISSING && field.startsWith(DECLARATION_PREFIX)
                && DiagnosticPaths.containsBackendDeclarationPath(field.substring(DECLARATION_PREFIX.length()))) {
            return new PlannerDiagnostic(diagnostic.code(), diagnostic.targetId(), DECLARATIONS, "后端声明了未知节点类型");
        }
        return diagnostic;
    }

    static int compareLists(List<PlannerDiagnostic> left, List<PlannerDiagnostic> right) {
        int common = Math.min(left.size(), right.size());
        for (int index = 0; index < common; index++) {
            int comparison = ORDER.compare(left.get(index), right.get(index));
            if (comparison != 0) {
                return comparison;
            }
        }
        return Integer.compare(left.size(), right.size());
    }
}
