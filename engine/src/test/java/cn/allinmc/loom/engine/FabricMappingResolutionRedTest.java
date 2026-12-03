package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomSnapshot;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingErrorCode;
import cn.allinmc.loom.model.MappingException;
import cn.allinmc.loom.model.MappingLockException;
import cn.allinmc.loom.model.MappingRequest;
import cn.allinmc.loom.model.MappingResolutionDecision;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.ProvenanceRecord;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("FR-10B-2D 真实映射解析、锁重放与 remap 红测")
class FabricMappingResolutionRedTest {
    private static final String TARGET_VERSION = "1.21.11";
    private static final String SOURCE_NAMESPACE = "intermediary";
    private static final String TARGET_NAMESPACE = "named";
    private static final byte[] STABLE_BYTES = tinyV2("intermediary", "named");
    private static final byte[] REVERSED_BYTES = tinyV2("named", "intermediary");
    private static final String STABLE_DIGEST = ChecksumVerifier.sha256(STABLE_BYTES);
    private static final String LOCK_CONTENT = "dGlueQkyCTAJb2ZmaWNpYWwJaW50ZXJtZWRpYXJ5Cg==";
    private static final String LOCK_DIGEST = "3cebd2219bc7164ba1d26689baa852a3ee5c0ed0a3febb81515e5eadd6c9fd14";
    private static final String LOCK_CANDIDATE = """
            {"selection":{"providerId":"fabric-intermediary","mappingVersion":"1.21.11",
            "sourceNamespace":"official","targetNamespace":"intermediary","contentSha256":"%s"},
            "sourceUri":"fixture://fabric-intermediary/intermediary-1.21.11",
            "provenance":{"sourceName":"intermediary-1.21.11",
            "sourceUri":"fixture://fabric-intermediary/intermediary-1.21.11",
            "upstreamRevision":"rev-a","contentSha256":"%s","parserVersion":"mapping-io",
            "schemaVersion":1,"evidence":["fabric-meta","maven-sidecar"]},
            "capabilities":["tiny-v2"],"transformationPath":[{"stepId":"intermediary-to-named",
            "fromNamespace":"official","toNamespace":"intermediary","toolId":"mapping-io","toolVersion":"0.7.2"}],
            "declaredPriority":1,"contentBase64":"%s"}
            """.formatted(LOCK_DIGEST, LOCK_DIGEST, LOCK_CONTENT);
    private static final String LOCK_CATALOG = """
            {"schemaVersion":1,"targets":[{"recordId":"test-unverified-fabric","sourceNamespace":"official",
            "targetNamespace":"intermediary","allowedProviderIds":["fabric-intermediary"],
            "requiredCapabilities":[],"candidates":[%s]}]}
            """;

    @TempDir
    Path project;

    private Path catalog;
    private Path database;
    private Path digest;
    private Path schema;
    private Path lock;
    private LoomSnapshot snapshot;

    @BeforeEach
    void prepareLockInputs() throws Exception {
        catalog = project.resolve("mapping-catalog.json");
        database = project.resolve("version-database.json");
        digest = project.resolve("version-database.json.sha256");
        schema = project.resolve("target.schema.json");
        lock = project.resolve("gradle/allinmc-loom.lock");
        Files.copy(resource("/fixtures/version-database.json"), database);
        Files.copy(resource("/fixtures/version-database.json.sha256"), digest);
        Files.copy(resource("/fixtures/target.schema.json"), schema);
        Files.writeString(catalog, LOCK_CATALOG.formatted(LOCK_CANDIDATE));
        snapshot = LoomSnapshotBuilder.build(
                "test-minecraft", List.of("fabric"), false, 1, 1, 1, true, "auto", Map.of(), List.of(), false);
    }

    @Test
    @DisplayName("官方 Intermediary/Yarn provider 应按注入元数据选择稳定版本，不得把 Maven latest 固化为永久版本")
    void injectedProviderMetadataSelectsPinnedVersionInsteadOfLatest() {
        byte[] intermediaryBytes = tinyV2("official", "intermediary");
        byte[] yarnBytes = tinyV2("intermediary", "named");
        MappingCandidate latest = candidate(
                "fabric-yarn", "latest", "intermediary", "named", yarnBytes, 100, "maven-latest");
        MappingCandidate pinned = candidate(
                "fabric-yarn", "1.21.11+build.2", "intermediary", "named", yarnBytes, 1, "maven-pinned");
        MappingCandidate intermediary = candidate(
                "fabric-intermediary", "1.21.11", "official", "intermediary", intermediaryBytes, 50, "fabric-meta");
        InjectedProviderMetadata metadata = new InjectedProviderMetadata(
                "fabric-yarn", "1.21.11+build.2", "fixture://fabric-yarn/maven-pinned");

        MappingResolutionDecision decision = new MappingResolver().resolve(
                request("intermediary", "named"), List.of(latest, intermediary, pinned),
                candidate -> metadata.version().equals(candidate.selection().mappingVersion()) ? yarnBytes
                        : candidate.selection().providerId().equals("fabric-intermediary") ? intermediaryBytes : yarnBytes);

        assertEquals(metadata.providerId(), decision.resolution().candidate().selection().providerId(),
                "provider 必须来自注入的 Fabric Meta 证据");
        assertEquals(metadata.version(), decision.resolution().candidate().selection().mappingVersion(),
                "映射版本必须来自注入元数据，不能永久固化 latest");
        assertEquals(metadata.sourceUri(), decision.resolution().candidate().sourceUri(),
                "来源 URI 必须来自注入元数据对应的候选");
    }

    @Test
    @DisplayName("实际 Tiny 映射字节与旁车摘要失配时应稳定失败，不能只相信声明摘要")
    void sidecarDigestMismatchIsRejectedDeterministically() {
        MappingCandidate original = candidate(
                "fabric-yarn", "1.21.11+build.2", SOURCE_NAMESPACE, TARGET_NAMESPACE,
                STABLE_BYTES, 1, "maven-pinned");
        String wrongSidecarDigest = ChecksumVerifier.sha256("sidecar-drift".getBytes(StandardCharsets.UTF_8));
        ProvenanceRecord sidecar = new ProvenanceRecord(
                original.provenance().sourceName(), original.provenance().sourceUri(),
                original.provenance().generatedAt(), original.provenance().upstreamRevision(),
                wrongSidecarDigest, original.provenance().parserVersion(),
                original.provenance().schemaVersion(), original.provenance().evidence());
        MappingCandidate candidate = new MappingCandidate(
                original.selection(), original.sourceUri(), sidecar, original.capabilities(),
                original.transformationPath(), original.declaredPriority());

        MappingException first = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(SOURCE_NAMESPACE, TARGET_NAMESPACE), List.of(candidate), value -> STABLE_BYTES));
        MappingException second = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                request(SOURCE_NAMESPACE, TARGET_NAMESPACE), List.of(candidate), value -> STABLE_BYTES));

        assertEquals(MappingErrorCode.CHECKSUM_MISMATCH, first.errorCode(),
                "旁车摘要失配必须使用稳定摘要错误");
        assertEquals(first.getMessage(), second.getMessage(), "相同摘要失配的诊断必须稳定");
    }

    @Test
    @DisplayName("Tiny/Tiny v2 namespace header 必须从实际字节读取，方向错误或缺失时稳定失败")
    void tinyNamespaceHeaderMustMatchRequestedDirection() {
        MappingCandidate reversed = candidate(
                "fabric-yarn", "1.21.11+build.2", SOURCE_NAMESPACE, TARGET_NAMESPACE,
                REVERSED_BYTES, 1, "maven-pinned");
        MappingCandidate missing = candidate(
                "fabric-yarn", "1.21.11+build.2", SOURCE_NAMESPACE, TARGET_NAMESPACE,
                "not-a-tiny-file".getBytes(StandardCharsets.UTF_8), 1, "maven-pinned");

        for (MappingCandidate candidate : List.of(reversed, missing)) {
            MappingException exception = assertThrows(MappingException.class, () -> new MappingResolver().resolve(
                    request(SOURCE_NAMESPACE, TARGET_NAMESPACE), List.of(candidate), value ->
                            candidate == reversed ? REVERSED_BYTES : "not-a-tiny-file".getBytes(StandardCharsets.UTF_8)));
            assertEquals(MappingErrorCode.CANDIDATE_INVALID, exception.errorCode(),
                    "Tiny namespace 方向错误或缺失必须稳定失败");
            assertEquals("candidate.namespaceHeader", exception.fieldPath(),
                    "namespace header 失败必须指出稳定字段路径");
        }
    }

    @Test
    @DisplayName("provider、版本、命名空间、实际摘要、来源证明和转换链应共同进入候选与锁定身份")
    void mappingIdentityIncludesProviderProvenanceAndTransformationPath() {
        MappingCandidate candidate = candidate(
                "fabric-yarn", "1.21.11+build.2", SOURCE_NAMESPACE, TARGET_NAMESPACE,
                STABLE_BYTES, 1, "maven-pinned");
        MappingResolutionDecision decision = new MappingResolver().resolve(
                request(SOURCE_NAMESPACE, TARGET_NAMESPACE), List.of(candidate), value -> STABLE_BYTES);
        String canonical = new String(
                MappingResolutionDecisionSerializer.canonicalBytes(decision), StandardCharsets.UTF_8);

        assertTrue(canonical.contains("fabric-yarn"), "规范身份必须包含 provider");
        assertTrue(canonical.contains("1.21.11+build.2"), "规范身份必须包含版本");
        assertTrue(canonical.contains(SOURCE_NAMESPACE), "规范身份必须包含源命名空间");
        assertTrue(canonical.contains(TARGET_NAMESPACE), "规范身份必须包含目标命名空间");
        assertTrue(canonical.contains(STABLE_DIGEST), "规范身份必须包含实际内容摘要");
        assertTrue(canonical.contains("fixture://fabric-yarn/maven-pinned"), "规范身份必须包含来源 URI");
        assertTrue(canonical.contains("maven-sidecar"), "规范身份必须包含来源证明");
        assertTrue(canonical.contains("mapping-io"), "规范身份必须包含转换工具链");
    }

    @Test
    @DisplayName("只读锁重放遇到 provider、版本、摘要、命名空间、来源或转换链漂移时失败并保留旧锁")
    void readOnlyReplayRejectsIdentityDriftAndKeepsOldLock() throws IOException {
        MappingLockWorkflow.update(project, snapshot, catalog, database, digest, schema);
        byte[] original = Files.readAllBytes(lock);
        List<String> driftedCatalogs = List.of(
                LOCK_CATALOG.formatted(LOCK_CANDIDATE.replace("fabric-intermediary", "fabric-yarn")),
                LOCK_CATALOG.formatted(LOCK_CANDIDATE.replace("1.21.11", "1.21.11+build.2")),
                LOCK_CATALOG.formatted(LOCK_CANDIDATE.replace(LOCK_DIGEST, STABLE_DIGEST)),
                LOCK_CATALOG.formatted(LOCK_CANDIDATE.replace("\"targetNamespace\":\"intermediary\"", "\"targetNamespace\":\"named\"")),
                LOCK_CATALOG.formatted(LOCK_CANDIDATE.replace("intermediary-1.21.11", "intermediary-drift")),
                LOCK_CATALOG.formatted(LOCK_CANDIDATE.replace("\"toolVersion\":\"0.7.2\"", "\"toolVersion\":\"0.8.0\"")));

        for (String drifted : driftedCatalogs) {
            Files.writeString(catalog, drifted);
            MappingLockException first = assertThrows(MappingLockException.class,
                    () -> MappingLockWorkflow.validate(project, snapshot, catalog, database, digest, schema));
            MappingLockException second = assertThrows(MappingLockException.class,
                    () -> MappingLockWorkflow.validate(project, snapshot, catalog, database, digest, schema));
            assertEquals(first.getMessage(), second.getMessage(), "锁漂移诊断必须稳定");
            assertArrayEquals(original, Files.readAllBytes(lock), "只读重放失败不得修改旧锁");
        }
    }

    @Test
    @DisplayName("显式更新遇到实际映射摘要失配时失败并保留旧锁，不自动更新或回退 fixture")
    void explicitUpdateFailurePreservesOldLock() throws IOException {
        MappingLockWorkflow.update(project, snapshot, catalog, database, digest, schema);
        byte[] original = Files.readAllBytes(lock);
        String wrongBytes = LOCK_CANDIDATE.replace(LOCK_CONTENT, "bWFwcGluZy1i");
        Files.writeString(catalog, LOCK_CATALOG.formatted(wrongBytes));

        MappingLockException exception = assertThrows(MappingLockException.class,
                () -> MappingLockWorkflow.update(project, snapshot, catalog, database, digest, schema));

        assertEquals("AICL-MAPPING-CHECKSUM-MISMATCH", exception.code(), "显式更新必须报告实际摘要失配");
        assertArrayEquals(original, Files.readAllBytes(lock), "更新失败不得覆盖旧锁");
        assertFalse(exception.getMessage().contains("fallback"), "失败不得暗示回退 fixture");
    }

    @Test
    @DisplayName("remap 决策只验证命名空间与转换链事实，不启动 tiny-remapper 外部进程")
    void remapDecisionUsesNamespaceFactsWithoutLaunchingProcess() {
        MappingCandidate intermediaryToNamed = candidate(
                "fabric-yarn", "1.21.11+build.2", SOURCE_NAMESPACE, TARGET_NAMESPACE,
                STABLE_BYTES, 1, "maven-pinned");
        MappingResolutionDecision decision = new MappingResolver().resolve(
                request(SOURCE_NAMESPACE, TARGET_NAMESPACE), List.of(intermediaryToNamed), value -> STABLE_BYTES);

        assertEquals(SOURCE_NAMESPACE, decision.resolution().candidate().selection().sourceNamespace(),
                "remap 输入必须保留实际源命名空间");
        assertEquals(TARGET_NAMESPACE, decision.resolution().candidate().selection().targetNamespace(),
                "remap 输出必须保留实际目标命名空间");
        assertEquals("mapping-io", decision.resolution().candidate().transformationPath().get(0).toolId(),
                "本批次只验证已记录的转换链事实");
        assertFalse(decision.resolution().candidate().transformationPath().stream()
                .anyMatch(step -> step.toolId().equals("tiny-remapper")),
                "本批次不得启动或绑定 tiny-remapper");
    }

    private static MappingRequest request(String sourceNamespace, String targetNamespace) {
        return new MappingRequest(
                new LoomTarget(TARGET_VERSION, LoaderId.FABRIC), sourceNamespace, targetNamespace,
                List.of("fabric-yarn", "fabric-intermediary"), null, List.of("tiny-v2"), Map.of());
    }

    private static MappingCandidate candidate(
            String provider, String version, String sourceNamespace, String targetNamespace,
            byte[] bytes, int priority, String sourceName) {
        String digest = ChecksumVerifier.sha256(bytes);
        String uri = "fixture://" + provider + "/" + sourceName;
        MappingSelection selection = new MappingSelection(provider, version, sourceNamespace, targetNamespace, digest);
        ProvenanceRecord provenance = new ProvenanceRecord(
                sourceName, uri, "fabric-meta", "rev-" + version, digest, "mapping-io", 1, List.of("maven-sidecar"));
        MappingTransformationStep step = new MappingTransformationStep(
                "mapping-io-transform", sourceNamespace, targetNamespace, "mapping-io", "0.7.2");
        return new MappingCandidate(selection, uri, provenance, List.of("tiny-v2"), List.of(step), priority);
    }

    private static byte[] tinyV2(String sourceNamespace, String targetNamespace) {
        return ("tiny\t2\t0\t" + sourceNamespace + "\t" + targetNamespace + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static Path resource(String name) throws Exception {
        return Path.of(FabricMappingResolutionRedTest.class.getResource(name).toURI());
    }

    private record InjectedProviderMetadata(String providerId, String version, String sourceUri) {
    }
}
