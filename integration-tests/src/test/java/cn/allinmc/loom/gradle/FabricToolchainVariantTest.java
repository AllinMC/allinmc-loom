package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("真实模块依赖的 Fabric 工具变体选择")
class FabricToolchainVariantTest {
    @Test
    @DisplayName("未替换依赖的正式工具配置选中独立提供依赖的运行变体")
    void selectsExternalRuntimeVariant(@TempDir Path project) throws IOException {
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'fabric-toolchain-variants'\n");
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'cn.allinmc.loom' }
                repositories {
                    maven {
                        url = uri('repo')
                        metadataSources { gradleMetadata() }
                    }
                }
                tasks.register('copyFabricToolchain', Sync) {
                    from(configurations.named('fabricToolchain').get())
                    into(layout.buildDirectory.dir('selected-toolchain'))
                }
                """);
        module(project, "tiny-remapper", "0.15.0", true);
        module(project, "mapping-io", "0.7.1", false);

        var result = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
                .withArguments("copyFabricToolchain", "--offline", "--configuration-cache", "--no-build-cache",
                        "--console=plain", "--max-workers=2")
                .build();
        assertEquals(TaskOutcome.SUCCESS, result.task(":copyFabricToolchain").getOutcome());
        assertTrue(result.getOutput().contains("Configuration cache entry stored"), result::getOutput);
        try (var artifacts = Files.list(project.resolve("build/selected-toolchain"))) {
            assertEquals(List.of("mapping-io-0.7.1.jar", "tiny-remapper-0.15.0.jar"),
                    artifacts.map(path -> path.getFileName().toString()).sorted().toList());
        }
    }

    private static void module(Path project, String name, String version, boolean shadowed) throws IOException {
        Path versionDirectory = Files.createDirectories(project.resolve("repo/net/fabricmc").resolve(name).resolve(version));
        String base = name + "-" + version;
        String plain = base + ".jar";
        String variants = variant("runtimeElements", "external", plain);
        jar(versionDirectory.resolve(plain));
        if (shadowed) {
            String shadow = base + "-all.jar";
            jar(versionDirectory.resolve(shadow));
            variants += ",\n" + variant("shadowRuntimeElements", "shadowed", shadow);
        }
        Files.writeString(versionDirectory.resolve(base + ".module"), """
                {
                  "formatVersion": "1.1",
                  "component": {"group": "net.fabricmc", "module": "%s", "version": "%s",
                                "attributes": {"org.gradle.status": "release"}},
                  "variants": [%s]
                }
                """.formatted(name, version, variants));
    }

    private static String variant(String name, String bundling, String artifact) {
        return """
                {"name": "%s", "attributes": {"org.gradle.category": "library",
                    "org.gradle.usage": "java-runtime", "org.gradle.libraryelements": "jar",
                    "org.gradle.dependency.bundling": "%s"},
                 "files": [{"name": "%s", "url": "%s"}]}
                """.formatted(name, bundling, artifact, artifact);
    }

    private static void jar(Path path) throws IOException {
        try (var archive = new ZipOutputStream(Files.newOutputStream(path))) {
            archive.putNextEntry(new ZipEntry("variant.txt"));
            archive.write(1);
            archive.closeEntry();
        }
    }
}
