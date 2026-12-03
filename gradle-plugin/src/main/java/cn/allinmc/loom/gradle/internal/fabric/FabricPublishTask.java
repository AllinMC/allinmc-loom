package cn.allinmc.loom.gradle.internal.fabric;

import cn.allinmc.loom.engine.ArtifactPublicationRequest;
import cn.allinmc.loom.engine.FabricPackageContract;
import cn.allinmc.loom.engine.FabricPackageResult;
import cn.allinmc.loom.engine.FabricPublicationRequest;
import cn.allinmc.loom.engine.FabricPublicationWorkflow;
import cn.allinmc.loom.engine.FabricPublicationWorkflowResult;
import groovy.json.JsonOutput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 通过 2F 工作流发布已验证的 Fabric 构件。 */
@DisableCachingByDefault(because = "发布会提交每次调用的独立清单")
public abstract class FabricPublishTask extends DefaultTask {
    @Input
    public abstract Property<Boolean> getFabricBuildEnabled();

    @InputFile
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getInputArtifact();

    @Input
    @Optional
    public abstract Property<Boolean> getRealMode();

    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getPreparedSources();

    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getRemapFacts();

    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getOverlayManifest();

    @Input
    @Optional
    public abstract Property<String> getTargetNamespace();

    @Input
    public abstract Property<String> getInvocationId();

    @Input
    public abstract Property<String> getTargetToken();

    @Input
    public abstract Property<String> getToolchainIdentity();

    @Internal
    public abstract DirectoryProperty getStorageRoot();

    @OutputFile
    public abstract RegularFileProperty getResult();

    @TaskAction
    public void publish() {
        if (!getFabricBuildEnabled().get()) {
            return;
        }
        boolean real = getRealMode().getOrElse(false) || getPreparedSources().isPresent() || getRemapFacts().isPresent();
        try {
            FabricPublicationRequest request = real ? realRequest() : previewRequest();
            FabricPublicationWorkflowResult result = new FabricPublicationWorkflow().publish(request);
            Path output = getResult().getAsFile().get().toPath();
            Files.createDirectories(output.getParent());
            var values = new LinkedHashMap<String, String>();
            values.put("status", result.status().name());
            values.put("artifactSha256", result.artifact().sha256());
            values.put("manifest", result.finalManifest().toString());
            String json = JsonOutput.toJson(values);
            if (real) {
                Files.writeString(output, json, StandardCharsets.UTF_8, LinkOption.NOFOLLOW_LINKS,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            } else {
                Files.writeString(output, json, StandardCharsets.UTF_8);
            }
        } catch (Exception exception) {
            if (real) {
                throw new GradleException("AICL-FABRIC-PUBLISH-FAILED: " + exception.getMessage(), exception);
            }
            throw new FabricTaskUnavailableException("publication pipeline: " + exception.getClass().getSimpleName());
        }
    }

    private FabricPublicationRequest realRequest() throws IOException {
        var inputs = FabricVerifiedPackageInputs.read(getPreparedSources(), getRemapFacts(), getOverlayManifest(),
                getTargetToken().get(), getTargetNamespace().getOrElse(""), getToolchainIdentity().get());
        byte[] bytes = FabricVerifiedPackageInputs.readJar(getInputArtifact().getAsFile().get().toPath());
        var fields = inputs.verifyCandidate(bytes);
        FabricPackageResult packageResult = new FabricPackageContract().verifyCandidate(bytes);
        String planSha256 = inputs.planSha256(fields);
        return new FabricPublicationRequest(
                getStorageRoot().getAsFile().get().toPath(), getInvocationId().get(), getTargetToken().get(),
                packageResult, getTargetToken().get(), inputs.inputKey(planSha256), planSha256,
                fields.get("AllinMC-Compile-Identity"), fields.get("AllinMC-Remap-Identity"),
                fields.get("AllinMC-Mapping-Identity"), fields.get("AllinMC-Overlay-Identity"),
                fields.get("AllinMC-Toolchain-Identity"), inputs.provenanceIdentity(),
                ArtifactPublicationRequest.Mode.AUTO, limits());
    }

    private FabricPublicationRequest previewRequest() throws IOException {
        byte[] bytes = Files.readAllBytes(getInputArtifact().getAsFile().get().toPath());
        FabricPackageResult packageResult = new FabricPackageContract().verifyCandidate(bytes);
        String digest = packageResult.sha256();
        return new FabricPublicationRequest(
                getStorageRoot().getAsFile().get().toPath(), getInvocationId().get(), getTargetToken().get(),
                packageResult, getTargetToken().get(), digest, digest, "compile:loomFabricCompile",
                "remap:tiny-remapper-0.15.0", "mapping:tiny-v2", "overlay:source-provider",
                getToolchainIdentity().get(), "provenance:local-preview", ArtifactPublicationRequest.Mode.AUTO, limits());
    }

    private static ArtifactPublicationRequest.Limits limits() {
        return new ArtifactPublicationRequest.Limits(
                FabricArchiveLimits.MAX_JAR_BYTES, FabricArchiveLimits.MAX_ENTRIES, 512);
    }
}
