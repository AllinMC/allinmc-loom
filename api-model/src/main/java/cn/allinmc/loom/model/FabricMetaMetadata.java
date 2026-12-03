package cn.allinmc.loom.model;

/** Fabric Meta 目标元数据的不可变投影。 */
public record FabricMetaMetadata(
        String minecraftVersion,
        String loaderVersion,
        String loaderChannel,
        Artifact loaderArtifact,
        Artifact intermediary,
        LauncherMetadata launcher,
        Provenance provenance) {
    public FabricMetaMetadata {
        minecraftVersion = required(minecraftVersion, "minecraftVersion");
        loaderVersion = required(loaderVersion, "loaderVersion");
        loaderChannel = required(loaderChannel, "loaderChannel");
        if (loaderArtifact == null || intermediary == null || launcher == null || provenance == null) {
            throw new IllegalArgumentException("Fabric Meta 构件、启动器和来源不能为空");
        }
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
