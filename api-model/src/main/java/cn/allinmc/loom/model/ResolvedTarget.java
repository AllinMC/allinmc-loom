package cn.allinmc.loom.model;

import java.util.Objects;

/** Planner 已完成目标解析的不可变结果。 */
public record ResolvedTarget(
        PlannerTargetIdentity identity,
        String recordId,
        VersionRecord versionRecord,
        MappingResolutionDecision mapping,
        OverlayManifest overlay,
        BackendCapabilitySnapshot backend,
        JavaAvailability javaAvailability) {
    public ResolvedTarget {
        Objects.requireNonNull(identity, "identity");
        recordId = required(recordId, "recordId");
        Objects.requireNonNull(versionRecord, "versionRecord");
        Objects.requireNonNull(mapping, "mapping");
        Objects.requireNonNull(overlay, "overlay");
        if ((backend == null) != (identity.backendProfile() == null)) {
            throw new IllegalArgumentException("后端与目标身份中的后端配置必须同时存在或同时缺失");
        }
        Objects.requireNonNull(javaAvailability, "javaAvailability");
    }

    private static String required(String value, String fieldPath) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldPath + " 不能为空");
        }
        return value;
    }
}
