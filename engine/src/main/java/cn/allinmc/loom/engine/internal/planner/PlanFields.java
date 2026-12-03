package cn.allinmc.loom.engine.internal.planner;

import cn.allinmc.loom.engine.MappingResolutionDecisionSerializer;
import cn.allinmc.loom.engine.internal.digest.Sha256;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.JavaAvailability;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.PlannerMappingIdentity;
import cn.allinmc.loom.model.ResolvedTarget;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 构建计划使用的具名字段；节点、解析行和排除行共用同一目标元组。 */
public final class PlanFields {
    private static final Comparator<String> TEXT_ORDER = Comparator.nullsFirst(Comparator.naturalOrder());
    private static final Comparator<PlannerMappingIdentity> MAPPING_ORDER = Comparator
            .comparing(PlannerMappingIdentity::providerId, TEXT_ORDER)
            .thenComparing(PlannerMappingIdentity::mappingVersion, TEXT_ORDER)
            .thenComparing(PlannerMappingIdentity::sourceNamespace, TEXT_ORDER)
            .thenComparing(PlannerMappingIdentity::targetNamespace, TEXT_ORDER)
            .thenComparing(identity -> digestText(identity.contentSha256()), TEXT_ORDER);
    private static final Comparator<BuildNode.Target> TARGET_ORDER = Comparator
            .comparing(BuildNode.Target::recordId, TEXT_ORDER)
            .thenComparing(BuildNode.Target::minecraftVersion, TEXT_ORDER)
            .thenComparing(target -> target.loaderId().value(), TEXT_ORDER)
            .thenComparing(BuildNode.Target::loaderVersion, TEXT_ORDER)
            .thenComparing(BuildNode.Target::backendId, TEXT_ORDER)
            .thenComparing(BuildNode.Target::backendProfileVersion, TEXT_ORDER)
            .thenComparing(BuildNode.Target::mappingIdentity, MAPPING_ORDER);

    private PlanFields() {
    }

    public static Comparator<BuildNode.Target> targetOrder() {
        return TARGET_ORDER;
    }

    public static Map<String, Object> database(BuildNode.Database database) {
        return Map.of("schema", database.schema(), "snapshotId", database.snapshotId(),
                "contentSha256", digestText(database.contentSha256()));
    }

    public static Map<String, Object> target(BuildNode.Target target) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("recordId", target.recordId());
        fields.put("minecraftVersion", target.minecraftVersion());
        fields.put("loaderId", target.loaderId().value());
        fields.put("loaderVersion", target.loaderVersion());
        fields.put("backendId", target.backendId());
        fields.put("backendProfileVersion", target.backendProfileVersion());
        var identity = target.mappingIdentity();
        fields.put("mappingIdentity", Map.of(
                "providerId", identity.providerId(), "mappingVersion", identity.mappingVersion(),
                "sourceNamespace", identity.sourceNamespace(), "targetNamespace", identity.targetNamespace(),
                "contentSha256", digestText(identity.contentSha256())));
        return fields;
    }

    /** 从固定字段还原目标元组，供受检计划和 Worker 标量参数共用。 */
    public static BuildNode.Target readTarget(JsonNode row) {
        var mapping = row.path("mappingIdentity");
        if (!row.isObject() || row.size() != 7 || !mapping.isObject() || mapping.size() != 5) {
            throw new IllegalArgumentException("目标元组必须包含全部已知字段");
        }
        var digest = text(mapping, "contentSha256");
        if (!Sha256.isLowerHex(digest)) {
            throw new IllegalArgumentException("目标映射摘要须为小写 SHA-256");
        }
        return new BuildNode.Target(text(row, "recordId"), text(row, "minecraftVersion"),
                LoaderId.tryParse(text(row, "loaderId")).orElseThrow(IllegalArgumentException::new),
                text(row, "loaderVersion"), nullableText(row, "backendId"), nullableText(row, "backendProfileVersion"),
                new PlannerMappingIdentity(text(mapping, "providerId"), text(mapping, "mappingVersion"),
                        text(mapping, "sourceNamespace"), text(mapping, "targetNamespace"), digest));
    }

    private static String text(JsonNode row, String name) {
        var value = row.path(name).textValue();
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("目标的 " + name + " 必须为非空字符串");
        }
        return value;
    }

    private static String nullableText(JsonNode row, String name) {
        return row.path(name).isNull() ? null : text(row, name);
    }

    public static Map<String, Object> resolved(ResolvedTarget resolved) {
        var fields = new LinkedHashMap<String, Object>();
        var record = resolved.versionRecord();
        fields.put("target", target(DagFragments.targetOf(resolved)));
        fields.put("status", record.status().value());
        fields.put("toolchainProfile", record.toolchainProfile());
        var backend = resolved.backend();
        fields.put("backend", backend == null ? null : Map.of("backendId", backend.backendId(),
                "profileVersion", backend.profileVersion(), "remapRequired", backend.remapRequired()));
        fields.put("java", javaFields(record.java(), resolved.javaAvailability()));
        var decision = resolved.mapping();
        fields.put("mapping", Map.of(
                "resolverVersion", decision.resolverVersion(), "selectionMode", decision.selectionMode().name(),
                "scorePolicyId", decision.scorePolicyId(), "selectedScore", decision.selectedScore(),
                "decisionSha256", MappingResolutionDecisionSerializer.canonicalSha256(decision)));
        fields.put("overlaySha256", digestText(resolved.overlay().contentSha256()));
        return fields;
    }

    private static String digestText(String digest) {
        return digest.toLowerCase(Locale.ROOT);
    }
    private static Map<String, Object> javaFields(JavaRoleRequirements required, JavaAvailability available) {
        return Map.of("host", Map.of("required", required.hostMin(), "available", available.hostJava()),
                "compiler", candidateRole(required.compiler(), available.compilerJavas()),
                "worker", candidateRole(required.worker(), available.workerJavas()),
                "runtime", candidateRole(required.runtime(), available.runtimeJavas()));
    }

    /** 要求可以未指定；候选是数值升序数组，不是已选中的版本。 */
    private static Map<String, Object> candidateRole(Integer required, Set<Integer> available) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("required", required);
        fields.put("available", available.stream().sorted().toList());
        return fields;
    }
}
