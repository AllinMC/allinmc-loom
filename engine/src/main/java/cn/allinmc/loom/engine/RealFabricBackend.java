package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.BackendCapabilities;
import cn.allinmc.loom.model.BackendResolution;
import cn.allinmc.loom.model.BackendStep;
import cn.allinmc.loom.model.BackendStepType;
import cn.allinmc.loom.model.FabricBuildResult;
import cn.allinmc.loom.model.FabricTargetRequest;
import cn.allinmc.loom.model.RemapDecision;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 只解析离线 Fabric fixture 的后端，不执行下载、编译或进程。 */
public final class RealFabricBackend {
    private static final String BACKEND_ID = "fabric";
    private static final String PROFILE_VERSION = "1.21.11";

    public BackendResolution resolve(FabricTargetRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("AICL-BACKEND-INPUT-INVALID Fabric 请求不能为空 fieldPath=/request");
        }
        FabricTargetResolver.validateSupportedTarget(request.target());
        if (!request.requestedCapabilities().isEmpty() && request.mapping() == null) {
            return resolveSmoke(request);
        }
        FabricResolvedTarget resolved = new FabricTargetResolver().resolve(request);
        return resolution(resolved.target().minecraftVersion(), resolved.toolchain(), resolved.remapDecision(),
                Set.of("CLIENT_RUN", "SERVER_RUN", "METADATA_VALIDATION", "REMAP", "SOURCE_NAMESPACE"));
    }

    public FabricBuildResult executeFixture(FabricTargetRequest request) {
        try {
            BackendResolution resolution = resolve(request);
            if (resolution == null) {
                return FabricBuildResult.failed();
            }
            return FabricBuildResult.fixtureOnly();
        } catch (RuntimeException exception) {
            return FabricBuildResult.failed();
        }
    }

    private BackendResolution resolveSmoke(FabricTargetRequest request) {
        validateSmokeToolchain(request);
        Set<String> capabilities = new HashSet<>(request.requestedCapabilities());
        capabilities.add("METADATA_VALIDATION");
        capabilities.add("SOURCE_NAMESPACE");
        return resolution(request.target().minecraftVersion(), request.toolchain(), RemapDecision.NOT_REQUIRED, capabilities);
    }

    private static void validateSmokeToolchain(FabricTargetRequest request) {
        if (request.toolchain().compilerJava() == null || request.toolchain().workerJava() == null
                || request.toolchain().runtimeJava() == null || request.toolchain().compilerJava() < 21
                || request.toolchain().workerJava() < 21 || request.toolchain().runtimeJava() < 21) {
            throw new IllegalStateException("AICL-BACKEND-TOOLCHAIN-MISSING Fabric smoke 需要 Java 21；toolchain="
                    + request.toolchain().canonicalProjection());
        }
    }

    private static BackendResolution resolution(
            String minecraftVersion,
            cn.allinmc.loom.model.ToolchainDescriptor toolchain,
            RemapDecision remapDecision,
            Set<String> capabilityNames) {
        BackendCapabilities capabilities = new BackendCapabilities(capabilityNames);
        List<BackendStep> steps = new ArrayList<>();
        steps.add(step("metadata", BackendStepType.RESOLVE_METADATA, "target", "metadata", List.of(), Set.of("METADATA_VALIDATION"), false));
        steps.add(step("game-artifact", BackendStepType.PREPARE_GAME_ARTIFACT, "metadata", "game-artifact", List.of("metadata"), Set.of(), false));
        steps.add(step("mappings", BackendStepType.RESOLVE_MAPPINGS, "metadata", "mappings", List.of("metadata"), Set.of("SOURCE_NAMESPACE"), false));
        steps.add(step("compile", BackendStepType.COMPILE, "mappings", "compiled", List.of("game-artifact", "mappings"), Set.of(), false));
        steps.add(step("remap-decision", BackendStepType.REMAP, "compiled", remapDecision.name().toLowerCase(java.util.Locale.ROOT), List.of("compile"),
                remapDecision == RemapDecision.REQUIRED ? Set.of("REMAP") : Set.of(), false));
        steps.add(step("package", BackendStepType.PACKAGE, "compiled", "package", List.of("remap-decision"), Set.of(), false));
        steps.add(step("manifest", BackendStepType.PACKAGE, "package", "manifest", List.of("package"), Set.of(), true));
        steps.add(step("artifact", BackendStepType.PACKAGE, "manifest", "artifact", List.of("manifest"), Set.of(), true));
        List<String> evidence = List.of(
                "backend=fabric",
                "profile=" + PROFILE_VERSION,
                "target=minecraft:" + minecraftVersion,
                "capabilities=" + capabilities.names(),
                "remapDecision=" + remapDecision,
                "steps=" + steps.stream().map(BackendStep::id).toList());
        return new BackendResolution(BACKEND_ID, PROFILE_VERSION, capabilities, toolchain, remapDecision, steps, evidence);
    }

    private static BackendStep step(
            String id,
            BackendStepType type,
            String input,
            String output,
            List<String> prerequisites,
            Set<String> requiredCapabilities,
            boolean publishesArtifact) {
        return new BackendStep(id, type, input, output, prerequisites, requiredCapabilities, publishesArtifact);
    }
}
