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

class PluginApplicationTest {
    @Test
    @DisplayName("应用插件后应注册 loom 扩展并复用配置缓存")
    void pluginApplicationRegistersLoomExtension(@TempDir Path projectDir) throws IOException {
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                "pluginManagement { repositories { gradlePluginPortal() } }\n"
                        + "rootProject.name = 'fixture'\n");
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "plugins { id 'cn.allinmc.loom' }\n"
                        + "def loomExtensionRegistered = project.extensions.findByName('loom') != null\n"
                        + "tasks.register('verifyLoomExtension') {\n"
                        + "    doLast {\n"
                        + "        if (!loomExtensionRegistered) {\n"
                        + "            throw new GradleException('loom 扩展未注册')\n"
                        + "        }\n"
                        + "        println('loom 扩展已注册')\n"
                        + "    }\n"
                        + "}\n");

        BuildResult firstResult =
                GradleRunner.create()
                        .withProjectDir(projectDir.toFile())
                        .withArguments("verifyLoomExtension", "--configuration-cache", "--stacktrace")
                        .withPluginClasspath()
                        .build();
        BuildResult secondResult =
                GradleRunner.create()
                        .withProjectDir(projectDir.toFile())
                        .withArguments("verifyLoomExtension", "--configuration-cache", "--stacktrace")
                        .withPluginClasspath()
                        .build();

        assertTrue(firstResult.getOutput().contains("loom 扩展已注册"), "首跑应输出扩展注册成功信息");
        assertTrue(secondResult.getOutput().contains("loom 扩展已注册"), "二跑应保持扩展注册成功");
        assertTrue(
                secondResult.getOutput().contains("Reusing configuration cache.")
                        || secondResult.getOutput().contains("Configuration cache entry reused."),
                "二跑应明确复用配置缓存");
    }
}
