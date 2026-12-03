package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DatabaseTaskTest {
    @Test
    @DisplayName("数据库验证和显式更新任务应使用本地输入并复用配置缓存")
    void databaseTasksValidateLocalFixtureAndReuseConfigurationCache(@TempDir Path projectDir)
            throws IOException {
        prepareProject(projectDir);
        copyResource("/fixtures/target.schema.json", projectDir.resolve("schemas/target.schema.json"));

        var firstResult = runner(projectDir, "loomValidateDatabase").build();
        var secondResult = runner(projectDir, "loomValidateDatabase").build();
        var updateFirstResult = runner(projectDir, "loomUpdateDatabase").build();
        var updateSecondResult = runner(projectDir, "loomUpdateDatabase").build();

        assertTrue(firstResult.getOutput().contains("版本数据库校验通过：1 条记录"), "首跑应验证本地 fixture");
        assertTrue(
                secondResult.getOutput().contains("Reusing configuration cache.")
                        || secondResult.getOutput().contains("Configuration cache entry reused."),
                "二跑应复用配置缓存");
        assertTrue(updateFirstResult.getOutput().contains("本地版本数据库已更新"), "首次更新应完成本地复制");
        assertTrue(updateSecondResult.getOutput().contains("本地版本数据库已更新"), "二次更新应完成本地复制");
        try (var directories = Files.list(projectDir.resolve("build/allinmc-loom/database"))) {
            var workspaceDirectories = directories.filter(Files::isDirectory).toList();
            assertEquals(2, workspaceDirectories.size(), "两次更新应使用两个独立工作区");
            for (Path directory : workspaceDirectories) {
                assertTrue(Files.exists(directory.resolve("database.json")), "独立工作区应包含快照");
                assertTrue(Files.exists(directory.resolve("database.json.sha256")), "独立工作区应包含摘要");
            }
        }
    }

    @Test
    @DisplayName("消费者缺少默认路径的目标 Schema 时数据库校验应失败")
    void validationRejectsMissingConsumerDefaultSchema(@TempDir Path projectDir) throws IOException {
        prepareProject(projectDir);
        copyResource("/fixtures/target.schema.json", projectDir.resolve("target.schema.json"));

        var result = runner(projectDir, "loomValidateDatabase").buildAndFail();

        var task = result.task(":loomValidateDatabase");
        assertNotNull(task, "应尝试执行数据库校验任务");
        assertEquals(TaskOutcome.FAILED, task.getOutcome(), "不得回退到 classpath 或消费者根目录下的同名文件");
        String output = result.getOutput().replace('\\', '/');
        assertTrue(
                output.contains("property 'schemaFile'") && output.contains("which doesn't exist"),
                "失败原因应是 Schema 输入文件缺失");
        assertTrue(output.contains(projectDir.getFileName() + "/schemas/target.schema.json"),
                "默认 Schema 应相对于消费者项目目录解析");
    }

    @Test
    @DisplayName("消费者显式配置目标 Schema 后不应要求默认位置存在")
    void validationAcceptsExplicitSchemaWhenDefaultIsMissing(@TempDir Path projectDir) throws IOException {
        prepareProject(projectDir);
        copyResource("/fixtures/target.schema.json", projectDir.resolve("inputs/custom-target.json"));
        Files.writeString(projectDir.resolve("build.gradle"), """
                plugins { id 'cn.allinmc.loom' }
                loom {
                    database {
                        schema.set(layout.projectDirectory.file('inputs/custom-target.json'))
                    }
                }
                """);

        var result = runner(projectDir, "loomValidateDatabase").build();

        assertTrue(result.getOutput().contains("版本数据库校验通过：1 条记录"), "应使用消费者显式配置的 Schema");
    }

    private static void prepareProject(Path projectDir) throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'database-fixture'\n");
        Files.writeString(projectDir.resolve("build.gradle"), "plugins { id 'cn.allinmc.loom' }\n");
        copyResource("/fixtures/version-database.json", projectDir.resolve("gradle/allinmc-loom.database.json"));
        copyResource(
                "/fixtures/version-database.json.sha256",
                projectDir.resolve("gradle/allinmc-loom.database.json.sha256"));
    }

    private static GradleRunner runner(Path projectDir, String task) {
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(task, "--offline", "--configuration-cache", "--stacktrace")
                .withPluginClasspath();
    }

    private static void copyResource(String resource, Path target) throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        try (InputStream input = DatabaseTaskTest.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("找不到测试资源：" + resource);
            }
            Files.copy(input, target);
        }
    }
}
