package cn.allinmc.loom.model;

import java.util.Objects;

/** 版本化的映射候选评分。 */
public record MappingScore(String policyId, int declaredPriority) {
    public static final String DECLARED_PRIORITY_V1 = "declared-priority-v1";

    public MappingScore {
        Objects.requireNonNull(policyId, "policyId");
        if (!DECLARED_PRIORITY_V1.equals(policyId)) {
            throw new MappingException(MappingErrorCode.CANDIDATE_INVALID, "score.policyId", "评分策略版本不受支持");
        }
    }
}
