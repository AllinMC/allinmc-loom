package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** 外部工具的可审计纯值身份。 */
public record ToolIdentity(String id, String version, Map<String, String> options) {
    public ToolIdentity(String id, String version) {
        this(id, version, Map.of());
    }

    public ToolIdentity {
        id = FabricModelSupport.required(id, "id");
        version = FabricModelSupport.required(version, "version");
        if (options == null || options.entrySet().stream().anyMatch(entry -> entry.getKey() == null
                || entry.getKey().isBlank() || entry.getValue() == null)) {
            throw new IllegalArgumentException("options 必须只包含非空键和非空值");
        }
        options = Collections.unmodifiableMap(new TreeMap<>(options));
    }

    public String canonicalProjection() {
        return "id=" + id + ",version=" + version + ",options=" + options;
    }
}
