package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.BackendCapabilitySnapshot;
import cn.allinmc.loom.model.CacheModel;
import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.ExecutionModel;
import cn.allinmc.loom.model.JavaAvailability;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomSnapshot;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingCandidateEvaluation;
import cn.allinmc.loom.model.MappingModel;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingResolutionDecision;
import cn.allinmc.loom.model.MappingScore;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingSelectionMode;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.OverlayManifest;
import cn.allinmc.loom.model.PlannerDiagnosticCode;
import cn.allinmc.loom.model.PlannerPolicy;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.PlannerTargetInput;
import cn.allinmc.loom.model.ResourceStrategy;
import cn.allinmc.loom.model.SourceLayer;
import cn.allinmc.loom.model.SourceModel;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import cn.allinmc.loom.model.VersionRecord;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("FR-07A Planner 目标解析器")
class PlannerTargetResolverTest {
    @Test
    @DisplayName("完整单目标应解析为 resolved")
    void completeTargetResolves() {
        VersionRecord record = record("record-fabric", "1.21.1", LoaderId.FABRIC, "0.16.9", DatabaseStatus.STABLE, "fixture-backend");
        PlannerRequest request = request(
                List.of(new LoomTarget("1.21.1", LoaderId.FABRIC)),
                List.of(record),
                List.of(new PlannerTargetInput(record.id(), mapping(), overlay("fabric-1.21.1", "1.21.1", LoaderId.FABRIC), backend())),
                PlannerPolicy.defaultPolicy());

        var resolution = new PlannerTargetResolver().resolve(request);

        assertEquals(1, resolution.resolvedTargets().size(), "完整目标应进入 resolved");
        assertTrue(resolution.skippedTargets().isEmpty(), "完整目标不应跳过");
        assertEquals("1.21.1", resolution.resolvedTargets().get(0).identity().minecraftVersion());
        assertEquals("0.16.9", resolution.resolvedTargets().get(0).identity().loaderVersion());
    }

    @ParameterizedTest(name = "数据库后端为 {0} 时不推断后端身份")
    @NullSource
    @ValueSource(strings = "fixture-backend")
    @DisplayName("后端可选且未提供时应解析目标并保留稳定的无后端身份")
    void optionalBackendResolvesWithoutInventingProfile(String databaseBackend) {
        var policy = new PlannerPolicy(Set.of(DatabaseStatus.STABLE), false, false, Set.of());
        var request = missingBackendRequest(databaseBackend, policy);
        var resolver = new PlannerTargetResolver();
        var resolution = resolver.resolve(request);

        assertTrue(resolution.skippedTargets().isEmpty());
        assertTrue(resolution.diagnostics().isEmpty());
        assertEquals(1, resolution.resolvedTargets().size());
        var target = resolution.resolvedTargets().get(0);
        assertNull(target.backend());
        assertNull(target.identity().backendProfile());
        assertEquals("fabric-1.21.1", target.identity().targetId());
        assertEquals(target.identity(), resolver.resolve(request).resolvedTargets().get(0).identity());
    }

    @Test
    @DisplayName("默认要求后端或显式要求能力时缺少后端应跳过并报告稳定诊断")
    void missingRequiredBackendSkipsWithDiagnostic() {
        for (var policy : List.of(PlannerPolicy.defaultPolicy(),
                new PlannerPolicy(Set.of(DatabaseStatus.STABLE), false, false, Set.of("compile")))) {
            var resolution = new PlannerTargetResolver().resolve(missingBackendRequest(null, policy));

            assertTrue(resolution.resolvedTargets().isEmpty());
            assertEquals(1, resolution.skippedTargets().size());
            var skipped = resolution.skippedTargets().get(0);
            assertEquals("fabric-1.21.1", skipped.targetId());
            assertEquals(1, skipped.diagnostics().size());
            assertEquals("AICL-BACKEND-CAPABILITY-MISSING", skipped.diagnostics().get(0).code().value());
            assertEquals("/targetInput/backend", skipped.diagnostics().get(0).fieldPath());
            assertEquals(skipped.diagnostics(), resolution.diagnostics());
        }
    }

    private static PlannerRequest missingBackendRequest(String databaseBackend, PlannerPolicy policy) {
        var record = record("record-fabric", "1.21.1", LoaderId.FABRIC, "0.16.9", DatabaseStatus.STABLE, databaseBackend);
        return request(List.of(new LoomTarget("1.21.1", LoaderId.FABRIC)), List.of(record),
                List.of(new PlannerTargetInput(record.id(), mapping(), overlay("fabric-1.21.1", "1.21.1", LoaderId.FABRIC), null)), policy);
    }

    @Test
    @DisplayName("明确允许 unverified 时完整目标仍可 resolved 并保留诊断")
    void allowedUnverifiedTargetResolvesWithDiagnostic() {
        VersionRecord record = record("record-unverified", "1.21.1", LoaderId.FABRIC, "0.16.9", DatabaseStatus.UNVERIFIED, "fixture-backend");
        PlannerPolicy defaults = PlannerPolicy.defaultPolicy();
        PlannerRequest request = request(
                List.of(new LoomTarget("1.21.1", LoaderId.FABRIC)), List.of(record),
                List.of(new PlannerTargetInput(record.id(), mapping(), overlay("fabric-1.21.1", "1.21.1", LoaderId.FABRIC), backend())),
                new PlannerPolicy(defaults.allowedStatuses(), true, defaults.requireBackend(), Set.of()));

        var resolution = new PlannerTargetResolver().resolve(request);

        assertEquals(1, resolution.resolvedTargets().size(), "允许 unverified 时完整目标应 resolved");
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.TARGET_UNVERIFIED),
                "resolved 目标仍应保留 unverified 诊断");
    }

    @Test
    @DisplayName("一个目标缺少后端时不应阻断另一个独立目标")
    void independentTargetsResolveAndSkipSeparately() {
        VersionRecord first = record("record-a", "1.20.1", LoaderId.FABRIC, "0.15.0", DatabaseStatus.STABLE, "fixture-backend");
        VersionRecord second = record("record-b", "1.21.1", LoaderId.FORGE, "49.0.0", DatabaseStatus.STABLE, "fixture-backend");
        PlannerRequest request = request(
                List.of(new LoomTarget("1.21.1", LoaderId.FORGE), new LoomTarget("1.20.1", LoaderId.FABRIC)),
                List.of(first, second),
                List.of(
                        new PlannerTargetInput(second.id(), mapping(), overlay("forge-1.21.1", "1.21.1", LoaderId.FORGE), null),
                        new PlannerTargetInput(first.id(), mapping(), overlay("fabric-1.20.1", "1.20.1", LoaderId.FABRIC), backend())),
                PlannerPolicy.defaultPolicy());

        var resolution = new PlannerTargetResolver().resolve(request);

        assertEquals(List.of("1.20.1"), resolution.resolvedTargets().stream()
                .map(target -> target.identity().minecraftVersion()).toList(), "可解析目标应稳定排序");
        assertEquals(1, resolution.skippedTargets().size(), "缺后端目标应单独跳过");
        assertEquals(PlannerDiagnosticCode.BACKEND_CAPABILITY_MISSING,
                resolution.skippedTargets().get(0).diagnostics().get(0).code());
    }

    @Test
    @DisplayName("真实 unverified 且 backend 缺失的约束应保留为跳过证据")
    void unverifiedAndIncompleteFixtureSkipsByDefault() {
        VersionRecord record = record("fixture", "test-minecraft", LoaderId.FABRIC, null, DatabaseStatus.UNVERIFIED, null);
        PlannerRequest request = request(
                List.of(new LoomTarget("test-minecraft", LoaderId.FABRIC)), List.of(record),
                List.of(new PlannerTargetInput(record.id(), mapping(), null, null)), PlannerPolicy.defaultPolicy());

        var resolution = new PlannerTargetResolver().resolve(request);

        assertTrue(resolution.resolvedTargets().isEmpty());
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.TARGET_UNVERIFIED));
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.LOADER_NO_RELEASE));
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.BACKEND_CAPABILITY_MISSING));
    }

    @Test
    @DisplayName("允许 unverified 仍不能绕过缺少 Loader、Java、映射、Overlay 或 backend")
    void allowUnverifiedDoesNotInventMissingCapabilities() {
        VersionRecord record = record("fixture", "test-minecraft", LoaderId.FABRIC, null, DatabaseStatus.UNVERIFIED, null);
        PlannerPolicy defaults = PlannerPolicy.defaultPolicy();
        PlannerPolicy policy = new PlannerPolicy(
                defaults.allowedStatuses(), true, true, Set.of());
        PlannerRequest request = request(
                List.of(new LoomTarget("test-minecraft", LoaderId.FABRIC)), List.of(record),
                List.of(new PlannerTargetInput(record.id(), null, null, null)), policy);

        var resolution = new PlannerTargetResolver().resolve(request);

        assertTrue(resolution.resolvedTargets().isEmpty());
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.TARGET_UNVERIFIED));
    }

    @Test
    @DisplayName("缺失目标、重复输入和 unsupported 状态应产生稳定诊断")
    void missingDuplicateAndUnsupportedTargetsAreDiagnosed() {
        VersionRecord unsupported = record("record-unsupported", "1.19.4", LoaderId.FABRIC, "0.14.0", DatabaseStatus.UNSUPPORTED, "fixture-backend");
        PlannerRequest request = request(
                List.of(new LoomTarget("1.19.4", LoaderId.FABRIC), new LoomTarget("missing", LoaderId.FABRIC)),
                List.of(unsupported),
                List.of(new PlannerTargetInput(unsupported.id(), mapping(), overlay("fabric-1.19.4", "1.19.4", LoaderId.FABRIC), backend()),
                        new PlannerTargetInput(unsupported.id(), mapping(), overlay("fabric-1.19.4", "1.19.4", LoaderId.FABRIC), backend())),
                PlannerPolicy.defaultPolicy());

        var resolution = new PlannerTargetResolver().resolve(request);

        assertEquals(0, resolution.resolvedTargets().size(), "unsupported 和缺失目标都不得 resolved");
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.TARGET_INPUT_DUPLICATE));
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.TARGET_UNAVAILABLE));
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.TARGET_STATUS_NOT_ALLOWED));
    }

    @Test
    @DisplayName("Java 四角色、映射、Overlay 和 backend 能力不足应分别诊断")
    void missingJavaMappingOverlayAndBackendCapabilitiesAreDiagnosed() {
        VersionRecord record = new VersionRecord(1, "record-incomplete", "1.21.1", LoaderId.FABRIC, "0.16.9", "fixture",
                new JavaRoleRequirements(21, 21, 21, 21), "auto", "fixture-backend", DatabaseStatus.STABLE,
                List.of("fixture"), List.of());
        PlannerPolicy policy = new PlannerPolicy(Set.of(DatabaseStatus.STABLE), false, true, Set.of("run"));
        PlannerRequest request = request(
                List.of(new LoomTarget("1.21.1", LoaderId.FABRIC)), List.of(record),
                List.of(new PlannerTargetInput(record.id(), mapping("short"), overlay("wrong-target", "1.21.1", LoaderId.FABRIC),
                        new BackendCapabilitySnapshot("fixture-backend", "v1", Set.of("compile"), Set.of(), false))), policy);
        request = new PlannerRequest(request.snapshot(), request.database(), request.targetInputs(),
                new JavaAvailability(17, Set.of(17), Set.of(17), Set.of(17)), policy);

        var resolution = new PlannerTargetResolver().resolve(request);

        assertTrue(resolution.resolvedTargets().isEmpty(), "能力不足的目标不得进入 resolved");
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.JAVA_TOOLCHAIN_MISSING));
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.MAPPING_NO_PATH));
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.OVERLAY_MISSING));
        assertTrue(resolution.diagnostics().stream().anyMatch(d -> d.code() == PlannerDiagnosticCode.BACKEND_CAPABILITY_MISSING));
    }

    @Test
    @DisplayName("输入顺序变化不应改变解析目标和诊断顺序")
    void inputOrderDoesNotChangeResolutionOrder() {
        VersionRecord first = record("record-a", "1.20.1", LoaderId.FABRIC, "0.15.0", DatabaseStatus.STABLE, "fixture-backend");
        VersionRecord second = record("record-b", "1.21.1", LoaderId.FORGE, "49.0.0", DatabaseStatus.STABLE, "fixture-backend");
        PlannerRequest one = request(
                List.of(new LoomTarget("1.21.1", LoaderId.FORGE), new LoomTarget("1.20.1", LoaderId.FABRIC)),
                List.of(first, second),
                List.of(new PlannerTargetInput(second.id(), mapping(), overlay("forge-1.21.1", "1.21.1", LoaderId.FORGE), backend()),
                        new PlannerTargetInput(first.id(), mapping(), overlay("fabric-1.20.1", "1.20.1", LoaderId.FABRIC), backend())),
                PlannerPolicy.defaultPolicy());
        PlannerRequest two = request(
                List.of(new LoomTarget("1.20.1", LoaderId.FABRIC), new LoomTarget("1.21.1", LoaderId.FORGE)),
                List.of(second, first),
                List.of(new PlannerTargetInput(first.id(), mapping(), overlay("fabric-1.20.1", "1.20.1", LoaderId.FABRIC), backend()),
                        new PlannerTargetInput(second.id(), mapping(), overlay("forge-1.21.1", "1.21.1", LoaderId.FORGE), backend())),
                PlannerPolicy.defaultPolicy());

        var firstResolution = new PlannerTargetResolver().resolve(one);
        var secondResolution = new PlannerTargetResolver().resolve(two);

        assertEquals(firstResolution.resolvedTargets(), secondResolution.resolvedTargets());
        assertEquals(firstResolution.diagnostics(), secondResolution.diagnostics());
    }

    private static PlannerRequest request(List<LoomTarget> targets, List<VersionRecord> records,
            List<PlannerTargetInput> inputs, PlannerPolicy policy) {
        return new PlannerRequest(snapshot(targets), database(records), inputs,
                new JavaAvailability(21, Set.of(17, 21), Set.of(17, 21), Set.of(17, 21)), policy);
    }

    private static LoomSnapshot snapshot(List<LoomTarget> targets) {
        return new LoomSnapshot("1.21.1", targets.stream().map(LoomTarget::loader).distinct().toList(), targets,
                new ExecutionModel(true, 1, 1, 1, false), new MappingModel("auto", Map.of()),
                new SourceModel(List.of()), new CacheModel(true));
    }

    private static VersionDatabaseSnapshot database(List<VersionRecord> records) {
        return new VersionDatabaseSnapshot(1, "snapshot", "2026-01-01T00:00:00Z", "parser", "a".repeat(64), records);
    }

    private static VersionRecord record(String id, String minecraft, LoaderId loader, String loaderVersion,
            DatabaseStatus status, String backend) {
        return new VersionRecord(1, id, minecraft, loader, loaderVersion, "fixture",
                new JavaRoleRequirements(17, 17, 17, 17), "auto", backend, status, List.of("fixture"), List.of());
    }

    private static MappingResolutionDecision mapping() {
        return mapping("a".repeat(64));
    }

    private static MappingResolutionDecision mapping(String digest) {
        MappingSelection selection = new MappingSelection("fixture", "1", "official", "named", digest);
        MappingCandidate candidate = new MappingCandidate(selection, "fixture://mapping", new cn.allinmc.loom.model.ProvenanceRecord(
                "mapping", "fixture://mapping", "fixture", "revision", digest, "fixture", 1, List.of()),
                List.of("tiny"), List.of(new MappingTransformationStep("step", "official", "named", "tool", "1")), 1);
        MappingCandidateEvaluation evaluation = new MappingCandidateEvaluation(candidate, true,
                new MappingScore("declared-priority-v1", 1), null, null, "候选通过", true);
        return new MappingResolutionDecision("resolver", MappingSelectionMode.AUTO, "declared-priority-v1",
                new MappingResolution(candidate, candidate.transformationPath()), 1, List.of(evaluation));
    }

    private static OverlayManifest overlay(String targetId, String minecraft, LoaderId loader) {
        return new OverlayManifest("resolver", targetId, minecraft, minecraft, loader, SourceLayer.fixedOrder(),
                List.of(), List.of(), Map.of("metadata", ResourceStrategy.SELECT_HIGHEST), "b".repeat(64));
    }

    private static BackendCapabilitySnapshot backend() {
        return new BackendCapabilitySnapshot("fixture-backend", "v1", Set.of("compile"), Set.of("compile"), false);
    }
}
