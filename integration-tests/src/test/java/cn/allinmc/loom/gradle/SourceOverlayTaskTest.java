package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SourceOverlayTaskTest {
    @Test
    @DisplayName("Source Overlay 任务应在执行阶段生成稳定 manifest 且不修改源目录")
    void sourceOverlayTaskResolvesAtExecution(@TempDir Path projectDir) throws IOException {
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                "pluginManagement { repositories { gradlePluginPortal() } }\n"
                        + "rootProject.name = 'overlay-fixture'\n");
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "plugins { id 'cn.allinmc.loom' }\n"
                        + "loom {\n"
                        + "    minecraft { version = '1.21.1' }\n"
                        + "    loaders { fabric() }\n"
                        + "    sources {\n"
                        + "        versionFamily = '1.21'\n"
                        + "        targetId = 'fabric-1.21.1'\n"
                        + "        shared('src/shared')\n"
                        + "        versioned('1.21', 'src/version/1.21')\n"
                        + "        versioned('1.20', 'src/version/missing')\n"
                        + "        loader('fabric', 'src/loader/fabric')\n"
                        + "        loader('forge', 'src/loader/missing')\n"
                        + "        target('fabric-1.21.1', 'src/target')\n"
                        + "        target('forge-1.21.1', 'src/target/missing')\n"
                        + "    }\n"
                        + "}\n"
                        + "tasks.named('loomResolveSources') {\n"
                        + "    manifestFile.set(layout.buildDirectory.file('sources-manifest.json'))\n"
                        + "}\n");
        Files.createDirectories(projectDir.resolve("src/version/1.21"));
        Files.createDirectories(projectDir.resolve("src/loader/fabric"));
        Path sharedFile = projectDir.resolve("src/shared/Foo.java");
        Path targetFile = projectDir.resolve("src/target/Foo.java");
        Files.createDirectories(sharedFile.getParent());
        Files.createDirectories(targetFile.getParent());
        Files.writeString(sharedFile, "class Foo {}\n");
        Files.writeString(targetFile, "class Foo { int target = 1; }\n");
        long sharedTime = Files.getLastModifiedTime(sharedFile).toMillis();

        BuildResult first = run(projectDir);
        Path manifestPath = projectDir.resolve("build/sources-manifest.json");
        String firstManifest = Files.readString(manifestPath);
        String firstSha = sha256(targetFile);
        assertTrue(first.getOutput().contains("Source Overlay 已解析"), "首跑应生成 manifest");
        assertTrue(firstManifest.contains("target"), "manifest 应记录目标层选中项");
        assertTrue(firstManifest.contains("\"layerOrder\""), "manifest 应记录固定层顺序");
        assertTrue(firstManifest.contains("shared:0"), "manifest 应记录 shadowed shared 根");
        assertTrue(firstManifest.contains(firstSha), "首个 manifest 应记录源文件 SHA-256");
        assertFalse(firstManifest.contains(projectDir.toString()), "manifest 不应包含机器绝对路径");

        Files.writeString(targetFile, "class Foo { int target = 2; }\n");
        long targetTimeAfterChange = Files.getLastModifiedTime(targetFile).toMillis();
        String secondSha = sha256(targetFile);
        BuildResult second = run(projectDir);
        String secondManifest = Files.readString(manifestPath);

        assertTrue(
                second.getOutput().contains("Reusing configuration cache.")
                        || second.getOutput().contains("Configuration cache entry reused."),
                "二跑应复用配置缓存");
        assertTrue(secondManifest.contains(secondSha), "源文件内容变化后 manifest 应记录新 SHA-256");
        assertFalse(secondManifest.contains(firstSha), "源文件内容变化后 manifest 不应保留旧 SHA-256");
        assertFalse(firstManifest.equals(secondManifest), "源文件内容变化后应生成新的 manifest 内容");
        assertEquals(sharedTime, Files.getLastModifiedTime(sharedFile).toMillis(), "shared 源文件时间戳不应变化");
        assertEquals(targetTimeAfterChange, Files.getLastModifiedTime(targetFile).toMillis(), "target 源文件时间戳不应变化");
    }

    @Test
    @DisplayName("匹配的缺失源根应在任务执行阶段返回稳定错误码")
    void missingMatchingRootFailsAtExecution(@TempDir Path projectDir) throws IOException {
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                "pluginManagement { repositories { gradlePluginPortal() } }\n"
                        + "rootProject.name = 'overlay-missing-fixture'\n");
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "plugins { id 'cn.allinmc.loom' }\n"
                        + "loom {\n"
                        + "    minecraft { version = '1.21.1' }\n"
                        + "    loaders { fabric() }\n"
                        + "    sources {\n"
                        + "        versionFamily = '1.21'\n"
                        + "        targetId = 'fabric-1.21.1'\n"
                        + "        target('fabric-1.21.1', 'src/missing')\n"
                        + "    }\n"
                        + "}\n");

        BuildResult result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments("loomResolveSources", "--configuration-cache", "--isolated-projects")
                .withPluginClasspath()
                .buildAndFail();

        assertTrue(result.getOutput().contains("AICL-OVERLAY-ROOT-MISSING"), "缺失根应返回稳定错误码");
    }

    private static String sha256(Path file) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("JDK 必须提供 SHA-256", exception);
        }
    }

    private static BuildResult run(Path projectDir) {
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments("loomResolveSources", "--configuration-cache", "--isolated-projects", "--stacktrace")
                .withPluginClasspath()
                .build();
    }
}
