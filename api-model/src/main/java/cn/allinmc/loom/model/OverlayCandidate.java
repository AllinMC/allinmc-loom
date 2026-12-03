package cn.allinmc.loom.model;

import java.nio.file.Path;
import java.util.Objects;

/** Source Overlay 根目录中的候选文件。 */
public record OverlayCandidate(
        String logicalPath,
        SourceLayer layer,
        String rootIdentity,
        Path file,
        String sha256,
        String fileType,
        String fqcn) {
    public OverlayCandidate {
        Objects.requireNonNull(logicalPath, "logicalPath");
        Objects.requireNonNull(layer, "layer");
        Objects.requireNonNull(rootIdentity, "rootIdentity");
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(sha256, "sha256");
        Objects.requireNonNull(fileType, "fileType");
    }
}
