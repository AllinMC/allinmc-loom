package cn.allinmc.loom.model;

import java.util.Objects;

/** 单个映射候选的可解释评估记录。 */
public record MappingCandidateEvaluation(
        MappingCandidate candidate,
        boolean eligible,
        MappingScore score,
        MappingErrorCode rejectionCode,
        String fieldPath,
        String reason,
        boolean checksumVerified) {
    public MappingCandidateEvaluation {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(score, "score");
        if (reason == null || reason.isBlank()) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, "evaluations.reason", "评估原因不能为空");
        }
        if (eligible && rejectionCode != null) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, "evaluations.rejectionCode", "通过候选不能带淘汰错误码");
        }
        if (!eligible && rejectionCode == null) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, "evaluations.rejectionCode", "淘汰候选必须带错误码");
        }
    }
}
