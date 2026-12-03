package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KotlinDslTest {
    @Test
    @DisplayName("Kotlin DSL 应声明目标并完成配置缓存首跑与复用")
    void kotlinDslSupportsSnapshotValidationAndConfigurationCache(@TempDir Path projectDir)
            throws IOException {
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"),
                "pluginManagement { repositories { gradlePluginPortal() } }\n"
                        + "rootProject.name = \"kotlin-fixture\"\n");
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                "plugins { id(\"cn.allinmc.loom\") }\n"
                        + "loom {\n"
                        + "    minecraft { version = \"1.21.1\" }\n"
                        + "    loaders { fabric() }\n"
                        + "    execution {\n"
                        + "        parallel = true\n"
                        + "        maxWorkers = 8\n"
                        + "        maxProcesses = 3\n"
                        + "        maxLegacyProcesses = 1\n"
                        + "        failFast = false\n"
                        + "    }\n"
                        + "}\n");

        BuildResult firstResult = run(projectDir);
        BuildResult secondResult = run(projectDir);

        assertTrue(firstResult.getOutput().contains("DSL 校验通过：1 个目标"), "Kotlin DSL 首跑应完成快照校验");
        assertTrue(secondResult.getOutput().contains("DSL 校验通过：1 个目标"), "Kotlin DSL 二跑应完成快照校验");
        assertTrue(
                secondResult.getOutput().contains("Reusing configuration cache.")
                        || secondResult.getOutput().contains("Configuration cache entry reused."),
                "Kotlin DSL 二跑应复用配置缓存");
    }

    private static BuildResult run(Path projectDir) {
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments("loomValidate", "--configuration-cache", "--stacktrace")
                .withPluginClasspath()
                .build();
    }
}
