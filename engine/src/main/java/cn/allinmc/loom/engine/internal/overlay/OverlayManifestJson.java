package cn.allinmc.loom.engine.internal.overlay;

import cn.allinmc.loom.model.OverlayManifest;
import cn.allinmc.loom.model.OverlayManifestEntry;
import cn.allinmc.loom.model.SourceLayer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 将清单投影为不含机器路径和随机工作区 ID 的稳定 JSON。 */
public final class OverlayManifestJson {
    private OverlayManifestJson() {
    }

    public static byte[] canonicalBytes(OverlayManifest manifest) {
        try {
            return mapper().writeValueAsBytes(toMap(manifest, false));
        } catch (IOException exception) {
            throw new IllegalStateException("无法序列化 Source Overlay manifest", exception);
        }
    }

    public static void write(Path output, OverlayManifest manifest) throws IOException {
        Files.createDirectories(output.toAbsolutePath().getParent());
        mapper().writerWithDefaultPrettyPrinter().writeValue(output.toFile(), toMap(manifest, true));
    }

    private static ObjectMapper mapper() {
        return new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    private static Map<String, Object> toMap(OverlayManifest manifest, boolean includeDigest) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resolverVersion", manifest.resolverVersion());
        result.put("targetId", manifest.targetId());
        result.put("minecraftVersion", manifest.minecraftVersion());
        result.put("versionFamily", manifest.versionFamily());
        result.put("loader", manifest.loader().value());
        result.put("layerOrder", manifest.layerOrder().stream().map(SourceLayer::value).toList());
        result.put("resourceStrategies", manifest.resourceStrategies());
        result.put("selected", entries(manifest.selected()));
        result.put("shadowed", entries(manifest.shadowed()));
        if (includeDigest) {
            result.put("contentSha256", manifest.contentSha256());
        }
        return result;
    }

    private static List<Map<String, Object>> entries(List<OverlayManifestEntry> entries) {
        return entries.stream().map(entry -> {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("logicalPath", entry.logicalPath());
            result.put("layer", entry.layer().value());
            result.put("rootIdentity", entry.rootIdentity());
            result.put("sha256", entry.sha256());
            result.put("fileType", entry.fileType());
            if (entry.fqcn() != null) {
                result.put("fqcn", entry.fqcn());
            }
            return result;
        }).toList();
    }
}
