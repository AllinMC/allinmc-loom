package cn.allinmc.loom.gradle;

import org.gradle.api.provider.Property;

/** Minecraft 版本的托管声明。 */
public abstract class MinecraftSpec {
    public abstract Property<String> getVersion();
}
