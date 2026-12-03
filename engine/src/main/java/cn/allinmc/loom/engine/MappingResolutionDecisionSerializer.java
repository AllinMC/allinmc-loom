package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingCandidateEvaluation;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingResolutionDecision;
import cn.allinmc.loom.model.MappingSelection;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 生成独立于时间、路径和工作区的映射决策规范字节。 */
public final class MappingResolutionDecisionSerializer {
    private MappingResolutionDecisionSerializer() {
        // 仅提供无状态序列化方法。
    }

    public static byte[] canonicalBytes(MappingResolutionDecision decision) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resolverVersion", decision.resolverVersion());
        result.put("selectionMode", decision.selectionMode().name());
        result.put("scorePolicyId", decision.scorePolicyId());
        result.put("selectedScore", decision.selectedScore());
        result.put("resolution", decision.resolution() == null ? null : resolution(decision.resolution()));
        result.put("evaluations", decision.evaluations().stream()
                .map(MappingResolutionDecisionSerializer::evaluation)
                .sorted(Comparator.comparing(EvaluationRow::identity)
                        .thenComparingInt(EvaluationRow::priority)
                        .thenComparing(row -> MappingDecisionKeys.json(row.fields())))
                .map(EvaluationRow::fields)
                .toList());
        return MappingDecisionKeys.json(result).getBytes(StandardCharsets.UTF_8);
    }

    public static String canonicalSha256(MappingResolutionDecision decision) {
        return ChecksumVerifier.sha256(canonicalBytes(decision));
    }

    private static EvaluationRow evaluation(MappingCandidateEvaluation evaluation) {
        MappingCandidate candidate = evaluation.candidate();
        boolean full = evaluation.eligible() && MappingDecisionKeys.validSource(candidate);
        Map<String, Object> fields = full ? MappingDecisionKeys.identityFields(candidate) : rejectedFields(candidate);
        // 排序也只使用可输出的字段，隐藏的本机路径不能间接改变其他记录的顺序。
        String identity = MappingDecisionKeys.json(fields);
        fields.put("declaredPriority", candidate.declaredPriority());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("candidate", fields);
        result.put("eligible", evaluation.eligible());
        Map<String, Object> score = new LinkedHashMap<>();
        score.put("policyId", evaluation.score().policyId());
        score.put("declaredPriority", evaluation.score().declaredPriority());
        result.put("score", score);
        result.put("rejectionCode", evaluation.rejectionCode() == null ? null : evaluation.rejectionCode().value());
        String path = evaluation.fieldPath();
        result.put("fieldPath", path == null || MappingDecisionKeys.logicalId(path) ? path : null);
        String reason = evaluation.reason();
        result.put("reason", !full && (reason.contains("/") || reason.contains("\\")) ? "候选未通过校验" : reason);
        result.put("checksumVerified", evaluation.checksumVerified());
        return new EvaluationRow(identity, candidate.declaredPriority(), result);
    }

    private static Map<String, Object> rejectedFields(MappingCandidate candidate) {
        // 失败项不复制未经验证的自由文本（证据、工具、转换步骤等），只投影可移植的选择字段。
        MappingSelection selection = candidate.selection();
        Map<String, Object> result = new LinkedHashMap<>();
        putId(result, "providerId", selection.providerId());
        putId(result, "mappingVersion", selection.mappingVersion());
        putId(result, "sourceNamespace", selection.sourceNamespace());
        putId(result, "targetNamespace", selection.targetNamespace());
        if (selection.contentSha256().matches("[0-9a-fA-F]{64}")) {
            result.put("contentSha256", selection.contentSha256().toLowerCase(Locale.ROOT));
        }
        if (MappingDecisionKeys.validSource(candidate)) {
            result.put("sourceUri", candidate.sourceUri());
        }
        return result;
    }

    private static void putId(Map<String, Object> fields, String key, String value) {
        if (MappingDecisionKeys.logicalId(value)) {
            fields.put(key, value);
        }
    }

    private static Map<String, Object> resolution(MappingResolution resolution) {
        Map<String, Object> result = new LinkedHashMap<>();
        MappingCandidate candidate = resolution.candidate();
        boolean valid = MappingDecisionKeys.validSource(candidate);
        Map<String, Object> fields = valid ? MappingDecisionKeys.identityFields(candidate) : rejectedFields(candidate);
        fields.put("declaredPriority", candidate.declaredPriority());
        result.put("candidate", fields);
        result.put("transformationPath", valid
                ? resolution.transformationPath().stream().map(MappingDecisionKeys::step).toList() : List.of());
        return result;
    }

    private record EvaluationRow(String identity, int priority, Map<String, Object> fields) {}
}
