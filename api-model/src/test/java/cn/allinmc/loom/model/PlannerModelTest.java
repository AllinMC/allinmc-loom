package cn.allinmc.loom.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("FR-07A Planner 不可变模型")
class PlannerModelTest {
    @Test
    @DisplayName("Java 与后端能力集合应排序且不可变")
    void capabilityCollectionsRemainSortedAndImmutable() {
        JavaAvailability java = new JavaAvailability(17, Set.of(21, 17), Set.of(8, 17), Set.of(21, 17));
        BackendCapabilitySnapshot backend = new BackendCapabilitySnapshot(
                "fixture", "v1", Set.of("z", "a"), Set.of("compile", "resolve"), true);

        assertEquals(List.of(17, 21), java.compilerJavas().stream().toList(), "Java 集合应按数值排序");
        assertEquals(List.of("a", "z"), backend.capabilities().stream().toList(), "能力集合应按名称排序");
        assertThrows(UnsupportedOperationException.class, () -> java.compilerJavas().add(8));
        assertThrows(UnsupportedOperationException.class, () -> backend.capabilities().add("x"));
    }

    @Test
    @DisplayName("Planner 请求与解析结果列表应防御性复制并稳定排序")
    void plannerCollectionsRemainImmutableAndStable() {
        PlannerTargetInput first = new PlannerTargetInput("record-b", null, null, null);
        PlannerTargetInput second = new PlannerTargetInput("record-a", null, null, null);
        PlannerRequest request = new PlannerRequest(
                snapshot(), database(), List.of(first, second),
                new JavaAvailability(17, Set.of(17), Set.of(17), Set.of(17)), PlannerPolicy.defaultPolicy());

        assertEquals(List.of("record-a", "record-b"), request.targetInputs().stream().map(PlannerTargetInput::recordId).toList());
        assertThrows(UnsupportedOperationException.class, () -> request.targetInputs().add(first));
    }

    @Test
    @DisplayName("无后端身份应稳定排在有后端身份之前且不接受空白配置名")
    void absentBackendProfileSortsBeforePresentProfiles() {
        var mapping = new PlannerMappingIdentity("fixture", "1", "official", "named", "a".repeat(64));
        var absent = new PlannerTargetIdentity("1.21.1", LoaderId.FABRIC, "1", null, mapping);
        var present = new PlannerTargetIdentity("1.21.1", LoaderId.FABRIC, "1", "<none>", mapping);

        assertTrue(absent.sortKey().compareTo(present.sortKey()) < 0);
        assertThrows(IllegalArgumentException.class,
                () -> new PlannerTargetIdentity("1.21.1", LoaderId.FABRIC, "1", " ", mapping));
    }

    @Test
    @DisplayName("默认策略应拒绝 unsupported 和未验证目标")
    void defaultPolicyRejectsUnsupportedAndUnverified() {
        PlannerPolicy policy = PlannerPolicy.defaultPolicy();

        assertEquals(Set.of(DatabaseStatus.EXPERIMENTAL, DatabaseStatus.PREVIEW, DatabaseStatus.STABLE), policy.allowedStatuses());
        assertEquals(false, policy.allowUnverified());
        assertEquals(true, policy.requireBackend());
    }

    private static LoomSnapshot snapshot() {
        return new LoomSnapshot(
                "1.21.1", List.of(LoaderId.FABRIC), List.of(new LoomTarget("1.21.1", LoaderId.FABRIC)),
                new ExecutionModel(true, 1, 1, 1, false),
                new MappingModel("auto", java.util.Map.of()), new SourceModel(List.of()), new CacheModel(true));
    }

    private static VersionDatabaseSnapshot database() {
        return new VersionDatabaseSnapshot(1, "snapshot", "2026-01-01T00:00:00Z", "parser", "a".repeat(64), List.of());
    }
}
