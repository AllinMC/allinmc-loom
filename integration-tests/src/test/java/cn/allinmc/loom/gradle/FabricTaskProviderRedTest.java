package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("FR-10B-2H opt-in Fabric TaskProvider 链红测")
class FabricTaskProviderRedTest {
    @Test
    @DisplayName("启用 fabricBuild 后应注册固定 compile/remap/package/publish 任务链")
    void enabledFabricBuildWiresStableTaskChain(@TempDir Path projectDir) throws Exception {
        writeProject(projectDir);

        BuildResult result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(
                        "loomBuildFabric",
                        "--dry-run",
                        "--configuration-cache",
                        "--offline",
                        "--console=plain",
                        "-Dorg.gradle.unsafe.isolated-projects=true")
                .build();

        assertTrue(result.getOutput().contains(":loomFabricCompile"), "应注册 compile TaskProvider");
        assertTrue(result.getOutput().contains(":loomFabricRemap"), "应注册 remap TaskProvider");
        assertTrue(result.getOutput().contains(":loomFabricPackage"), "应注册 package TaskProvider");
        assertTrue(result.getOutput().contains(":loomFabricPublish"), "应注册 publish TaskProvider");
    }

    private static void writeProject(Path projectDir) throws IOException {
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                "rootProject.name = 'fabric-task-provider-probe'\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                projectDir.resolve("input.jar"),
                "fixture-input\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                projectDir.resolve("mapping.tiny"),
                "tiny\t2\t0\tofficial\tnamed\nc\ta/A\tb/B\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "plugins { id 'cn.allinmc.loom' }\n"
                        + "loom {\n"
                        + "    minecraft { version = '1.21.11' }\n"
                        + "    loaders { fabric() }\n"
                        + "    fabricBuild {\n"
                        + "        enabled = true\n"
                        + "        inputArtifact = file('input.jar')\n"
                        + "        mappingFile = file('mapping.tiny')\n"
                        + "        targetNamespace = 'named'\n"
                        + "        compilerRelease = 21\n"
                        + "    }\n"
                        + "}\n"
                        + FabricTestToolchain.offlineDependenciesScript(),
                StandardCharsets.UTF_8);
    }
}
