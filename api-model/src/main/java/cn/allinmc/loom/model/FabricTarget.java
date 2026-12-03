package cn.allinmc.loom.model;

/** Fabric 目标的稳定纯值身份。 */
public record FabricTarget(String minecraftVersion, String loaderVersion) {
    public FabricTarget {
        minecraftVersion = required(minecraftVersion, "minecraftVersion");
        loaderVersion = required(loaderVersion, "loaderVersion");
        if (minecraftVersion.equals("latest") || loaderVersion.equals("latest")) {
            throw new IllegalArgumentException("Fabric 目标不得使用 latest");
        }
    }

    public String id() {
        return "fabric:" + minecraftVersion + ":" + loaderVersion;
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
