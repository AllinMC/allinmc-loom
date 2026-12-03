package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/** Planner 使用的显式后端 fixture 能力快照。 */
public record BackendCapabilitySnapshot(
        String backendId,
        String profileVersion,
        Set<String> capabilities,
        Set<String> plannedNodeTypes,
        boolean remapRequired) {
    public BackendCapabilitySnapshot {
        backendId = required(backendId, "backendId");
        profileVersion = required(profileVersion, "profileVersion");
        capabilities = immutableSorted(capabilities, "capabilities");
        plannedNodeTypes = immutableSorted(plannedNodeTypes, "plannedNodeTypes");
    }

    private static Set<String> immutableSorted(Set<String> values, String fieldPath) {
        if (values == null || values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException(fieldPath + " 必须只包含非空名称");
        }
        return Collections.unmodifiableSet(new TreeSet<>(values));
    }

    private static String required(String value, String fieldPath) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldPath + " 不能为空");
        }
        return value;
    }
}
