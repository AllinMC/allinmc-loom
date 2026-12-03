package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingCandidateEvaluation;
import cn.allinmc.loom.model.MappingErrorCode;
import cn.allinmc.loom.model.MappingException;
import cn.allinmc.loom.model.MappingRequest;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingResolutionDecision;
import cn.allinmc.loom.model.MappingScore;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingSelectionMode;
import cn.allinmc.loom.model.MappingTransformationStep;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 对离线候选执行确定性过滤、校验和选择。 */
public final class MappingResolver {
    public static final String RESOLVER_VERSION = "mapping-resolver-v1";
    public static final String LOCKED_POLICY = "locked-exact-v1";

    public MappingResolutionDecision resolve(
            MappingRequest request, Collection<MappingCandidate> candidates, MappingContentSource contentSource) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(contentSource, "contentSource");
        MappingSelection lock = request.lockedSelection();
        List<MappingCandidate> ordered = candidates.stream().sorted(MappingDecisionKeys.order()).toList();
        if (lock != null) {
            checkLockedMatches(ordered, lock);
        } else if (ordered.isEmpty()) {
            throw new MappingException(MappingErrorCode.NO_PATH, "candidates", "没有可用映射候选");
        }

        List<MappingCandidateEvaluation> evaluations = new ArrayList<>();
        List<MappingCandidateEvaluation> eligible = new ArrayList<>();
        MappingCandidateEvaluation firstValidationFailure = null;
        for (MappingCandidate candidate : ordered) {
            MappingScore score = new MappingScore(MappingScore.DECLARED_PRIORITY_V1, candidate.declaredPriority());
            if (lock != null && !matchesLockedSelection(candidate, lock)) {
                evaluations.add(rejected(candidate, score, MappingErrorCode.LOCK_MISMATCH, "lockedSelection", "候选未命中锁定五字段"));
                continue;
            }
            MappingCandidateEvaluation result = evaluate(request, candidate, score, contentSource);
            evaluations.add(result);
            if (result.eligible()) {
                eligible.add(result);
            } else if (lock != null) {
                throw failure(result);
            } else if (firstValidationFailure == null && result.rejectionCode() != MappingErrorCode.NO_PATH) {
                firstValidationFailure = result;
            }
        }

        if (lock != null) {
            return decision(MappingSelectionMode.LOCKED, LOCKED_POLICY, eligible.get(0).candidate(), 0, evaluations);
        }
        if (eligible.isEmpty()) {
            if (firstValidationFailure != null) {
                throw failure(firstValidationFailure);
            }
            throw new MappingException(MappingErrorCode.NO_PATH, "candidates", "过滤和校验后没有可用映射候选");
        }

        int highest = eligible.stream().mapToInt(value -> value.score().declaredPriority()).max().orElseThrow();
        List<MappingCandidateEvaluation> highestCandidates = eligible.stream()
                .filter(value -> value.score().declaredPriority() == highest)
                .toList();
        boolean sameIdentity = highestCandidates.stream()
                .map(value -> MappingDecisionKeys.identity(value.candidate()))
                .distinct()
                .count() == 1;
        if (!sameIdentity) {
            throw new MappingException(MappingErrorCode.AMBIGUOUS, "candidates", "最高分映射候选存在不同身份的并列项");
        }
        return decision(MappingSelectionMode.AUTO, MappingScore.DECLARED_PRIORITY_V1,
                highestCandidates.get(0).candidate(), highest, evaluations);
    }

    private static void checkLockedMatches(List<MappingCandidate> candidates, MappingSelection lock) {
        List<MappingCandidate> exact = candidates.stream().filter(value -> matchesLockedSelection(value, lock)).toList();
        if (exact.isEmpty()) {
            throw new MappingException(MappingErrorCode.LOCK_MISMATCH, "lockedSelection", "没有候选精确匹配锁定五字段");
        }
        if (exact.stream().map(MappingDecisionKeys::sourceIdentity).distinct().limit(2).count() > 1) {
            throw new MappingException(MappingErrorCode.LOCK_DUPLICATE, "lockedSelection", "锁定身份对应多个不同来源候选");
        }
        if (exact.stream().map(MappingDecisionKeys::identity).distinct().limit(2).count() > 1) {
            throw new MappingException(MappingErrorCode.LOCK_DUPLICATE, "lockedSelection", "锁定身份对应不同转换路径或能力");
        }
    }

    private static MappingResolutionDecision decision(MappingSelectionMode mode, String policy, MappingCandidate selected,
            int score, List<MappingCandidateEvaluation> evaluations) {
        return new MappingResolutionDecision(RESOLVER_VERSION, mode, policy,
                new MappingResolution(selected, selected.transformationPath()), score, evaluations);
    }

    private static MappingCandidateEvaluation evaluate(
            MappingRequest request, MappingCandidate candidate, MappingScore score, MappingContentSource contentSource) {
        MappingSelection selection = candidate.selection();
        if (!validSha256(candidate.selection().contentSha256())) {
            return rejected(candidate, score, MappingErrorCode.CHECKSUM_INVALID, "candidate.selection.contentSha256", "候选摘要格式非法");
        }
        if (!validSha256(candidate.provenance().contentSha256())) {
            return rejected(candidate, score, MappingErrorCode.CHECKSUM_INVALID, "candidate.provenance.contentSha256", "来源摘要格式非法");
        }
        String provenanceError = validateProvenance(candidate);
        if (provenanceError != null) {
            MappingErrorCode code = "candidate.provenance.contentSha256".equals(provenanceError)
                    && candidate.provenance().evidence().contains("maven-sidecar")
                    ? MappingErrorCode.CHECKSUM_MISMATCH : MappingErrorCode.PROVENANCE_INVALID;
            return rejected(candidate, score, code, provenanceError, "候选来源或摘要绑定非法");
        }
        if ("latest".equalsIgnoreCase(selection.mappingVersion())) {
            return rejected(candidate, score, MappingErrorCode.NO_PATH, "candidate.mappingVersion", "候选版本不能使用不稳定的 latest");
        }
        if (!request.allowedProviderIds().isEmpty() && !request.allowedProviderIds().contains(selection.providerId())) {
            return rejected(candidate, score, MappingErrorCode.NO_PATH, "request.allowedProviderIds", "候选 provider 不在允许列表内");
        }
        if (!selection.sourceNamespace().equals(request.sourceNamespace())) {
            return rejected(candidate, score, MappingErrorCode.NO_PATH, "request.sourceNamespace", "候选源命名空间不匹配");
        }
        if (!selection.targetNamespace().equals(request.targetNamespace())) {
            return rejected(candidate, score, MappingErrorCode.NO_PATH, "request.targetNamespace", "候选目标命名空间不匹配");
        }
        if (!candidate.capabilities().containsAll(request.requiredCapabilities())) {
            return rejected(candidate, score, MappingErrorCode.NO_PATH, "candidate.capabilities", "候选缺少请求能力");
        }
        String pathError = validatePath(request, candidate);
        if (pathError != null) {
            return rejected(candidate, score, MappingErrorCode.CANDIDATE_INVALID, pathError, "转换路径不连续");
        }
        byte[] bytes = contentSource.content(candidate);
        if (bytes == null) {
            return rejected(candidate, score, MappingErrorCode.CHECKSUM_UNVERIFIED, "candidate.content", "缺少可验证的 fixture 字节");
        }
        String actual = ChecksumVerifier.sha256(bytes);
        if (!actual.equalsIgnoreCase(selection.contentSha256())) {
            return rejected(candidate, score, MappingErrorCode.CHECKSUM_MISMATCH, "candidate.content", "实际字节摘要与声明不一致");
        }
        if (candidate.capabilities().contains("tiny-v2") && !matchesTinyNamespaceHeader(
                bytes, request.sourceNamespace(), request.targetNamespace())) {
            return rejected(candidate, score, MappingErrorCode.CANDIDATE_INVALID,
                    "candidate.namespaceHeader", "实际 Tiny/Tiny v2 header 与请求命名空间不匹配或格式非法");
        }
        return new MappingCandidateEvaluation(candidate, true, score, null, null, "候选通过全部过滤和校验", true);
    }

    private static boolean matchesTinyNamespaceHeader(byte[] bytes, String sourceNamespace, String targetNamespace) {
        String header = firstLine(bytes);
        if (header == null) {
            return false;
        }
        String[] fields = header.split("\\t", -1);
        int namespaceStart;
        if (fields.length >= 5 && "tiny".equals(fields[0]) && "2".equals(fields[1]) && "0".equals(fields[2])) {
            namespaceStart = 3;
        } else if (fields.length >= 3 && "v1".equals(fields[0])) {
            namespaceStart = 1;
        } else {
            return false;
        }
        if (fields.length - namespaceStart < 2) {
            return false;
        }
        Set<String> namespaces = new HashSet<>();
        for (int index = namespaceStart; index < fields.length; index++) {
            String namespace = fields[index];
            if (!namespace.matches("[A-Za-z0-9][A-Za-z0-9._-]*") || !namespaces.add(namespace)) {
                return false;
            }
        }
        return sourceNamespace.equals(fields[namespaceStart]) && targetNamespace.equals(fields[namespaceStart + 1]);
    }

    private static String firstLine(byte[] bytes) {
        try {
            CharBuffer text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes));
            String value = text.toString();
            int lineEnd = value.indexOf('\n');
            String line = lineEnd < 0 ? value : value.substring(0, lineEnd);
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            return line.isBlank() || line.indexOf('\0') >= 0 ? null : line;
        } catch (CharacterCodingException exception) {
            return null;
        }
    }

    private static MappingCandidateEvaluation rejected(
            MappingCandidate candidate, MappingScore score, MappingErrorCode code, String fieldPath, String reason) {
        return new MappingCandidateEvaluation(candidate, false, score, code, fieldPath, reason, false);
    }

    private static MappingException failure(MappingCandidateEvaluation rejected) {
        return new MappingException(rejected.rejectionCode(), rejected.fieldPath(), rejected.reason());
    }

    private static String validateProvenance(MappingCandidate candidate) {
        if (!candidate.sourceUri().equals(candidate.provenance().sourceUri())) {
            return "candidate.provenance.sourceUri";
        }
        if (!MappingDecisionKeys.validSource(candidate)) {
            return "candidate.sourceUri";
        }
        if (!candidate.selection().contentSha256().equalsIgnoreCase(candidate.provenance().contentSha256())) {
            return "candidate.provenance.contentSha256";
        }
        return null;
    }

    private static String validatePath(MappingRequest request, MappingCandidate candidate) {
        List<MappingTransformationStep> path = candidate.transformationPath();
        if (request.sourceNamespace().equals(request.targetNamespace())) {
            return path.isEmpty() ? null : "candidate.transformationPath";
        }
        if (path.isEmpty()) {
            return "candidate.transformationPath";
        }
        String current = request.sourceNamespace();
        for (MappingTransformationStep step : path) {
            if (!current.equals(step.fromNamespace())) {
                return "candidate.transformationPath.fromNamespace";
            }
            current = step.toNamespace();
        }
        return request.targetNamespace().equals(current) ? null : "candidate.transformationPath.toNamespace";
    }

    private static boolean validSha256(String value) {
        return value != null && value.matches("[0-9a-fA-F]{64}");
    }

    private static boolean matchesLockedSelection(MappingCandidate candidate, MappingSelection locked) {
        MappingSelection selection = candidate.selection();
        return selection.providerId().equals(locked.providerId())
                && selection.mappingVersion().equals(locked.mappingVersion())
                && selection.sourceNamespace().equals(locked.sourceNamespace())
                && selection.targetNamespace().equals(locked.targetNamespace())
                && selection.contentSha256().equalsIgnoreCase(locked.contentSha256());
    }
}
