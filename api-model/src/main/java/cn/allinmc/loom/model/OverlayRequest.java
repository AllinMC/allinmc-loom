package cn.allinmc.loom.model;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 一次显式 Source Overlay 解析请求。 */
public record OverlayRequest(
        String targetId,
        String minecraftVersion,
        String versionFamily,
        LoaderId loader,
        List<SourceRoot> roots,
        Map<String, ResourceStrategy> resourceStrategies) {
    public OverlayRequest {
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(minecraftVersion, "minecraftVersion");
        Objects.requireNonNull(versionFamily, "versionFamily");
        Objects.requireNonNull(loader, "loader");
        roots = List.copyOf(roots);
        resourceStrategies = Map.copyOf(resourceStrategies);
    }
}
