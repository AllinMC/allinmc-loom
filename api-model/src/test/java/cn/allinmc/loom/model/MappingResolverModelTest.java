package cn.allinmc.loom.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("FR-06B 映射解析决策模型")
class MappingResolverModelTest {
    @Test
    @DisplayName("选择模式和评分记录应保持不可变")
    void selectionModeAndScoreRemainImmutable() {
        MappingScore score = new MappingScore("declared-priority-v1", 7);
        MappingCandidateEvaluation evaluation = new MappingCandidateEvaluation(
                candidate("provider-a", "fixture://provider-a/main", "a"), true, score, null, null, "候选通过", true);
        MappingResolutionDecision decision = new MappingResolutionDecision(
                "resolver-v1", MappingSelectionMode.AUTO, "declared-priority-v1",
                new MappingResolution(evaluation.candidate(), evaluation.candidate().transformationPath()), 7, List.of(evaluation));

        assertEquals(7, decision.selectedScore());
        assertThrows(UnsupportedOperationException.class, () -> decision.evaluations().add(evaluation));
    }

    @Test
    @DisplayName("评分策略必须使用固定版本标识")
    void scorePolicyRequiresKnownVersion() {
        assertThrows(MappingException.class, () -> new MappingScore("unknown", 1));
    }

    private static MappingCandidate candidate(String provider, String uri, String name) {
        MappingSelection selection = new MappingSelection(provider, "1", "official", "named", "a".repeat(64));
        ProvenanceRecord provenance = new ProvenanceRecord(
                name, uri, "fixture", "revision", "a".repeat(64), "fixture-v1", 1, List.of());
        return new MappingCandidate(selection, uri, provenance, List.of(), List.of(), 1);
    }
}
