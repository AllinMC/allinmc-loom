package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Fabric 编译输入的不可变纯值契约。 */
public record FabricCompileRequest(
        String overlayManifestDigest,
        FabricArtifactDigest gameArtifact,
        List<FabricArtifactDigest> dependencyArtifacts,
        FabricMappingFacts mappingFacts,
        FabricToolchainIdentity toolchain,
        int release,
        List<FabricArtifactDigest> classpath,
        List<String> processors,
        List<String> compilerArguments,
        Map<String, String> machineContext) {
    public FabricCompileRequest {
        overlayManifestDigest = FabricModelSupport.nullableHexDigest(overlayManifestDigest, "overlayManifestDigest");
        if (gameArtifact == null) {
            throw new IllegalArgumentException("gameArtifact 不能为空");
        }
        dependencyArtifacts = immutableArtifacts(dependencyArtifacts, "dependencyArtifacts");
        if (mappingFacts != null && toolchain == null) {
            throw new IllegalArgumentException("存在 mappingFacts 时 toolchain 不能为空");
        }
        if (release <= 0) {
            throw new IllegalArgumentException("release 必须为正数");
        }
        classpath = immutableArtifacts(classpath, "classpath");
        processors = immutableStrings(processors, "processors");
        compilerArguments = immutableStrings(compilerArguments, "compilerArguments");
        if (machineContext == null || machineContext.entrySet().stream().anyMatch(entry -> entry.getKey() == null
                || entry.getValue() == null)) {
            throw new IllegalArgumentException("machineContext 不能包含空键或空值");
        }
        machineContext = Collections.unmodifiableMap(new TreeMap<>(machineContext));
    }

    public CanonicalIdentity canonicalIdentity() {
        String canonical = "overlay=" + FabricModelSupport.value(overlayManifestDigest) + ";game="
                + gameArtifact.canonicalProjection() + ";dependencies=" + dependencyArtifacts + ";mapping="
                + FabricModelSupport.value(mappingFacts == null ? null : mappingFacts.canonicalProjection()) + ";toolchain="
                + FabricModelSupport.value(toolchain == null ? null : toolchain.canonicalProjection()) + ";release="
                + release + ";classpath=" + classpath + ";processors=" + processors + ";arguments=" + compilerArguments;
        return CanonicalIdentity.of(canonical);
    }

    public FabricCompileRequest withMachineContext(String workspace, long pid, String timestamp, String callId) {
        return withMachineContext(Map.of("workspace", workspace, "pid", Long.toString(pid), "timestamp", timestamp, "callId", callId));
    }

    public FabricCompileRequest withMachineContext(Map<String, String> context) {
        return new FabricCompileRequest(
                overlayManifestDigest,
                gameArtifact,
                dependencyArtifacts,
                mappingFacts,
                toolchain,
                release,
                classpath,
                processors,
                compilerArguments,
                context);
    }

    public FabricCompileRequest withOverlayManifestDigest(String digest) {
        return copy(digest, gameArtifact, dependencyArtifacts, mappingFacts, toolchain, release, classpath, processors, compilerArguments);
    }

    public FabricCompileRequest withGameArtifact(FabricArtifactDigest artifact) {
        return copy(overlayManifestDigest, artifact, dependencyArtifacts, mappingFacts, toolchain, release, classpath, processors, compilerArguments);
    }

    public FabricCompileRequest withDependencyArtifacts(List<FabricArtifactDigest> artifacts) {
        return copy(overlayManifestDigest, gameArtifact, artifacts, mappingFacts, toolchain, release, classpath, processors, compilerArguments);
    }

    public FabricCompileRequest withMappingFacts(FabricMappingFacts facts) {
        return copy(overlayManifestDigest, gameArtifact, dependencyArtifacts, facts, toolchain, release, classpath, processors, compilerArguments);
    }

    public FabricCompileRequest withToolchain(FabricToolchainIdentity identity) {
        return copy(overlayManifestDigest, gameArtifact, dependencyArtifacts, mappingFacts, identity, release, classpath, processors, compilerArguments);
    }

    public FabricCompileRequest withRelease(int value) {
        return copy(overlayManifestDigest, gameArtifact, dependencyArtifacts, mappingFacts, toolchain, value, classpath, processors, compilerArguments);
    }

    public FabricCompileRequest withClasspath(List<FabricArtifactDigest> artifacts) {
        return copy(overlayManifestDigest, gameArtifact, dependencyArtifacts, mappingFacts, toolchain, release, artifacts, processors, compilerArguments);
    }

    public FabricCompileRequest withProcessors(List<String> values) {
        return copy(overlayManifestDigest, gameArtifact, dependencyArtifacts, mappingFacts, toolchain, release, classpath, values, compilerArguments);
    }

    public FabricCompileRequest withCompilerArguments(List<String> values) {
        return copy(overlayManifestDigest, gameArtifact, dependencyArtifacts, mappingFacts, toolchain, release, classpath, processors, values);
    }

    public FabricCompileRequest withoutCompilerJava() {
        return withToolchain(new FabricToolchainIdentity(null, toolchain == null ? null : toolchain.workerJava(), toolchain == null ? null : toolchain.runtimeJava()));
    }

    public FabricCompileRequest withoutWorkerJava() {
        return withToolchain(new FabricToolchainIdentity(toolchain == null ? null : toolchain.compilerJava(), null, toolchain == null ? null : toolchain.runtimeJava()));
    }

    public FabricCompileRequest withoutRuntimeJava() {
        return withToolchain(new FabricToolchainIdentity(toolchain == null ? null : toolchain.compilerJava(), toolchain == null ? null : toolchain.workerJava(), null));
    }

    public FabricCompileRequest withoutOverlayManifest() {
        return withOverlayManifestDigest(null);
    }

    public FabricCompileRequest withoutClasspathArtifact() {
        return withClasspath(List.of());
    }

    public FabricCompileRequest withoutMappingFacts() {
        return withMappingFacts(null);
    }

    private FabricCompileRequest copy(
            String overlay,
            FabricArtifactDigest game,
            List<FabricArtifactDigest> dependencies,
            FabricMappingFacts mapping,
            FabricToolchainIdentity tools,
            int javaRelease,
            List<FabricArtifactDigest> paths,
            List<String> annotationProcessors,
            List<String> arguments) {
        return new FabricCompileRequest(
                overlay, game, dependencies, mapping, tools, javaRelease, paths, annotationProcessors, arguments, machineContext);
    }

    private static List<FabricArtifactDigest> immutableArtifacts(List<FabricArtifactDigest> values, String field) {
        if (values == null || values.stream().anyMatch(value -> value == null)) {
            throw new IllegalArgumentException(field + " 不能包含空构件");
        }
        return Collections.unmodifiableList(List.copyOf(values));
    }

    private static List<String> immutableStrings(List<String> values, String field) {
        if (values == null || values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException(field + " 必须只包含非空值");
        }
        return Collections.unmodifiableList(List.copyOf(values));
    }
}
