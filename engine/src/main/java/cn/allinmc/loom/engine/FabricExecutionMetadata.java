package cn.allinmc.loom.engine;

import java.net.URI;
import java.util.List;
import java.util.Objects;

/** Fabric 执行期元数据的纯值结果。 */
public final class FabricExecutionMetadata {
    private final String minecraftVersion;
    private final String releaseType;
    private final String releaseTime;
    private final int javaMajor;
    private final String loaderVersion;
    private final String loaderChannel;
    private final String intermediaryVersion;
    private final String clientMainClass;
    private final String serverMainClass;
    private final URI manifestUri;
    private final URI versionUri;
    private final URI fabricMetaUri;
    private final FabricArtifactDownloadRequest clientArtifact;
    private final FabricArtifactDownloadRequest serverArtifact;
    private final List<Library> compileLibraries;
    private final String versionSha256;
    private final String fabricMetaSha256;
    private final URI loaderArtifactUri;

    FabricExecutionMetadata(
            String minecraftVersion,
            String releaseType,
            String releaseTime,
            int javaMajor,
            String loaderVersion,
            String loaderChannel,
            String intermediaryVersion,
            String clientMainClass,
            String serverMainClass,
            URI manifestUri,
            URI versionUri,
            URI fabricMetaUri,
            FabricArtifactDownloadRequest clientArtifact,
            FabricArtifactDownloadRequest serverArtifact,
            List<Library> compileLibraries,
            String versionSha256,
            String fabricMetaSha256,
            URI loaderArtifactUri) {
        this.minecraftVersion = required(minecraftVersion);
        this.releaseType = required(releaseType);
        this.releaseTime = required(releaseTime);
        this.javaMajor = javaMajor;
        this.loaderVersion = required(loaderVersion);
        this.loaderChannel = required(loaderChannel);
        this.intermediaryVersion = required(intermediaryVersion);
        this.clientMainClass = required(clientMainClass);
        this.serverMainClass = required(serverMainClass);
        this.manifestUri = Objects.requireNonNull(manifestUri, "manifestUri");
        this.versionUri = Objects.requireNonNull(versionUri, "versionUri");
        this.fabricMetaUri = Objects.requireNonNull(fabricMetaUri, "fabricMetaUri");
        this.clientArtifact = Objects.requireNonNull(clientArtifact, "clientArtifact");
        this.serverArtifact = Objects.requireNonNull(serverArtifact, "serverArtifact");
        this.compileLibraries = List.copyOf(compileLibraries);
        this.versionSha256 = required(versionSha256);
        this.fabricMetaSha256 = required(fabricMetaSha256);
        this.loaderArtifactUri = Objects.requireNonNull(loaderArtifactUri, "loaderArtifactUri");
    }

    public String minecraftVersion() {
        return minecraftVersion;
    }

    public String releaseType() {
        return releaseType;
    }

    public String releaseTime() {
        return releaseTime;
    }

    public int javaMajor() {
        return javaMajor;
    }

    public String loaderVersion() {
        return loaderVersion;
    }

    public String loaderChannel() {
        return loaderChannel;
    }

    public String intermediaryVersion() {
        return intermediaryVersion;
    }

    public String clientMainClass() {
        return clientMainClass;
    }

    public String serverMainClass() {
        return serverMainClass;
    }

    public URI manifestUri() {
        return manifestUri;
    }

    public URI versionUri() {
        return versionUri;
    }

    public URI fabricMetaUri() {
        return fabricMetaUri;
    }

    public FabricArtifactDownloadRequest clientArtifact() {
        return clientArtifact;
    }

    public FabricArtifactDownloadRequest serverArtifact() {
        return serverArtifact;
    }

    public List<Library> compileLibraries() {
        return compileLibraries;
    }

    public String versionSha256() {
        return versionSha256;
    }

    public String fabricMetaSha256() {
        return fabricMetaSha256;
    }

    public URI loaderArtifactUri() {
        return loaderArtifactUri;
    }

    /** 编译期通用 Java 库及其经过校验的下载声明。 */
    public record Library(String coordinate, FabricArtifactDownloadRequest artifact) {
        public Library {
            coordinate = required(coordinate);
            Objects.requireNonNull(artifact, "artifact");
        }
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("元数据字符串不能为空");
        }
        return value;
    }
}
