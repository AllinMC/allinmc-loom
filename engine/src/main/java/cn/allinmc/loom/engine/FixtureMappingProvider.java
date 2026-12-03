package cn.allinmc.loom.engine;

import cn.allinmc.loom.api.MappingProvider;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingErrorCode;
import cn.allinmc.loom.model.MappingException;
import cn.allinmc.loom.model.MappingRequest;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingSupportResult;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 只使用显式内存候选的离线映射 fixture Provider。 */
public final class FixtureMappingProvider implements MappingProvider {
    private final String providerId;
    private final Set<LoomTarget> supportedTargets;
    private final List<MappingCandidate> candidates;

    public FixtureMappingProvider(Collection<MappingCandidate> candidates) {
        this("test-fixture", null, candidates);
    }

    public FixtureMappingProvider(String providerId, Collection<MappingCandidate> candidates) {
        this(providerId, null, candidates);
    }

    public FixtureMappingProvider(
            String providerId, Set<LoomTarget> supportedTargets, Collection<MappingCandidate> candidates) {
        if (providerId == null || providerId.isBlank()) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "providerId", "字段不能为空");
        }
        this.providerId = providerId;
        this.supportedTargets = supportedTargets == null ? null : Set.copyOf(supportedTargets);
        Objects.requireNonNull(candidates, "candidates");
        for (MappingCandidate candidate : candidates) {
            if (!providerId.equals(candidate.selection().providerId())) {
                throw new MappingException(MappingErrorCode.REQUEST_INVALID, "candidates.selection.providerId", "候选 provider 必须与 fixture provider 一致");
            }
            if (!candidate.sourceUri().startsWith("fixture://")) {
                throw new MappingException(MappingErrorCode.REQUEST_INVALID, "candidates.sourceUri", "fixture 来源必须使用稳定逻辑 URI");
            }
            if (!candidate.provenance().sourceUri().startsWith("fixture://")) {
                throw new MappingException(MappingErrorCode.REQUEST_INVALID, "candidates.provenance.sourceUri", "fixture provenance 必须使用稳定逻辑 URI");
            }
        }
        this.candidates = candidates.stream().sorted(candidateComparator()).toList();
    }

    @Override
    public String id() {
        return providerId;
    }

    @Override
    public MappingSupportResult supports(MappingRequest request) {
        validateRequest(request);
        if (supportedTargets != null && !supportedTargets.contains(request.target())) {
            return unsupported("目标不在 fixture Provider 的支持范围内", List.of());
        }
        if (!request.allowedProviderIds().isEmpty() && !request.allowedProviderIds().contains(providerId)) {
            return unsupported("允许的 provider 列表不包含当前 provider", List.of());
        }
        if (request.lockedSelection() != null && !providerId.equals(request.lockedSelection().providerId())) {
            return unsupported("锁定选择的 provider 与当前 provider 不匹配", List.of());
        }

        List<MappingCandidate> namespaceMatches = candidates.stream()
                .filter(candidate -> matchesNamespace(candidate, request))
                .toList();
        if (namespaceMatches.isEmpty()) {
            return unsupported("没有匹配请求命名空间的 fixture 候选", List.of());
        }

        if (request.lockedSelection() != null
                && namespaceMatches.stream().noneMatch(candidate -> matchesSelection(candidate, request.lockedSelection()))) {
            return unsupported("锁定选择与 fixture 候选不匹配", List.of());
        }

        List<MappingCandidate> selectionMatches = namespaceMatches.stream()
                .filter(candidate -> request.lockedSelection() == null
                        || matchesSelection(candidate, request.lockedSelection()))
                .toList();
        if (selectionMatches.isEmpty()) {
            return unsupported("锁定选择与 fixture 候选不匹配", List.of());
        }

        List<String> missing = missingCapabilities(selectionMatches, request.requiredCapabilities());
        List<MappingCandidate> matches = selectionMatches.stream()
                .filter(candidate -> candidate.capabilities().containsAll(request.requiredCapabilities()))
                .toList();
        if (matches.isEmpty()) {
            return unsupported("fixture 候选缺少请求能力", missing.isEmpty() ? request.requiredCapabilities() : missing);
        }
        if (matches.size() > 1) {
            return unsupported("存在多个匹配的 fixture 候选，需由上层解析器选择", List.of());
        }
        return new MappingSupportResult(true, "fixture Provider 支持当前请求", List.of());
    }

    @Override
    public MappingResolution resolve(MappingRequest request) {
        validateRequest(request);
        MappingSupportResult support = supports(request);
        List<MappingCandidate> matches = matchingCandidates(request);
        if (matches.isEmpty()) {
            if (!requestLevelSupported(request)) {
                throw new MappingException(MappingErrorCode.NOT_SUPPORTED, fieldPath(support, request), support.reason());
            }
            if (!hasNamespaceMatch(request)) {
                throw new MappingException(MappingErrorCode.NOT_FOUND, "candidates", "没有可返回的 fixture 候选");
            }
            if (request.lockedSelection() != null && matchesLockedSelection(request).isEmpty()) {
                throw new MappingException(MappingErrorCode.NOT_SUPPORTED, "lockedSelection", support.reason());
            }
            throw new MappingException(MappingErrorCode.NOT_SUPPORTED, fieldPath(support, request), support.reason());
        }
        if (!support.supported()) {
            throw new MappingException(MappingErrorCode.NOT_SUPPORTED, fieldPath(support, request), support.reason());
        }
        MappingCandidate candidate = matches.iterator().next();
        return new MappingResolution(candidate, candidate.transformationPath());
    }

    private static void validateRequest(MappingRequest request) {
        if (request == null) {
            throw new MappingException(MappingErrorCode.REQUEST_INVALID, "request", "请求不能为空");
        }
    }

    private static MappingSupportResult unsupported(String reason, List<String> missingCapabilities) {
        return new MappingSupportResult(false, reason, missingCapabilities);
    }

    private static boolean matchesNamespace(MappingCandidate candidate, MappingRequest request) {
        MappingSelection selection = candidate.selection();
        return selection.sourceNamespace().equals(request.sourceNamespace())
                && selection.targetNamespace().equals(request.targetNamespace());
    }

    private boolean matchesSelection(MappingCandidate candidate, MappingSelection selection) {
        return candidate.selection().equals(selection);
    }

    private boolean requestLevelSupported(MappingRequest request) {
        return (supportedTargets == null || supportedTargets.contains(request.target()))
                && (request.allowedProviderIds().isEmpty() || request.allowedProviderIds().contains(providerId))
                && (request.lockedSelection() == null || providerId.equals(request.lockedSelection().providerId()));
    }

    private boolean hasNamespaceMatch(MappingRequest request) {
        return candidates.stream().anyMatch(candidate -> matchesNamespace(candidate, request));
    }

    private List<MappingCandidate> matchesLockedSelection(MappingRequest request) {
        return candidates.stream()
                .filter(candidate -> matchesNamespace(candidate, request))
                .filter(candidate -> matchesSelection(candidate, request.lockedSelection()))
                .toList();
    }

    private List<MappingCandidate> matchingCandidates(MappingRequest request) {
        return candidates.stream()
                .filter(candidate -> matchesNamespace(candidate, request))
                .filter(candidate -> request.lockedSelection() == null
                        || matchesSelection(candidate, request.lockedSelection()))
                .filter(candidate -> candidate.capabilities().containsAll(request.requiredCapabilities()))
                .toList();
    }

    private static List<String> missingCapabilities(
            List<MappingCandidate> candidates, List<String> requiredCapabilities) {
        return requiredCapabilities.stream()
                .filter(required -> candidates.stream().noneMatch(candidate -> candidate.capabilities().contains(required)))
                .sorted()
                .toList();
    }

    private static Comparator<MappingCandidate> candidateComparator() {
        return Comparator.comparing((MappingCandidate candidate) -> candidate.selection().providerId())
                .thenComparing(candidate -> candidate.selection().mappingVersion())
                .thenComparing(candidate -> candidate.selection().sourceNamespace())
                .thenComparing(candidate -> candidate.selection().targetNamespace())
                .thenComparing(candidate -> candidate.selection().contentSha256())
                .thenComparing(MappingCandidate::sourceUri)
                .thenComparing(candidate -> String.join("\u0000", candidate.capabilities()))
                .thenComparing(candidate -> String.join("\u0000", candidate.transformationPath().stream()
                        .map(step -> step.stepId() + "=" + step.fromNamespace() + "=" + step.toNamespace()
                                + "=" + step.toolId() + "=" + step.toolVersion())
                        .toList()))
                .thenComparing(candidate -> candidate.provenance().sourceName())
                .thenComparing(candidate -> candidate.provenance().sourceUri())
                .thenComparing(candidate -> candidate.provenance().generatedAt())
                .thenComparing(candidate -> candidate.provenance().upstreamRevision())
                .thenComparing(candidate -> candidate.provenance().contentSha256())
                .thenComparing(candidate -> candidate.provenance().parserVersion())
                .thenComparingInt(candidate -> candidate.provenance().schemaVersion())
                .thenComparing(candidate -> String.join("\u0000", candidate.provenance().evidence()))
                .thenComparingInt(MappingCandidate::declaredPriority);
    }

    private static String fieldPath(MappingSupportResult support, MappingRequest request) {
        if (request.lockedSelection() != null && support.reason().contains("锁定")) {
            return "lockedSelection";
        }
        return "request";
    }
}
