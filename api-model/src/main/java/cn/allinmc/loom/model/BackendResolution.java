package cn.allinmc.loom.model;

import java.util.List;

/** 后端解析成功后的稳定纯值结果。 */
public record BackendResolution(
        String backendId,
        String profileVersion,
        BackendCapabilities capabilities,
        ToolchainDescriptor toolchain,
        RemapDecision remapDecision,
        List<BackendStep> steps,
        List<String> evidence) {
    public BackendResolution {
        backendId = required(backendId, "backendId");
        profileVersion = required(profileVersion, "profileVersion");
        if (capabilities == null || toolchain == null || remapDecision == null) {
            throw new IllegalArgumentException("解析结果核心字段不能为空");
        }
        if (steps == null || steps.stream().anyMatch(step -> step == null)) {
            throw new IllegalArgumentException("steps 不能包含空值");
        }
        if (evidence == null || evidence.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("evidence 必须只包含非空说明");
        }
        steps = List.copyOf(steps);
        evidence = List.copyOf(evidence);
    }

    public String canonicalProjection() {
        return "backendId=" + backendId + ",profileVersion=" + profileVersion + ",capabilities=" + capabilities.names()
                + ",toolchain=" + toolchain.canonicalProjection() + ",remapDecision=" + remapDecision + ",steps="
                + steps.stream().map(BackendStep::canonicalProjection).toList() + ",evidence=" + evidence;
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
