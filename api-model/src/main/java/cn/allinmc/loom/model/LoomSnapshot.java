package cn.allinmc.loom.model;

import java.util.List;
import java.util.Objects;

/** 不携带 Gradle 对象的完整 DSL 不可变快照。 */
public record LoomSnapshot(
        String minecraftVersion,
        List<LoaderId> loaders,
        List<LoomTarget> targets,
        ExecutionModel execution,
        MappingModel mappings,
        SourceModel sources,
        CacheModel cache) {
    public LoomSnapshot {
        Objects.requireNonNull(minecraftVersion, "minecraftVersion");
        loaders = List.copyOf(loaders);
        targets = List.copyOf(targets);
        Objects.requireNonNull(execution, "execution");
        Objects.requireNonNull(mappings, "mappings");
        Objects.requireNonNull(sources, "sources");
        Objects.requireNonNull(cache, "cache");
    }
}
