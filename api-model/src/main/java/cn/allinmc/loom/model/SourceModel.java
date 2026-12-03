package cn.allinmc.loom.model;

import java.util.List;

/** 源声明的最小不可变模型。 */
public record SourceModel(List<String> roots) {
    public SourceModel {
        roots = List.copyOf(roots);
    }
}
