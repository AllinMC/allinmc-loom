package cn.allinmc.loom.engine;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Fabric package 的纯值输入契约。 */
public final class FabricPackageRequest {
    private final List<FabricPackageEntry> entries;
    private final Map<String, String> manifest;
    private final String compileIdentity;
    private final String remapIdentity;
    private final String mappingIdentity;
    private final String overlayIdentity;
    private final String toolchainIdentity;
    private final Path stagingRoot;
    private final Path outputRoot;
    private final FabricPackageFailure failureInjection;

    private FabricPackageRequest(Builder builder) {
        this.entries = List.copyOf(builder.entries);
        this.manifest = Collections.unmodifiableMap(new LinkedHashMap<>(builder.manifest));
        this.compileIdentity = required(builder.compileIdentity, "compileIdentity");
        this.remapIdentity = required(builder.remapIdentity, "remapIdentity");
        this.mappingIdentity = required(builder.mappingIdentity, "mappingIdentity");
        this.overlayIdentity = required(builder.overlayIdentity, "overlayIdentity");
        this.toolchainIdentity = required(builder.toolchainIdentity, "toolchainIdentity");
        this.stagingRoot = requiredPath(builder.stagingRoot, "stagingRoot");
        this.outputRoot = requiredPath(builder.outputRoot, "outputRoot");
        this.failureInjection = builder.failureInjection;
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<FabricPackageEntry> entries() {
        return entries;
    }

    public Map<String, String> manifest() {
        return manifest;
    }

    public String compileIdentity() {
        return compileIdentity;
    }

    public String remapIdentity() {
        return remapIdentity;
    }

    public String mappingIdentity() {
        return mappingIdentity;
    }

    public String overlayIdentity() {
        return overlayIdentity;
    }

    public String toolchainIdentity() {
        return toolchainIdentity;
    }

    public Path stagingRoot() {
        return stagingRoot;
    }

    public Path outputRoot() {
        return outputRoot;
    }

    public FabricPackageFailure failureInjection() {
        return failureInjection;
    }

    public FabricPackageRequest withCompileIdentity(String value) {
        return toBuilder().compileIdentity(value).build();
    }

    public FabricPackageRequest withRemapIdentity(String value) {
        return toBuilder().remapIdentity(value).build();
    }

    public FabricPackageRequest withMappingIdentity(String value) {
        return toBuilder().mappingIdentity(value).build();
    }

    public FabricPackageRequest withOverlayIdentity(String value) {
        return toBuilder().overlayIdentity(value).build();
    }

    public FabricPackageRequest withToolchainIdentity(String value) {
        return toBuilder().toolchainIdentity(value).build();
    }

    public FabricPackageRequest withStagingRoot(Path value) {
        return toBuilder().stagingRoot(value).build();
    }

    public FabricPackageRequest withOutputRoot(Path value) {
        return toBuilder().outputRoot(value).build();
    }

    public FabricPackageRequest withFailureInjection(FabricPackageFailure value) {
        return toBuilder().failureInjection(value).build();
    }

    private Builder toBuilder() {
        return new Builder()
                .entries(entries)
                .manifest(manifest)
                .compileIdentity(compileIdentity)
                .remapIdentity(remapIdentity)
                .mappingIdentity(mappingIdentity)
                .overlayIdentity(overlayIdentity)
                .toolchainIdentity(toolchainIdentity)
                .stagingRoot(stagingRoot)
                .outputRoot(outputRoot)
                .failureInjection(failureInjection);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new FabricPackageException(PATH_CODE(), field, field + " 不能为空");
        }
        return value;
    }

    private static Path requiredPath(Path value, String field) {
        if (value == null) {
            throw new FabricPackageException(PATH_CODE(), field, field + " 不能为空");
        }
        return value.toAbsolutePath().normalize();
    }

    private static String PATH_CODE() {
        return FabricPackageException.PATH_CODE;
    }

    /** package 输入构造器。 */
    public static final class Builder {
        private final List<FabricPackageEntry> entries = new ArrayList<>();
        private final Map<String, String> manifest = new LinkedHashMap<>();
        private String compileIdentity;
        private String remapIdentity;
        private String mappingIdentity;
        private String overlayIdentity;
        private String toolchainIdentity;
        private Path stagingRoot;
        private Path outputRoot;
        private FabricPackageFailure failureInjection;

        public Builder entries(Map<String, byte[]> values) {
            if (values != null) {
                values.forEach((name, bytes) -> entries.add(new FabricPackageEntry(name, bytes)));
            }
            return this;
        }

        public Builder entries(List<FabricPackageEntry> values) {
            entries.clear();
            if (values != null) {
                values.forEach(value -> entries.add(Objects.requireNonNull(value, "entry")));
            }
            return this;
        }

        public Builder entry(FabricPackageEntry value) {
            entries.add(Objects.requireNonNull(value, "entry"));
            return this;
        }

        public Builder symbolicLink(String name, String target) {
            entries.add(FabricPackageEntry.symbolicLink(name, target));
            return this;
        }

        public Builder manifest(Map<String, String> values) {
            manifest.clear();
            if (values != null) {
                values.forEach((key, value) -> manifest.put(
                        Objects.requireNonNull(key, "manifest key"),
                        Objects.requireNonNull(value, "manifest value")));
            }
            return this;
        }

        public Builder compileIdentity(String value) {
            compileIdentity = value;
            return this;
        }

        public Builder remapIdentity(String value) {
            remapIdentity = value;
            return this;
        }

        public Builder mappingIdentity(String value) {
            mappingIdentity = value;
            return this;
        }

        public Builder overlayIdentity(String value) {
            overlayIdentity = value;
            return this;
        }

        public Builder toolchainIdentity(String value) {
            toolchainIdentity = value;
            return this;
        }

        public Builder stagingRoot(Path value) {
            stagingRoot = value;
            return this;
        }

        public Builder outputRoot(Path value) {
            outputRoot = value;
            return this;
        }

        public Builder failureInjection(FabricPackageFailure value) {
            failureInjection = value;
            return this;
        }

        public FabricPackageRequest build() {
            return new FabricPackageRequest(this);
        }
    }
}
