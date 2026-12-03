package cn.allinmc.loom.engine;

import static cn.allinmc.loom.engine.BuildDagBuilderFixture.AVAILABLE;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.DATABASE;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.MC;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.OTHER;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.OVERLAY;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.REQUIRED;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.backend;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.request;

import cn.allinmc.loom.engine.BuildDagBuilderFixture.Target;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.JavaAvailability;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomSnapshot;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingCandidateEvaluation;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingResolutionDecision;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingSelectionMode;
import cn.allinmc.loom.model.OverlayManifest;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.PlannerTargetInput;
import cn.allinmc.loom.model.ProvenanceRecord;
import cn.allinmc.loom.model.SourceModel;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import cn.allinmc.loom.model.VersionRecord;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;

/** 从已验收的构图样例派生请求；不生成计划正文、节点身份或预期摘要。 */
final class BuildPlanProjectionFixture {
    static final String CHANGED_MAPPING = "d".repeat(64);
    static final String TOOLCHAIN = "夹具\"工具链\"-I\u0307";
    private static final String JAVA_PATH = "/resolvedTargets/0/java/";

    private BuildPlanProjectionFixture() {}

    static PlannerRequest withTargets(PlannerRequest base, List<LoomTarget> targets) {
        var s = base.snapshot();
        var snapshot = new LoomSnapshot(s.minecraftVersion(), targets.stream().map(LoomTarget::loader).distinct().toList(),
                targets, s.execution(), s.mappings(), s.sources(), s.cache());
        return new PlannerRequest(snapshot, base.database(), base.targetInputs(), base.javaAvailability(), base.policy());
    }

    static PlannerRequest ambiguousRecords(PlannerRequest base) {
        var db = base.database();
        var r = db.records().get(0);
        var second = new VersionRecord(r.schema(), "another-record", r.minecraft(), r.loader(), "other-fixture-loader",
                r.toolchainProfile(), r.java(), r.mappingPolicy(), r.backend(), r.status(), r.evidence(), r.provenance());
        var i = base.targetInputs().get(0);
        var other = new PlannerTargetInput(second.id(), i.mapping(), i.overlay(), i.backend());
        var database = new VersionDatabaseSnapshot(db.schema(), db.snapshotId(), db.generatedAt(), db.parserVersion(),
                db.contentSha256(), List.of(r, second));
        return new PlannerRequest(base.snapshot(), database, List.of(i, other), base.javaAvailability(), base.policy());
    }

    static PlannerRequest unverified(PlannerRequest base) {
        var db = base.database();
        var r = db.records().get(0);
        var record = new VersionRecord(r.schema(), r.id(), r.minecraft(), r.loader(), r.loaderVersion(),
                r.toolchainProfile(), r.java(), r.mappingPolicy(), r.backend(), DatabaseStatus.UNVERIFIED,
                r.evidence(), r.provenance());
        var database = new VersionDatabaseSnapshot(db.schema(), db.snapshotId(), db.generatedAt(), db.parserVersion(),
                db.contentSha256(), List.of(record));
        return new PlannerRequest(base.snapshot(), database, base.targetInputs(), base.javaAvailability(), base.policy());
    }

    /** 记录标识顺序故意与版本、展示标识顺序相反，另用同一版本下两个不同的加载器检验次关键字。 */
    static PlannerRequest orderedRequest(boolean reverse) {
        var entries = new ArrayList<>(List.of(
                new Entry(new Target(OTHER, backend(true)), "z-excluded", LoaderId.FORGE),
                new Entry(new Target(MC, backend(false, "prepare_development_classpath", "compile")), "a-kept", LoaderId.FABRIC),
                new Entry(new Target("1.19-fixture", null), "s-skipped", LoaderId.NEOFORGE),
                new Entry(new Target(OTHER, backend(false)), "m-kept", LoaderId.NEOFORGE),
                new Entry(new Target("1.22-fixture", backend(false, "VERIFY")), "b-excluded", LoaderId.FABRIC)));
        if (reverse) {
            Collections.reverse(entries);
        }
        var base = withTargets(request(), entries.stream().map(e -> new LoomTarget(e.target().minecraft(), e.loader())).toList());
        var db = base.database();
        var database = new VersionDatabaseSnapshot(db.schema(), db.snapshotId(), db.generatedAt(), db.parserVersion(),
                db.contentSha256(), entries.stream().map(Entry::record).toList());
        return new PlannerRequest(base.snapshot(), database, entries.stream().map(Entry::input).toList(),
                base.javaAvailability(), base.policy());
    }

    private record Entry(Target target, String id, LoaderId loader) {
        VersionRecord record() {
            var r = target.record(REQUIRED);
            return new VersionRecord(r.schema(), id, r.minecraft(), loader, r.loaderVersion(), TOOLCHAIN, r.java(),
                    r.mappingPolicy(), r.backend(), r.status(), r.evidence(), r.provenance());
        }

        PlannerTargetInput input() {
            var i = target.input(OVERLAY);
            var o = i.overlay();
            var overlay = new OverlayManifest(o.resolverVersion(), loader.value() + "-" + target.minecraft(),
                    target.minecraft(), o.versionFamily(), loader, o.layerOrder(), o.selected(), o.shadowed(),
                    o.resourceStrategies(), o.contentSha256());
            return new PlannerTargetInput(id, i.mapping(), overlay, i.backend());
        }
    }

    static Stream<Arguments> factChanges() {
        var compiler = AVAILABLE.compilerJavas();
        var runtime = AVAILABLE.runtimeJavas();
        var worker = AVAILABLE.workerJavas();
        return Stream.of(
                Arguments.of("/database/schema", 2, database(2, DATABASE.snapshotId(), DATABASE.contentSha256())),
                Arguments.of("/database/snapshotId", "next-db", database(1, "next-db", DATABASE.contentSha256())),
                Arguments.of("/database/contentSha256", "e".repeat(64), database(1, DATABASE.snapshotId(), "e".repeat(64))),
                Arguments.of("/resolvedTargets/0/overlaySha256", "f".repeat(64),
                        new BuildNode.Inputs(DATABASE, "f".repeat(64), REQUIRED, AVAILABLE)),
                Arguments.of(JAVA_PATH + "host/required", 18, requirements(18, 11, 21, null)),
                Arguments.of(JAVA_PATH + "compiler/required", 17, requirements(17, 17, 21, null)),
                Arguments.of(JAVA_PATH + "runtime/required", 22, requirements(17, 11, 22, null)),
                Arguments.of(JAVA_PATH + "worker/required", 8, requirements(17, 11, 21, 8)),
                Arguments.of(JAVA_PATH + "host/available", 24, available(24, compiler, runtime, worker)),
                Arguments.of(JAVA_PATH + "compiler/available", List.of(11, 17, 24), available(23, Set.of(24, 11, 17), runtime, worker)),
                Arguments.of(JAVA_PATH + "runtime/available", List.of(19, 21, 22), available(23, compiler, Set.of(22, 19, 21), worker)),
                Arguments.of(JAVA_PATH + "worker/available", List.of(8, 17, 25), available(23, compiler, runtime, Set.of(25, 8, 17))));
    }

    private static BuildNode.Inputs database(int schema, String id, String digest) {
        return new BuildNode.Inputs(new BuildNode.Database(schema, id, digest), OVERLAY, REQUIRED, AVAILABLE);
    }

    private static BuildNode.Inputs requirements(int host, Integer compiler, Integer runtime, Integer worker) {
        return new BuildNode.Inputs(DATABASE, OVERLAY, new JavaRoleRequirements(host, compiler, runtime, worker), AVAILABLE);
    }

    private static BuildNode.Inputs available(int host, Set<Integer> compiler, Set<Integer> runtime, Set<Integer> worker) {
        return new BuildNode.Inputs(DATABASE, OVERLAY, REQUIRED, new JavaAvailability(host, compiler, runtime, worker));
    }

    static PlannerRequest changedMapping(PlannerRequest base, String change) {
        var input = base.targetInputs().get(0);
        var decision = input.mapping();
        var candidate = decision.resolution().candidate();
        var selection = candidate.selection();
        var proof = candidate.provenance();
        var mode = decision.selectionMode();
        String reason = decision.evaluations().get(0).reason();
        switch (change) {
            case "评估说明" -> reason = "同一候选通过了额外的离线核对";
            case "锁定模式" -> mode = MappingSelectionMode.LOCKED;
            case "映射内容" -> {
                selection = new MappingSelection(selection.providerId(), selection.mappingVersion(),
                        selection.sourceNamespace(), selection.targetNamespace(), CHANGED_MAPPING);
                proof = new ProvenanceRecord(proof.sourceName(), proof.sourceUri(), proof.generatedAt(),
                        proof.upstreamRevision(), CHANGED_MAPPING, proof.parserVersion(), proof.schemaVersion(), proof.evidence());
            }
            default -> throw new IllegalArgumentException("未知映射变化：" + change);
        }
        var changed = mappingInput(input, selection, proof, mode, reason);
        return new PlannerRequest(base.snapshot(), base.database(), List.of(changed), base.javaAvailability(), base.policy());
    }

    /** 身份保持固定，只改变请求携带的时间、来源明细、证据与源目录，不触碰真实文件。 */
    static PlannerRequest incidentalMetadata(PlannerRequest base, String date, String marker) {
        var i = base.targetInputs().get(0);
        var mapping = i.mapping();
        var candidate = mapping.resolution().candidate();
        var p = candidate.provenance();
        String sourceUri = "fixture://" + candidate.selection().providerId() + "/" + p.sourceName();
        var proof = new ProvenanceRecord(p.sourceName(), sourceUri, date, p.upstreamRevision(), p.contentSha256(),
                p.parserVersion(), p.schemaVersion(), List.of("/fixture/" + marker + "/local-evidence"));
        var input = mappingInput(i, candidate.selection(), proof, mapping.selectionMode(), mapping.evaluations().get(0).reason());
        var db = base.database();
        var r = db.records().get(0);
        var record = new VersionRecord(r.schema(), r.id(), r.minecraft(), r.loader(), r.loaderVersion(),
                r.toolchainProfile(), r.java(), r.mappingPolicy(), r.backend(), r.status(), List.of(marker), List.of(proof));
        var database = new VersionDatabaseSnapshot(db.schema(), db.snapshotId(), date, marker,
                db.contentSha256(), List.of(record));
        var s = base.snapshot();
        var snapshot = new LoomSnapshot(s.minecraftVersion(), s.loaders(), s.targets(), s.execution(), s.mappings(),
                new SourceModel(List.of("/fixture/" + marker + "/workspace")), s.cache());
        return new PlannerRequest(snapshot, database, List.of(input), base.javaAvailability(), base.policy());
    }

    private static PlannerTargetInput mappingInput(PlannerTargetInput input, MappingSelection selection,
            ProvenanceRecord proof, MappingSelectionMode mode, String reason) {
        var d = input.mapping();
        var c = d.resolution().candidate();
        var candidate = new MappingCandidate(selection, proof.sourceUri(), proof, c.capabilities(),
                c.transformationPath(), c.declaredPriority());
        var e = d.evaluations().get(0);
        var evaluation = new MappingCandidateEvaluation(candidate, e.eligible(), e.score(), e.rejectionCode(),
                e.fieldPath(), reason, e.checksumVerified());
        var decision = new MappingResolutionDecision(d.resolverVersion(), mode, d.scorePolicyId(),
                new MappingResolution(candidate, d.resolution().transformationPath()), d.selectedScore(), List.of(evaluation));
        return new PlannerTargetInput(input.recordId(), decision, input.overlay(), input.backend());
    }
}
