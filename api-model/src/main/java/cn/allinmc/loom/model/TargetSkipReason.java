package cn.allinmc.loom.model;

import java.util.Objects;

/** 目标过滤时的结构化跳过说明。 */
public record TargetSkipReason(
        TargetSkipReasonCode code, String targetId, String fieldPath, String message) {
    public TargetSkipReason {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(fieldPath, "fieldPath");
        Objects.requireNonNull(message, "message");
    }
}
