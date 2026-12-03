package cn.allinmc.loom.model;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Planner 可供机器消费的稳定诊断。 */
public record PlannerDiagnostic(
        PlannerDiagnosticCode code,
        String targetId,
        String fieldPath,
        String message) {
    public PlannerDiagnostic {
        Objects.requireNonNull(code, "code");
        targetId = required(targetId, "targetId");
        fieldPath = required(fieldPath, "fieldPath");
        message = required(message, "message");
    }

    public static List<PlannerDiagnostic> sorted(List<PlannerDiagnostic> diagnostics) {
        return diagnostics.stream()
                .sorted(Comparator.comparing(PlannerDiagnostic::targetId)
                        .thenComparing(diagnostic -> diagnostic.code().value())
                        .thenComparing(PlannerDiagnostic::fieldPath)
                        .thenComparing(PlannerDiagnostic::message))
                .toList();
    }

    private static String required(String value, String fieldPath) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldPath + " 不能为空");
        }
        return value;
    }
}
