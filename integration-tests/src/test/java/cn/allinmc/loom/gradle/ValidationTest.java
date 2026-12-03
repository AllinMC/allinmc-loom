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

class ValidationTest {
    @Test
    @DisplayName("缺少 Minecraft 版本应返回稳定错误码和字段路径")
    void missingMinecraftVersionIsRejected(@TempDir Path projectDir) throws IOException {
        BuildResult result = runFailure(projectDir, "loom { loaders { fabric() } }\n");

        assertValidation(result, "AICL-MINECRAFT-VERSION-MISSING", "loom.minecraft.version");
    }

    @Test
    @DisplayName("重复目标应返回稳定错误码和字段路径")
    void duplicateTargetIsRejected(@TempDir Path projectDir) throws IOException {
        BuildResult result =
                runFailure(
                        projectDir,
                        "loom {\n"
                                + "    minecraft { version = '1.21.1' }\n"
                                + "    loaders { fabric(); fabric() }\n"
                                + "}\n");

        assertValidation(result, "AICL-TARGET-DUPLICATE", "loom.loaders[1]");
    }

    @Test
    @DisplayName("非法 Loader 应返回稳定错误码和字段路径")
    void invalidLoaderIsRejected(@TempDir Path projectDir) throws IOException {
        BuildResult result =
                runFailure(
                        projectDir,
                        "loom {\n"
                                + "    minecraft { version = '1.21.1' }\n"
                                + "    loaders { loader('quilt') }\n"
                                + "}\n");

        assertValidation(result, "AICL-LOADER-ID-INVALID", "loom.loaders[0]");
    }

    @Test
    @DisplayName("maxWorkers 为零应返回稳定错误码和字段路径")
    void invalidMaxWorkersIsRejected(@TempDir Path projectDir) throws IOException {
        BuildResult result =
                runFailure(
                        projectDir,
                        "loom {\n"
                                + "    minecraft { version = '1.21.1' }\n"
                                + "    loaders { fabric() }\n"
                                + "    execution { maxWorkers = 0 }\n"
                                + "}\n");

        assertValidation(result, "AICL-EXECUTION-CONCURRENCY-INVALID", "loom.execution.maxWorkers");
    }

    @Test
    @DisplayName("maxProcesses 为零应返回稳定错误码和字段路径")
    void invalidMaxProcessesIsRejected(@TempDir Path projectDir) throws IOException {
        BuildResult result =
                runFailure(
                        projectDir,
                        "loom {\n"
                                + "    minecraft { version = '1.21.1' }\n"
                                + "    loaders { fabric() }\n"
                                + "    execution { maxProcesses = 0 }\n"
                                + "}\n");

        assertValidation(result, "AICL-EXECUTION-CONCURRENCY-INVALID", "loom.execution.maxProcesses");
    }

    @Test
    @DisplayName("maxLegacyProcesses 为零应返回稳定错误码和字段路径")
    void invalidMaxLegacyProcessesIsRejected(@TempDir Path projectDir) throws IOException {
        BuildResult result =
                runFailure(
                        projectDir,
                        "loom {\n"
                                + "    minecraft { version = '1.21.1' }\n"
                                + "    loaders { fabric() }\n"
                                + "    execution { maxLegacyProcesses = 0 }\n"
                                + "}\n");

        assertValidation(
                result,
                "AICL-EXECUTION-CONCURRENCY-INVALID",
                "loom.execution.maxLegacyProcesses");
    }

    private static BuildResult runFailure(Path projectDir, String loomBlock) throws IOException {
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                "pluginManagement { repositories { gradlePluginPortal() } }\n"
                        + "rootProject.name = 'validation-fixture'\n");
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "plugins { id 'cn.allinmc.loom' }\n" + loomBlock);
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments("loomValidate", "--configuration-cache", "--stacktrace")
                .withPluginClasspath()
                .buildAndFail();
    }

    private static void assertValidation(BuildResult result, String errorCode, String fieldPath) {
        assertTrue(result.getOutput().contains(errorCode), "失败输出应包含稳定错误码");
        assertTrue(result.getOutput().contains(fieldPath), "失败输出应包含字段路径");
    }
}
