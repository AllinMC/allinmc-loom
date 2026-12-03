package cn.allinmc.loom.gradle.internal.fabric;

import cn.allinmc.loom.engine.FabricPackageContract;
import cn.allinmc.loom.engine.FabricPackageEntry;
import cn.allinmc.loom.engine.FabricPackageRequest;
import cn.allinmc.loom.engine.FabricPackageResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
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

/** 将已验证的 Fabric 输入打包为确定性候选 JAR。 */
@DisableCachingByDefault(because = "package 仍使用每次调用的独立工作区")
public abstract class FabricPackageTask extends DefaultTask {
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
    public abstract RegularFileProperty getCompiledArtifact();

    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getOverlayManifest();

    @Input
    @Optional
    public abstract Property<String> getTargetToken();

    @Input
    @Optional
    public abstract Property<String> getTargetNamespace();

    @Input
    @Optional
    public abstract Property<String> getCompileIdentity();

    @Input
    @Optional
    public abstract Property<String> getRemapIdentity();

    @Input
    @Optional
    public abstract Property<String> getMappingIdentity();

    @Input
    @Optional
    public abstract Property<String> getOverlayIdentity();

    @Input
    public abstract Property<String> getToolchainIdentity();

    @Internal
    public abstract DirectoryProperty getStagingRoot();

    @OutputFile
    public abstract RegularFileProperty getOutput();

    @TaskAction
    public void packageArtifact() {
        if (!getFabricBuildEnabled().get()) {
            return;
        }
        Path output = getOutput().getAsFile().get().toPath().toAbsolutePath().normalize();
        boolean real = getRealMode().getOrElse(false) || getPreparedSources().isPresent()
                || getRemapFacts().isPresent() || getCompiledArtifact().isPresent();
        try {
            FabricPackageRequest request = real ? realRequest(output) : previewRequest(output);
            FabricPackageResult result = new FabricPackageContract().packageJar(request);
            Files.createDirectories(output.getParent());
            if (real) {
                Files.write(output, result.bytes(), java.nio.file.LinkOption.NOFOLLOW_LINKS,
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                        java.nio.file.StandardOpenOption.WRITE);
            } else {
                Files.write(output, result.bytes());
            }
        } catch (IOException exception) {
            if (real) {
                throw new GradleException("AICL-FABRIC-PACKAGE-FACTS: " + exception.getMessage(), exception);
            }
            throw new FabricTaskUnavailableException("package 输入读取");
        }
    }

    private FabricPackageRequest realRequest(Path output) throws IOException {
        var inputs = FabricVerifiedPackageInputs.read(getPreparedSources(), getRemapFacts(), getOverlayManifest(),
                getTargetToken().getOrElse(""), getTargetNamespace().getOrElse(""), getToolchainIdentity().get());
        byte[] remap = FabricVerifiedPackageInputs.readJar(getInputArtifact().getAsFile().get().toPath());
        byte[] compile = FabricVerifiedPackageInputs.readJar(
                FabricVerifiedPackageInputs.requiredPath(getCompiledArtifact(), "compiled artifact"));
        Map<String, String> fields = inputs.verifyUpstream(compile, remap);
        List<FabricPackageEntry> entries = FabricVerifiedPackageInputs.scanJar(remap, true).entries();
        return FabricPackageRequest.builder()
                .entries(entries)
                .manifest(fields)
                .compileIdentity(fields.get("AllinMC-Compile-Identity"))
                .remapIdentity(fields.get("AllinMC-Remap-Identity"))
                .mappingIdentity(fields.get("AllinMC-Mapping-Identity"))
                .overlayIdentity(fields.get("AllinMC-Overlay-Identity"))
                .toolchainIdentity(fields.get("AllinMC-Toolchain-Identity"))
                .stagingRoot(getStagingRoot().getAsFile().get().toPath())
                .outputRoot(output.getParent())
                .build();
    }

    private FabricPackageRequest previewRequest(Path output) throws IOException {
        return FabricPackageRequest.builder()
                .entries(readEntries(getInputArtifact().getAsFile().get().toPath()))
                .manifest(Map.of())
                .compileIdentity(getCompileIdentity().get())
                .remapIdentity(getRemapIdentity().get())
                .mappingIdentity(getMappingIdentity().get())
                .overlayIdentity(getOverlayIdentity().get())
                .toolchainIdentity(getToolchainIdentity().get())
                .stagingRoot(getStagingRoot().getAsFile().get().toPath())
                .outputRoot(output.getParent())
                .build();
    }

    private static List<FabricPackageEntry> readEntries(Path input) throws IOException {
        List<FabricPackageEntry> entries = new ArrayList<>();
        try (ZipFile zip = new ZipFile(input.toFile())) {
            var values = zip.entries();
            while (values.hasMoreElements()) {
                ZipEntry entry = values.nextElement();
                if (entry.isDirectory() || "META-INF/MANIFEST.MF".equals(entry.getName())) {
                    continue;
                }
                entries.add(new FabricPackageEntry(entry.getName(), zip.getInputStream(entry).readAllBytes()));
            }
        }
        return entries;
    }
}
