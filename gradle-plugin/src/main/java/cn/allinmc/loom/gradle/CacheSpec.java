package cn.allinmc.loom.gradle;

import org.gradle.api.provider.Property;

/** 缓存策略的最小托管声明。 */
public abstract class CacheSpec {
    public abstract Property<Boolean> getEnabled();
}
