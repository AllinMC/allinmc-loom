package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("FR-06B 映射候选解析器")
class MappingResolverTest {
    private static final byte[] BYTES_A = "mapping-a".getBytes(StandardCharsets.UTF_8);
    private static final String HASH_A = "";

    @Test
    @DisplayName("自动模式应按声明优先级选择并验证实际字节摘要")
    void autoModeSelectsHighestDeclaredPriority() {
        MappingCandidate low = candidate("provider-a", "low", BYTES_A, 1, List.of());
        MappingCandidate high = candidate("provider-a", "high", "mapping-b".getBytes(StandardCharsets.UTF_8), 9, List.of());
        MappingRequest request = request(null, List.of());
        MappingResolutionDecision decision = new MappingResolver().resolve(
                request, List.of(low, high), candidate -> candidate.sourceUri().endsWith("low") ? BYTES_A : "mapping-b".getBytes(StandardCharsets.UTF_8));

        assertEquals("high", decision.resolution().candidate().provenance().sourceName());
        assertEquals(9, decision.selectedScore());
    }

    @Test
    @DisplayName("最高分不同身份并列时应稳定失败")
    void autoModeRejectsAmbiguousHighestScore() {
        MappingCandidate first = candidate("provider-a", "first", BYTES_A, 9, List.of());
        MappingCandidate second = candidate("provider-a", "second", BYTES_A, 9, List.of());

        MappingException exception = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(null, List.of()), List.of(second, first), candidate -> BYTES_A));
        assertEquals(MappingErrorCode.AMBIGUOUS, exception.errorCode());
        assertEquals("candidates", exception.fieldPath());
    }

    @Test
    @DisplayName("锁定选择必须五字段精确命中且不能自动回退")
    void lockedSelectionDoesNotFallback() {
        MappingCandidate candidate = candidate("provider-a", "only", BYTES_A, 10, List.of());
        MappingSelection locked = new MappingSelection("provider-a", "missing", "official", "named", sha256("other".getBytes(StandardCharsets.UTF_8)));
        MappingException exception = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(locked, List.of()), List.of(candidate), value -> BYTES_A));

        assertEquals(MappingErrorCode.LOCK_MISMATCH, exception.errorCode());
        assertEquals("lockedSelection", exception.fieldPath());
    }

    @Test
    @DisplayName("候选来源摘要不一致时应返回 provenance 错误")
    void provenanceBindingMismatchIsRejected() {
        MappingCandidate candidate = candidate("provider-a", "broken", BYTES_A, 1, List.of());
        MappingCandidate broken = new MappingCandidate(
                candidate.selection(), candidate.sourceUri(),
                new ProvenanceRecord("broken", "fixture://provider-a/broken", "fixture", "revision", sha256("other".getBytes(StandardCharsets.UTF_8)), "fixture-v1", 1, List.of()),
                candidate.capabilities(), candidate.transformationPath(), 1);
        MappingException exception = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(null, List.of()), List.of(broken), value -> BYTES_A));

        assertEquals(MappingErrorCode.PROVENANCE_INVALID, exception.errorCode());
        assertEquals("candidate.provenance.contentSha256", exception.fieldPath());
    }

    @Test
    @DisplayName("候选过滤应拒绝 provider、命名空间和能力不匹配")
    void candidateFiltersRejectMismatches() {
        MappingCandidate candidate = candidate("provider-b", "wrong", BYTES_A, 1, List.of());
        MappingException exception = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(null, List.of("required")), List.of(candidate), value -> BYTES_A));

        assertEquals(MappingErrorCode.NO_PATH, exception.errorCode());
        assertEquals("candidates", exception.fieldPath());
    }

    @Test
    @DisplayName("摘要格式非法时应返回稳定字段路径")
    void invalidChecksumFormatIsRejected() {
        MappingSelection selection = new MappingSelection("provider-a", "1", "official", "named", "invalid");
        ProvenanceRecord provenance = new ProvenanceRecord(
                "invalid", "fixture://provider-a/invalid", "fixture", "revision", "invalid", "fixture-v1", 1, List.of());
        MappingCandidate candidate = new MappingCandidate(selection, provenance.sourceUri(), provenance, List.of("tiny"),
                List.of(new MappingTransformationStep("fixture-step", "official", "named", "fixture", "1")), 1);
        MappingException exception = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(null, List.of()), List.of(candidate), value -> BYTES_A));

        assertEquals(MappingErrorCode.CHECKSUM_INVALID, exception.errorCode());
        assertEquals("candidate.selection.contentSha256", exception.fieldPath());
    }

    @Test
    @DisplayName("实际摘要不匹配或内容缺失时不得伪造校验成功")
    void checksumMismatchAndMissingContentAreRejected() {
        MappingCandidate candidate = candidate("provider-a", "checksum", BYTES_A, 1, List.of());
        MappingException mismatch = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(null, List.of()), List.of(candidate), value -> "other".getBytes(StandardCharsets.UTF_8)));
        MappingException missing = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(null, List.of()), List.of(candidate), value -> null));

        assertEquals(MappingErrorCode.CHECKSUM_MISMATCH, mismatch.errorCode());
        assertEquals(MappingErrorCode.CHECKSUM_UNVERIFIED, missing.errorCode());
    }

    @Test
    @DisplayName("转换路径起点、终点和链断裂时应拒绝候选")
    void transformationPathContinuityIsRequired() {
        MappingCandidate candidate = candidate(
                "provider-a", "path", BYTES_A, 1,
                List.of(new MappingTransformationStep("broken", "named", "official", "fixture", "1")));
        MappingException exception = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(null, List.of()), List.of(candidate), value -> BYTES_A));

        assertEquals(MappingErrorCode.CANDIDATE_INVALID, exception.errorCode());
        assertEquals("candidate.transformationPath.fromNamespace", exception.fieldPath());
    }

    @Test
    @DisplayName("锁定身份重复来源时应失败且不自动消歧")
    void lockedSelectionRejectsDuplicateSources() {
        MappingCandidate first = candidate("provider-a", "duplicate-a", BYTES_A, 1, List.of());
        MappingCandidate second = candidate("provider-a", "duplicate-b", BYTES_A, 99, List.of());
        MappingSelection locked = first.selection();
        MappingException exception = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(locked, List.of()), List.of(second, first), value -> BYTES_A));

        assertEquals(MappingErrorCode.LOCK_DUPLICATE, exception.errorCode());
        assertEquals("lockedSelection", exception.fieldPath());
    }

    @Test
    @DisplayName("锁定候选校验失败时不得回退到其他候选")
    void lockedValidationFailureDoesNotFallback() {
        MappingCandidate lockedCandidate = candidate("provider-a", "locked", BYTES_A, 1, List.of());
        MappingCandidate fallback = candidate("provider-a", "fallback", "mapping-b".getBytes(StandardCharsets.UTF_8), 99, List.of());
        MappingException exception = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(lockedCandidate.selection(), List.of()), List.of(fallback, lockedCandidate), value ->
                        value.sourceUri().endsWith("locked") ? "wrong".getBytes(StandardCharsets.UTF_8)
                                : "mapping-b".getBytes(StandardCharsets.UTF_8)));

        assertEquals(MappingErrorCode.CHECKSUM_MISMATCH, exception.errorCode());
        assertEquals("candidate.content", exception.fieldPath());
    }

    @Test
    @DisplayName("决策规范字节不包含时间、绝对路径、工作区或自身摘要")
    void decisionCanonicalBytesExcludeVolatileFields() {
        MappingCandidate candidate = candidate("provider-a", "stable", BYTES_A, 1, List.of());
        var decision = new MappingResolver().resolve(request(null, List.of()), List.of(candidate), value -> BYTES_A);
        String json = new String(MappingResolutionDecisionSerializer.canonicalBytes(decision), StandardCharsets.UTF_8);

        org.junit.jupiter.api.Assertions.assertFalse(json.contains("generatedAt"), "规范决策不应包含生成时间");
        org.junit.jupiter.api.Assertions.assertFalse(json.contains("/home/"), "规范决策不应包含绝对路径");
        org.junit.jupiter.api.Assertions.assertFalse(json.contains("workspace"), "规范决策不应包含工作区标识");
        org.junit.jupiter.api.Assertions.assertFalse(json.contains(MappingResolutionDecisionSerializer.canonicalSha256(decision)), "规范决策不应包含自身摘要");
    }

    @Test
    @DisplayName("规范证据过滤宿主路径但保留逻辑地址和原有分隔符边界")
    void canonicalEvidencePathBoundariesArePreserved() {
        List<String> portable = List.of("fixture://fixture_provider~/name", "根=//logical/path", "证据\u2003/tmp",
                "相对 path/entry", "根=\\\\");
        List<String> machine = List.of("根=/", "根=C:/tmp", "根=Z:\\tmp", "根=\\\\host\\share", "file://host/share",
                "证据\t/tmp");
        var evidence = new java.util.ArrayList<>(portable);
        evidence.addAll(machine);
        MappingCandidate plain = candidate("provider-a", "stable", BYTES_A, 1, List.of());
        var original = plain.provenance();
        var provenance = new ProvenanceRecord(original.sourceName(), original.sourceUri(), original.generatedAt(),
                original.upstreamRevision(), original.contentSha256(), original.parserVersion(), original.schemaVersion(), evidence);
        var candidate = new MappingCandidate(plain.selection(), plain.sourceUri(), provenance, plain.capabilities(),
                plain.transformationPath(), plain.declaredPriority());

        var decision = new MappingResolver().resolve(request(null, List.of()), List.of(candidate), value -> BYTES_A);
        String json = new String(MappingResolutionDecisionSerializer.canonicalBytes(decision), StandardCharsets.UTF_8);
        assertTrue(json.contains(MappingDecisionKeys.json(portable.stream().sorted().toList())), json);
    }

    @Test
    @DisplayName("决策规范字节应独立于候选输入顺序")
    void decisionCanonicalBytesIgnoreInputOrder() {
        MappingCandidate first = candidate("provider-a", "first", BYTES_A, 1, List.of());
        MappingCandidate second = candidate("provider-a", "second", "mapping-b".getBytes(StandardCharsets.UTF_8), 2, List.of());
        MappingContentSource source = candidate -> candidate.sourceUri().endsWith("first") ? BYTES_A : "mapping-b".getBytes(StandardCharsets.UTF_8);
        MappingResolver resolver = new MappingResolver();
        var one = resolver.resolve(request(null, List.of()), List.of(first, second), source);
        var two = resolver.resolve(request(null, List.of()), List.of(second, first), source);

        assertArrayEquals(MappingResolutionDecisionSerializer.canonicalBytes(one), MappingResolutionDecisionSerializer.canonicalBytes(two));
        assertEquals(MappingResolutionDecisionSerializer.canonicalSha256(one), MappingResolutionDecisionSerializer.canonicalSha256(two));
    }

    private static MappingRequest request(MappingSelection locked, List<String> capabilities) {
        return new MappingRequest(new LoomTarget("1.21.1", LoaderId.FABRIC), "official", "named", List.of("provider-a"), locked, capabilities, Map.of());
    }

    private static MappingCandidate candidate(String provider, String name, byte[] bytes, int priority, List<MappingTransformationStep> path) {
        String digest = sha256(bytes);
        String uri = "fixture://" + provider + "/" + name;
        MappingSelection selection = new MappingSelection(provider, "1", "official", "named", digest);
        ProvenanceRecord provenance = new ProvenanceRecord(name, uri, "fixture", "revision", digest, "fixture-v1", 1, List.of());
        List<MappingTransformationStep> effectivePath = path.isEmpty()
                ? List.of(new MappingTransformationStep("fixture-step", "official", "named", "fixture", "1"))
                : path;
        return new MappingCandidate(selection, uri, provenance, List.of("tiny"), effectivePath, priority);
    }

    private static String sha256(byte[] bytes) {
        return ChecksumVerifier.sha256(bytes);
    }
}
