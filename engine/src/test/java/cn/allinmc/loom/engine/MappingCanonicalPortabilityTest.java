package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingCandidateEvaluation;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingResolutionDecision;
import cn.allinmc.loom.model.MappingScore;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingSelectionMode;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.ProvenanceRecord;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("映射规范字节的来源可移植性")
class MappingCanonicalPortabilityTest {
    private static final String MACHINE_PATH = "/synthetic-checkout-a/evidence.json";
    private static final String PORTABLE_EVIDENCE = "fixture:report";
    private static final byte[] CONTENT = "portable mapping".getBytes(StandardCharsets.UTF_8);
    private static final String DIGEST = ChecksumVerifier.sha256(CONTENT);
    private static final MappingTransformationStep FIRST_STEP =
            new MappingTransformationStep("first", "official", "intermediary", "fixture-tool", "1");
    private static final MappingTransformationStep SECOND_STEP =
            new MappingTransformationStep("second", "intermediary", "named", "fixture-tool", "2");

    @Test
    @DisplayName("映射解析规范字节应过滤机器路径并保留合法 fixture 证据，转换路径换序仍有差异")
    void resolutionCanonicalBytesProjectPortableEvidence() throws Exception {
        MappingCandidate candidate = candidate(List.of(FIRST_STEP, SECOND_STEP));
        MappingResolution resolution = new MappingResolution(candidate, candidate.transformationPath());
        MappingResolution reordered = new MappingResolution(candidate, List.of(SECOND_STEP, FIRST_STEP));

        JsonNode json = new ObjectMapper().readTree(MappingResolutionSerializer.canonicalBytes(resolution));
        String canonical = json.toString();
        assertFalse(canonical.contains(MACHINE_PATH), "映射解析规范字节不应包含机器绝对路径");
        assertTrue(canonical.contains(PORTABLE_EVIDENCE), "合法 fixture 证据应保留在映射解析规范字节中");
        assertNotEquals(
                new String(MappingResolutionSerializer.canonicalBytes(resolution), StandardCharsets.UTF_8),
                new String(MappingResolutionSerializer.canonicalBytes(reordered), StandardCharsets.UTF_8),
                "转换路径换序必须保持规范字节差异");
    }

    @Test
    @DisplayName("映射决策的 resolution 和 evaluations 均应过滤机器路径并保留合法 fixture 证据")
    void decisionCanonicalBytesProjectPortableEvidenceInAllSections() throws Exception {
        MappingCandidate candidate = candidate(List.of(FIRST_STEP, SECOND_STEP));
        MappingCandidate reorderedCandidate = candidate(List.of(SECOND_STEP, FIRST_STEP));
        MappingResolutionDecision decision = decision(candidate);
        MappingResolutionDecision reordered = decision(reorderedCandidate);

        JsonNode json = new ObjectMapper().readTree(MappingResolutionDecisionSerializer.canonicalBytes(decision));
        String resolutionJson = json.path("resolution").toString();
        String evaluationsJson = json.path("evaluations").toString();
        assertFalse(resolutionJson.contains(MACHINE_PATH), "决策 resolution 不应包含机器绝对路径");
        assertFalse(evaluationsJson.contains(MACHINE_PATH), "决策 evaluations 不应包含机器绝对路径");
        assertTrue(resolutionJson.contains(PORTABLE_EVIDENCE), "决策 resolution 应保留合法 fixture 证据");
        assertTrue(evaluationsJson.contains(PORTABLE_EVIDENCE), "决策 evaluations 应保留合法 fixture 证据");
        assertFalse(resolutionJson.isEmpty(), "决策 resolution 应正常输出");
        assertArrayNotEquals(
                MappingResolutionDecisionSerializer.canonicalBytes(decision),
                MappingResolutionDecisionSerializer.canonicalBytes(reordered),
                "决策转换路径换序必须保持规范字节差异");
    }

    private static MappingCandidate candidate(List<MappingTransformationStep> path) {
        String uri = "fixture://provider-a/sample";
        MappingSelection selection = new MappingSelection("provider-a", "1", "official", "named", DIGEST);
        ProvenanceRecord provenance = new ProvenanceRecord(
                "sample", uri, "fixture", "revision-a", DIGEST, "fixture-v1", 1,
                List.of(MACHINE_PATH, PORTABLE_EVIDENCE));
        return new MappingCandidate(selection, uri, provenance, List.of("tiny"), path, 7);
    }

    private static MappingResolutionDecision decision(MappingCandidate candidate) {
        MappingCandidateEvaluation evaluation = new MappingCandidateEvaluation(
                candidate, true, new MappingScore(MappingScore.DECLARED_PRIORITY_V1, candidate.declaredPriority()),
                null, null, "候选通过全部过滤和校验", true);
        return new MappingResolutionDecision(
                "mapping-resolver-v1", MappingSelectionMode.AUTO, MappingScore.DECLARED_PRIORITY_V1,
                new MappingResolution(candidate, candidate.transformationPath()), candidate.declaredPriority(),
                List.of(evaluation));
    }

    private static void assertArrayNotEquals(byte[] first, byte[] second, String message) {
        if (java.util.Arrays.equals(first, second)) {
            throw new AssertionError(message);
        }
    }
}
