package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import groovy.json.JsonSlurper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.jar.JarFile;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("FR-10B 真实 compiler 到 publish pipeline")
class FabricRealPipelineTest {
    @Test
    @DisplayName("Java source 应经过 compiler、remap、package 和 2F publish")
    void realPipelineProducesCommittedResult(@TempDir Path projectDir) throws Exception {
        Files.createDirectories(projectDir.resolve("src/main/java/a"));
        Files.writeString(
                projectDir.resolve("src/main/java/a/A.java"),
                "package a; public final class A { public String value() { return \"fixture\"; } }\n",
                StandardCharsets.UTF_8);
        Files.createDirectories(projectDir.resolve("src/main/resources/data"));
        Files.writeString(projectDir.resolve("src/main/resources/data/resource.txt"), "resource", StandardCharsets.UTF_8);
        Files.writeString(
                projectDir.resolve("mapping.tiny"),
                "tiny\t2\t0\tofficial\tnamed\n"
                        + "c\ta/A\tb/B\n",
                StandardCharsets.UTF_8);
        Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'fabric-real-pipeline'\n",
                StandardCharsets.UTF_8);
        Files.writeString(projectDir.resolve("gradle.properties"),
                FabricTestToolchain.jdk21ToolchainGradleProperties(), StandardCharsets.UTF_8);
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "plugins { id 'cn.allinmc.loom' }\n"
                        + "repositories { maven { url = uri('https://maven.fabricmc.net/') }; mavenCentral() }\n"
                        + "loom {\n"
                        + "    minecraft { version = '1.21.11' }\n"
                        + "    loaders { fabric() }\n"
                        + "    fabricBuild {\n"
                        + "        enabled = true\n"
                        + "        sourceRoots = ['src/main/java']\n"
                        + "        mappingFile = file('mapping.tiny')\n"
                        + "        targetNamespace = 'named'\n"
                        + "        compilerRelease = 21\n"
                        + "        publicationRoot = file('build/allinmc-loom/fabric-published')\n"
                        + "    }\n"
                        + "}\n"
                        + FabricTestToolchain.offlineDependenciesScript(),
                StandardCharsets.UTF_8);

        GradleRunner runner = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(
                        "loomBuildFabric",
                        "--offline",
                        "--no-build-cache",
                        "--configuration-cache",
                        "--console=plain",
                        "-Dorg.gradle.unsafe.isolated-projects=true");
        runner.build();
        assertTrue(runner.build().getOutput().contains("Reusing configuration cache"), "第二次执行应复用配置缓存");

        Path publicationRoot = projectDir.resolve("build/allinmc-loom/fabric-published");
        assertTrue(Files.exists(publicationRoot), "应生成 2F 发布根");
        Path resultRoot = projectDir.resolve("build/allinmc-loom/fabric");
        Path compileArtifact = Files.walk(resultRoot)
                .filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().equals("compile.jar"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("应生成 compile.jar"));
        try (JarFile jar = new JarFile(compileArtifact.toFile())) {
            assertEquals("21", jar.getManifest().getMainAttributes().getValue("AllinMC-Compiler-Release"));
            assertEquals("21", jar.getManifest().getMainAttributes().getValue("AllinMC-Compiler-Worker-Java-Feature"));
        }
        String resultText = Files.walk(resultRoot)
                .filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().equals("publish.json"))
                .findFirst()
                .map(path -> {
                    try {
                        return Files.readString(path, StandardCharsets.UTF_8);
                    } catch (Exception exception) {
                        throw new IllegalStateException(exception);
                    }
                })
                .orElseThrow(() -> new AssertionError("应生成 publish.json"));
        Map<?, ?> facts = (Map<?, ?>) new JsonSlurper().parseText(resultText);
        assertTrue("COMMITTED".equals(facts.get("status")), "真实 pipeline 应提交 COMMITTED");
    }
}
