package cn.allinmc.loom.model;

import java.util.Objects;

/** Minecraft 版本与 Loader 组成的不可变目标身份。 */
public record LoomTarget(String minecraftVersion, LoaderId loader) {
    public LoomTarget {
        Objects.requireNonNull(minecraftVersion, "minecraftVersion");
        Objects.requireNonNull(loader, "loader");
    }
}
