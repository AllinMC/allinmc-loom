package cn.allinmc.loom.gradle;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;

/** 映射策略的最小托管声明。 */
public abstract class MappingSpec {
    public abstract Property<String> getPolicy();

    public abstract MapProperty<String, String> getOptions();

    /** 离线映射 fixture 目录表；未声明时保持旧 DSL 行为。 */
    public abstract RegularFileProperty getFixtureCatalog();

    public void auto() {
        getPolicy().set("auto");
    }
}
