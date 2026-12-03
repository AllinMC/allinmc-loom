package cn.allinmc.loom.engine.internal.overlay;

import cn.allinmc.loom.engine.ChecksumVerifier;
import cn.allinmc.loom.model.OverlayCandidate;
import cn.allinmc.loom.model.OverlayErrorCode;
import cn.allinmc.loom.model.OverlayException;
import cn.allinmc.loom.model.OverlayManifest;
import cn.allinmc.loom.model.OverlayManifestEntry;
import cn.allinmc.loom.model.OverlayRequest;
import cn.allinmc.loom.model.ResourceStrategy;
import cn.allinmc.loom.model.SourceLayer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 对已读取的候选执行覆盖与冲突规则，并投影同一次选择的清单。 */
public final class OverlaySelection {
    private static final String RESOLVER_VERSION = "phase-3.2";
    private static final Set<String> METADATA_NAMES = Set.of(
            "fabric.mod.json", "mods.toml", "neoforge.mods.toml", "pack.mcmeta");

    private OverlaySelection() {
    }

    public record Result(OverlayManifest manifest, List<OverlayCandidate> candidates) {
    }

    public static Result select(OverlayRequest request, Map<String, List<OverlayCandidate>> grouped) {
        List<OverlayCandidate> selected = new ArrayList<>();
        List<OverlayCandidate> shadowed = new ArrayList<>();
        for (Map.Entry<String, List<OverlayCandidate>> entry : grouped.entrySet()) {
            List<OverlayCandidate> candidates = entry.getValue().stream()
                    .sorted(Comparator.comparingInt((OverlayCandidate item) -> item.layer().priority()).reversed()
                            .thenComparing(OverlayCandidate::rootIdentity)
                            .thenComparing(item -> item.file().toString()))
                    .toList();
            Set<SourceLayer> layers = candidates.stream().map(OverlayCandidate::layer).collect(Collectors.toSet());
            if (layers.size() != candidates.size()) {
                OverlayCandidate duplicate = candidates.get(0);
                OverlayCandidate other = candidates.stream()
                        .filter(item -> item.layer() == duplicate.layer() && item != duplicate)
                        .findFirst()
                        .orElse(duplicate);
                throw new OverlayException(
                        OverlayErrorCode.DUPLICATE,
                        duplicate.layer(),
                        duplicate.rootIdentity(),
                        duplicate.logicalPath(),
                        duplicate.logicalPath(),
                        "同一层出现重复逻辑路径，冲突根为 " + other.rootIdentity());
            }
            if (isMetadata(entry.getKey())
                    && candidates.size() > 1
                    && request.resourceStrategies().getOrDefault("metadata", ResourceStrategy.SELECT_HIGHEST)
                            == ResourceStrategy.ERROR_ON_METADATA_COLLISION) {
                OverlayCandidate candidate = candidates.get(0);
                throw new OverlayException(
                        OverlayErrorCode.METADATA_COLLISION,
                        candidate.layer(),
                        candidate.rootIdentity(),
                        candidate.logicalPath(),
                        "resourceStrategies.metadata",
                        "已知元数据文件存在多个候选，禁止隐式合并，候选数为 " + candidates.size());
            }
            selected.add(candidates.get(0));
            shadowed.addAll(candidates.subList(1, candidates.size()));
        }

        validateFqcnCandidates(selected);
        Comparator<OverlayCandidate> candidateOrder = Comparator.comparing(OverlayCandidate::logicalPath)
                .thenComparing(item -> item.layer().priority())
                .thenComparing(OverlayCandidate::rootIdentity);
        selected.sort(candidateOrder);
        shadowed.sort(candidateOrder);
        List<OverlayManifestEntry> selectedEntries = selected.stream().map(OverlaySelection::entry).toList();
        List<OverlayManifestEntry> shadowedEntries = shadowed.stream().map(OverlaySelection::entry).toList();
        OverlayManifest draft = new OverlayManifest(
                RESOLVER_VERSION,
                request.targetId(),
                request.minecraftVersion(),
                request.versionFamily(),
                request.loader(),
                SourceLayer.fixedOrder(),
                selectedEntries,
                shadowedEntries,
                request.resourceStrategies(),
                "");
        String digest = ChecksumVerifier.sha256(OverlayManifestJson.canonicalBytes(draft));
        OverlayManifest manifest = new OverlayManifest(
                draft.resolverVersion(),
                draft.targetId(),
                draft.minecraftVersion(),
                draft.versionFamily(),
                draft.loader(),
                draft.layerOrder(),
                draft.selected(),
                draft.shadowed(),
                draft.resourceStrategies(),
                digest);
        return new Result(manifest, selected);
    }

    public static void validateFqcnCandidates(List<OverlayCandidate> candidates) {
        Map<String, OverlayCandidate> fqcn = new HashMap<>();
        for (OverlayCandidate candidate : candidates) {
            if (candidate.fqcn() == null) {
                continue;
            }
            OverlayCandidate previous = fqcn.putIfAbsent(candidate.fqcn(), candidate);
            if (previous != null && !previous.logicalPath().equals(candidate.logicalPath())) {
                throw new OverlayException(
                        OverlayErrorCode.FQCN_COLLISION,
                        candidate.layer(),
                        candidate.rootIdentity(),
                        candidate.logicalPath(),
                        candidate.fqcn(),
                        "不同逻辑路径产生相同 FQCN：" + previous.logicalPath() + " 与 " + candidate.logicalPath());
            }
        }
    }

    private static boolean isMetadata(String logicalPath) {
        int slash = logicalPath.lastIndexOf('/');
        return METADATA_NAMES.contains(slash < 0 ? logicalPath : logicalPath.substring(slash + 1));
    }

    private static OverlayManifestEntry entry(OverlayCandidate candidate) {
        return new OverlayManifestEntry(
                candidate.logicalPath(), candidate.layer(), candidate.rootIdentity(), candidate.sha256(),
                candidate.fileType(), candidate.fqcn());
    }
}
