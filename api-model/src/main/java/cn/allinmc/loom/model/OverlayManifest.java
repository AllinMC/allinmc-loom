package cn.allinmc.loom.model;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 稳定 Source Overlay 解析清单。 */
public record OverlayManifest(
        String resolverVersion,
        String targetId,
        String minecraftVersion,
        String versionFamily,
        LoaderId loader,
        List<SourceLayer> layerOrder,
        List<OverlayManifestEntry> selected,
        List<OverlayManifestEntry> shadowed,
        Map<String, ResourceStrategy> resourceStrategies,
        String contentSha256) {
    public OverlayManifest {
        Objects.requireNonNull(resolverVersion, "resolverVersion");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(minecraftVersion, "minecraftVersion");
        Objects.requireNonNull(versionFamily, "versionFamily");
        Objects.requireNonNull(loader, "loader");
        layerOrder = List.copyOf(layerOrder);
        if (!layerOrder.equals(SourceLayer.fixedOrder())) {
            throw new IllegalArgumentException("layerOrder 必须使用固定的 Source Overlay 层顺序");
        }
        selected = List.copyOf(selected);
        shadowed = List.copyOf(shadowed);
        resourceStrategies = Map.copyOf(resourceStrategies);
        Objects.requireNonNull(contentSha256, "contentSha256");
    }
}
