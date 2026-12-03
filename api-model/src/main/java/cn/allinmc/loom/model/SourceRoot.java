package cn.allinmc.loom.model;

import java.nio.file.Path;
import java.util.Objects;

/** 声明的 Source Overlay 根目录。 */
public record SourceRoot(
        SourceLayer layer, String selectionKey, String identity, String declaredPath, Path path) {
    public SourceRoot {
        Objects.requireNonNull(layer, "layer");
        Objects.requireNonNull(selectionKey, "selectionKey");
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(declaredPath, "declaredPath");
        Objects.requireNonNull(path, "path");
    }
}
