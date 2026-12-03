package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.TreeSet;

/** Planner 目标状态和后端能力策略。 */
public record PlannerPolicy(
        Set<DatabaseStatus> allowedStatuses,
        boolean allowUnverified,
        boolean requireBackend,
        Set<String> requiredBackendCapabilities) {
    public PlannerPolicy {
        if (allowedStatuses == null || allowedStatuses.stream().anyMatch(status -> status == null)) {
            throw new IllegalArgumentException("allowedStatuses 不能包含空值");
        }
        allowedStatuses = allowedStatuses.isEmpty()
                ? Set.of()
                : Collections.unmodifiableSet(EnumSet.copyOf(allowedStatuses));
        requiredBackendCapabilities = immutableSorted(requiredBackendCapabilities);
    }

    public static PlannerPolicy defaultPolicy() {
        return new PlannerPolicy(
                EnumSet.of(DatabaseStatus.EXPERIMENTAL, DatabaseStatus.PREVIEW, DatabaseStatus.STABLE),
                false,
                true,
                Set.of());
    }

    private static Set<String> immutableSorted(Set<String> values) {
        if (values == null || values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("requiredBackendCapabilities 必须只包含非空名称");
        }
        return Collections.unmodifiableSet(new TreeSet<>(values));
    }
}
