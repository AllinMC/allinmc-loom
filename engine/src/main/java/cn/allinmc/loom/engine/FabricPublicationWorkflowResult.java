package cn.allinmc.loom.engine;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;

/** 返回一次 Fabric engine-only 发布的不可变结果。 */
public final class FabricPublicationWorkflowResult {
    private final ArtifactPublicationResult artifact;
    private final ArtifactInvocationManifest manifest;
    private final Path finalManifest;
    private final Path summaryPath;
    private final String summarySha256;
    private final byte[] summaryBytes;

    FabricPublicationWorkflowResult(
            ArtifactPublicationResult artifact,
            ArtifactInvocationManifest manifest,
            Path finalManifest,
            Path summaryPath,
            String summarySha256,
            byte[] summaryBytes) {
        this.artifact = Objects.requireNonNull(artifact, "artifact");
        this.manifest = Objects.requireNonNull(manifest, "manifest");
        this.finalManifest = Objects.requireNonNull(finalManifest, "finalManifest");
        this.summaryPath = Objects.requireNonNull(summaryPath, "summaryPath");
        this.summarySha256 = Objects.requireNonNull(summarySha256, "summarySha256");
        this.summaryBytes = Arrays.copyOf(Objects.requireNonNull(summaryBytes, "summaryBytes"), summaryBytes.length);
    }

    public ArtifactPublicationResult artifact() {
        return artifact;
    }

    public ArtifactInvocationManifest manifest() {
        return manifest;
    }

    public Path finalManifest() {
        return finalManifest;
    }

    public Path summaryPath() {
        return summaryPath;
    }

    public String summarySha256() {
        return summarySha256;
    }

    public byte[] summaryBytes() {
        return Arrays.copyOf(summaryBytes, summaryBytes.length);
    }

    public ArtifactInvocationManifest.Status status() {
        return manifest.status();
    }
}
