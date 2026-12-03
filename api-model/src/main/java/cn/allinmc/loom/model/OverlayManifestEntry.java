package cn.allinmc.loom.model;

import java.util.Objects;

/** Manifest 中不携带机器绝对路径的文件条目。 */
public record OverlayManifestEntry(
        String logicalPath,
        SourceLayer layer,
        String rootIdentity,
        String sha256,
        String fileType,
        String fqcn) {
    public OverlayManifestEntry {
        Objects.requireNonNull(logicalPath, "logicalPath");
        Objects.requireNonNull(layer, "layer");
        Objects.requireNonNull(rootIdentity, "rootIdentity");
        Objects.requireNonNull(sha256, "sha256");
        Objects.requireNonNull(fileType, "fileType");
    }
}
