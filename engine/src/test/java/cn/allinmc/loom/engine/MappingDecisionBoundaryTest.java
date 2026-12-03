package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingErrorCode;
import cn.allinmc.loom.model.MappingException;
import cn.allinmc.loom.model.MappingRequest;
import cn.allinmc.loom.model.MappingResolutionDecision;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.ProvenanceRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("映射决策的排序与来源边界")
class MappingDecisionBoundaryTest {
    private static final String PREFIX = "fixture://provider-a/";
    private static final String URI = PREFIX + "sample";
    private static final String LOCAL_PATH = "/home/example/local-fixture";
    private static final byte[] CONTENT = "sample mapping".getBytes(StandardCharsets.UTF_8);
    private static final String DIGEST = ChecksumVerifier.sha256(CONTENT);

    @Test
    @DisplayName("仅优先级不同的候选交换顺序后仍选高分，并产生相同的两条规范评估和摘要")
    void priorityOnlyDifferenceProducesOrderIndependentDecision() throws IOException {
        var low = candidate("sample", URI, "revision-a", 1);
        var high = candidate("sample", URI, "revision-a", 9);
        var forward = resolve(low, high);
        var reverse = resolve(high, low);

        for (var decision : List.of(forward, reverse)) {
            assertEquals(high, decision.resolution().candidate());
            assertEquals(9, decision.selectedScore());
            assertEquals(List.of(1, 9), decision.evaluations().stream()
                    .map(evaluation -> evaluation.score().declaredPriority()).sorted().toList());
        }
        byte[] canonical = MappingResolutionDecisionSerializer.canonicalBytes(forward);
        assertEquals(2, new ObjectMapper().readTree(canonical).path("evaluations").size());
        assertArrayEquals(canonical, MappingResolutionDecisionSerializer.canonicalBytes(reverse));
        assertEquals(MappingResolutionDecisionSerializer.canonicalSha256(forward),
                MappingResolutionDecisionSerializer.canonicalSha256(reverse));
    }

    @Test
    @DisplayName("同分同地址同摘要但上游修订不同的候选，无论顺序均应报歧义")
    void tiedUpstreamRevisionsAreAmbiguousInEitherOrder() {
        var first = candidate("sample", URI, "revision-a", 9);
        var second = candidate("sample", URI, "revision-b", 9);
        assertEquals(MappingErrorCode.AMBIGUOUS,
                assertThrows(MappingException.class, () -> resolve(first, second)).errorCode());
        assertEquals(MappingErrorCode.AMBIGUOUS,
                assertThrows(MappingException.class, () -> resolve(second, first)).errorCode());
    }

    @Test
    @DisplayName("有效候选仍可入选，本机来源的拒绝记录保留但规范输出不暴露路径")
    void rejectedLocalSourceDoesNotLeakIntoCanonicalDecision() {
        var valid = candidate("sample", URI, "revision-a", 1);
        var invalid = candidate("local-fixture", "file://" + LOCAL_PATH, "revision-a", 9);
        var decision = resolve(invalid, valid);

        assertEquals(valid, decision.resolution().candidate());
        assertEquals(2, decision.evaluations().size());
        assertTrue(decision.evaluations().stream().anyMatch(evaluation -> !evaluation.eligible()
                && evaluation.rejectionCode() == MappingErrorCode.PROVENANCE_INVALID));
        String json = new String(MappingResolutionDecisionSerializer.canonicalBytes(decision), StandardCharsets.UTF_8);
        assertTrue(json.contains(MappingErrorCode.PROVENANCE_INVALID.value()));
        assertFalse(json.contains(LOCAL_PATH));
    }

    @Test
    @DisplayName("即使地址与来源名拼接一致，绝对路径也不能作为样例名称")
    void pathAsFixtureNameIsInvalidEvenWhenUriMatches() {
        var invalid = candidate(LOCAL_PATH, PREFIX + LOCAL_PATH, "revision-a", 9);
        assertEquals(MappingErrorCode.PROVENANCE_INVALID,
                assertThrows(MappingException.class, () -> resolve(invalid)).errorCode());
    }

    private static MappingCandidate candidate(String name, String uri, String revision, int priority) {
        var selection = new MappingSelection("provider-a", "1", "official", "named", DIGEST);
        var provenance = new ProvenanceRecord(name, uri, "fixture", revision, DIGEST, "fixture-v1", 1, List.of());
        var step = new MappingTransformationStep("fixture-step", "official", "named", "fixture", "1");
        return new MappingCandidate(selection, uri, provenance, List.of(), List.of(step), priority);
    }

    private static MappingResolutionDecision resolve(MappingCandidate... candidates) {
        var request = new MappingRequest(new LoomTarget("1.21.1", LoaderId.FABRIC), "official", "named",
                List.of("provider-a"), null, List.of(), Map.of());
        return new MappingResolver().resolve(request, List.of(candidates), candidate -> CONTENT);
    }
}
