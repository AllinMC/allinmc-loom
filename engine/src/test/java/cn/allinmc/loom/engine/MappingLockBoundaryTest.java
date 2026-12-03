package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingErrorCode;
import cn.allinmc.loom.model.MappingException;
import cn.allinmc.loom.model.MappingRequest;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.ProvenanceRecord;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("映射锁定选择边界")
class MappingLockBoundaryTest {
    private static final byte[] CONTENT = "mapping-a".getBytes(StandardCharsets.UTF_8);
    private static final String DIGEST = ChecksumVerifier.sha256(CONTENT);
    private final MappingResolver resolver = new MappingResolver();

    @Test
    @DisplayName("锁定时没有候选应报锁失配")
    void emptyCandidatesRejectLock() {
        assertLockError(MappingErrorCode.LOCK_MISMATCH, List.of(), value -> fail("空候选不得读取内容"));
    }

    @Test
    @DisplayName("内容源只读取锁定项，不读取其他版本")
    void readsOnlyLockedCandidate() {
        var locked = candidate("locked", "1", "revision");
        var other = candidate("other", "2", "revision");
        var reads = new ArrayList<String>();
        var decision = resolver.resolve(request(locked.selection()), List.of(other, locked), value -> {
            assertEquals(locked.sourceUri(), value.sourceUri(), "不得读取无关候选");
            reads.add(value.sourceUri());
            return CONTENT;
        });
        assertFalse(reads.isEmpty(), "必须读取锁定项的实际内容");
        assertEquals(locked, decision.resolution().candidate());
    }

    @Test
    @DisplayName("来源地址相同但上游修订不同时应报锁重复")
    void rejectsDifferentRevisionsAtSameUri() {
        assertLockError(MappingErrorCode.LOCK_DUPLICATE,
                List.of(candidate("same", "1", "rev-a"), candidate("same", "1", "rev-b")), value -> CONTENT);
    }

    @Test
    @DisplayName("不同来源命中同一把锁时，缺少一方内容不得掩盖重复")
    void missingContentDoesNotHideDuplicateSource() {
        var present = candidate("present", "1", "revision");
        var absent = candidate("absent", "1", "revision");
        assertLockError(MappingErrorCode.LOCK_DUPLICATE, List.of(present, absent),
                value -> present.sourceUri().equals(value.sourceUri()) ? CONTENT : null);
    }

    @Test
    @DisplayName("锁中大写摘要应命中实际内容的小写摘要")
    void matchesUppercaseLockDigest() {
        var locked = candidate("locked", "1", "revision");
        var decision = resolver.resolve(request(selection("1", DIGEST.toUpperCase(Locale.ROOT))),
                List.of(locked), value -> CONTENT);
        assertEquals(locked, decision.resolution().candidate());
    }

    private void assertLockError(MappingErrorCode expected, List<MappingCandidate> candidates, MappingContentSource source) {
        var error = assertThrows(MappingException.class,
                () -> resolver.resolve(request(selection("1", DIGEST)), candidates, source));
        assertEquals(expected, error.errorCode());
        assertEquals("lockedSelection", error.fieldPath());
    }

    private static MappingRequest request(MappingSelection lock) {
        return new MappingRequest(new LoomTarget("1.21.1", LoaderId.FABRIC), "official", "named",
                List.of("provider-a"), lock, List.of(), Map.of());
    }

    private static MappingSelection selection(String version, String digest) {
        return new MappingSelection("provider-a", version, "official", "named", digest);
    }

    private static MappingCandidate candidate(String name, String version, String revision) {
        String uri = "fixture://provider-a/" + name;
        var provenance = new ProvenanceRecord(name, uri, "fixture", revision, DIGEST, "fixture-v1", 1, List.of());
        var step = new MappingTransformationStep("fixture-step", "official", "named", "fixture", "1");
        return new MappingCandidate(selection(version, DIGEST), uri, provenance, List.of("tiny"), List.of(step), 1);
    }
}
