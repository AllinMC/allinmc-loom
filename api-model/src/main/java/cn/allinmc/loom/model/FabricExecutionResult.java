package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** 编译/重映射执行的有限状态结果。 */
public record FabricExecutionResult(
        String status,
        String diagnostic,
        boolean hasCommittedArtifact,
        List<FabricOutputDigest> partialOutputs,
        Set<String> manifestStates) {
    public FabricExecutionResult {
        status = FabricModelSupport.required(status, "status");
        diagnostic = FabricModelSupport.required(diagnostic, "diagnostic");
        if (partialOutputs == null || partialOutputs.stream().anyMatch(value -> value == null)) {
            throw new IllegalArgumentException("partialOutputs 不能包含空输出");
        }
        partialOutputs = Collections.unmodifiableList(List.copyOf(partialOutputs));
        if (manifestStates == null || manifestStates.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("manifestStates 必须只包含非空状态");
        }
        manifestStates = Collections.unmodifiableSet(new TreeSet<>(manifestStates));
        if ("FAILED".equals(status) && (hasCommittedArtifact || manifestStates.contains("COMMITTED"))) {
            throw new IllegalArgumentException("失败执行不能包含 COMMITTED 状态");
        }
    }

    public static FabricExecutionResult failure(String diagnostic) {
        return new FabricExecutionResult("FAILED", diagnostic, false, List.of(), Set.of("FAILED"));
    }

    public static FabricExecutionResult success(String diagnostic, FabricOutputDigest output) {
        return new FabricExecutionResult("SUCCESS", diagnostic, false, List.of(output), Set.of("VERIFIED"));
    }
}
