package cn.allinmc.loom.model;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Planner 的完整不可变输入快照。 */
public record PlannerRequest(
        LoomSnapshot snapshot,
        VersionDatabaseSnapshot database,
        List<PlannerTargetInput> targetInputs,
        JavaAvailability javaAvailability,
        PlannerPolicy policy) {
    public PlannerRequest {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(database, "database");
        Objects.requireNonNull(targetInputs, "targetInputs");
        Objects.requireNonNull(javaAvailability, "javaAvailability");
        Objects.requireNonNull(policy, "policy");
        targetInputs = targetInputs.stream()
                .sorted(Comparator.comparing(PlannerTargetInput::recordId))
                .toList();
    }
}
