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

class GroovyDslTest {
    @Test
    @DisplayName("Groovy DSL 应使用等价闭包语法完成快照校验")
    void groovyDslSupportsSnapshotValidation(@TempDir Path projectDir) throws IOException {
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                "pluginManagement { repositories { gradlePluginPortal() } }\n"
                        + "rootProject.name = 'groovy-fixture'\n");
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "plugins { id 'cn.allinmc.loom' }\n"
                        + "loom {\n"
                        + "    minecraft { version = '1.20.1' }\n"
                        + "    loaders { forge() }\n"
                        + "    execution {\n"
                        + "        parallel = true\n"
                        + "        maxWorkers = 4\n"
                        + "        maxProcesses = 2\n"
                        + "        maxLegacyProcesses = 1\n"
                        + "        failFast = false\n"
                        + "    }\n"
                        + "}\n");

        BuildResult result =
                GradleRunner.create()
                        .withProjectDir(projectDir.toFile())
                        .withArguments("loomValidate", "--configuration-cache", "--stacktrace")
                        .withPluginClasspath()
                        .build();

        assertTrue(result.getOutput().contains("DSL 校验通过：1 个目标"), "Groovy DSL 应完成快照校验");
    }
}
