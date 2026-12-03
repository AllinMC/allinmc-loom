package cn.allinmc.loom.model;

import java.util.List;
import java.util.Objects;

/** 映射解析器生成的不可变选择决策记录。 */
public record MappingResolutionDecision(
        String resolverVersion,
        MappingSelectionMode selectionMode,
        String scorePolicyId,
        MappingResolution resolution,
        int selectedScore,
        List<MappingCandidateEvaluation> evaluations) {
    public MappingResolutionDecision {
        if (resolverVersion == null || resolverVersion.isBlank()) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, "resolverVersion", "解析器版本不能为空");
        }
        Objects.requireNonNull(selectionMode, "selectionMode");
        Objects.requireNonNull(resolution, "resolution");
        if (scorePolicyId == null || scorePolicyId.isBlank()) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, "scorePolicyId", "评分策略不能为空");
        }
        Objects.requireNonNull(evaluations, "evaluations");
        evaluations = List.copyOf(evaluations);
    }
}
