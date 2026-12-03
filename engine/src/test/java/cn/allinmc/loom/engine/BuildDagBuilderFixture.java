package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.BackendCapabilitySnapshot;
import cn.allinmc.loom.model.BuildNode;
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
import cn.allinmc.loom.model.PlannerMappingIdentity;
import cn.allinmc.loom.model.PlannerPolicy;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.PlannerTargetInput;
import cn.allinmc.loom.model.ProvenanceRecord;
import cn.allinmc.loom.model.SourceLayer;
import cn.allinmc.loom.model.SourceModel;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import cn.allinmc.loom.model.VersionRecord;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 构图器的内存样例：只提供请求事实，不生成预期的节点、边或摘要。 */
final class BuildDagBuilderFixture {
    static final String BACKEND = "fixture@backend";
    static final String PROFILE = "fixture@v1";
    static final String MC = "1.21.1";
    static final String OTHER = "1.20.1";
    static final BuildNode.Database DATABASE = new BuildNode.Database(1, "fixture-db", "a".repeat(64));
    static final String OVERLAY = "b".repeat(64);
    static final JavaRoleRequirements REQUIRED = new JavaRoleRequirements(17, 11, 21, null);
    static final JavaAvailability AVAILABLE = new JavaAvailability(23, Set.of(11, 17), Set.of(21, 22), Set.of(8, 17));
    static final BuildNode.Inputs INPUTS = new BuildNode.Inputs(DATABASE, OVERLAY, REQUIRED, AVAILABLE);
    private static final String MAPPING = "c".repeat(64);

    private BuildDagBuilderFixture() {}

    record Target(String minecraft, BackendCapabilitySnapshot backend) {
        String displayId() {
            return "fabric-" + minecraft;
        }

        BuildNode.Target expectedTarget() {
            return new BuildNode.Target("record-" + minecraft, minecraft, LoaderId.FABRIC, "fixture-loader",
                    backend == null ? null : BACKEND, backend == null ? null : PROFILE,
                    new PlannerMappingIdentity("fixture", "1", "official", "named", MAPPING));
        }

        VersionRecord record(JavaRoleRequirements required) {
            return new VersionRecord(1, "record-" + minecraft, minecraft, LoaderId.FABRIC, "fixture-loader",
                    "fixture", required, "auto", BACKEND, DatabaseStatus.STABLE, List.of("fixture"), List.of());
        }

        PlannerTargetInput input(String overlayHash) {
            var overlay = new OverlayManifest("fixture", displayId(), minecraft, minecraft, LoaderId.FABRIC,
                    SourceLayer.fixedOrder(), List.of(), List.of(), Map.of(), overlayHash);
            return new PlannerTargetInput("record-" + minecraft, mapping(), overlay, backend);
        }
    }

    static BackendCapabilitySnapshot backend(boolean remap, String... types) {
        return new BackendCapabilitySnapshot(BACKEND, PROFILE, Set.of("compile"), Set.of(types), remap);
    }

    static PlannerRequest request(Target... targets) {
        return request(INPUTS, PlannerPolicy.defaultPolicy(), targets);
    }

    static PlannerRequest request(BuildNode.Inputs facts, PlannerPolicy policy, Target... targets) {
        var targetList = Arrays.asList(targets);
        var requested = targetList.stream().map(t -> new LoomTarget(t.minecraft(), LoaderId.FABRIC)).toList();
        var snapshot = new LoomSnapshot(MC, requested.stream().map(LoomTarget::loader).distinct().toList(), requested,
                new ExecutionModel(true, 1, 1, 1, false), new MappingModel("auto", Map.of()),
                new SourceModel(List.of()), new CacheModel(true));
        var db = facts.database();
        var database = new VersionDatabaseSnapshot(db.schema(), db.snapshotId(), "2026-01-01T00:00:00Z", "fixture",
                db.contentSha256(), targetList.stream().map(t -> t.record(facts.javaRequirements())).toList());
        return new PlannerRequest(snapshot, database, targetList.stream().map(t -> t.input(facts.overlaySha256())).toList(),
                facts.javaAvailability(), policy);
    }

    private static MappingResolutionDecision mapping() {
        var selection = new MappingSelection("fixture", "1", "official", "named", MAPPING);
        var provenance = new ProvenanceRecord("mapping", "fixture://mapping", "fixture", "revision", MAPPING,
                "fixture", 1, List.of());
        var candidate = new MappingCandidate(selection, "fixture://mapping", provenance, List.of("tiny"),
                List.of(new MappingTransformationStep("step", "official", "named", "tool", "1")), 1);
        var evaluation = new MappingCandidateEvaluation(candidate, true, new MappingScore("declared-priority-v1", 1),
                null, null, "候选通过", true);
        return new MappingResolutionDecision("resolver", MappingSelectionMode.AUTO, "declared-priority-v1",
                new MappingResolution(candidate, candidate.transformationPath()), 1, List.of(evaluation));
    }
}
