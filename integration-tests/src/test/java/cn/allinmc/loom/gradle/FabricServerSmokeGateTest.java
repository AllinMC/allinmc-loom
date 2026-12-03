package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(OS.LINUX)
@DisplayName("正式 Fabric 服务端固定任务与执行守门")
class FabricServerSmokeGateTest {
    @Test
    @DisplayName("固定任务无需开启即可发现，运行默认关闭且不声明 EULA 文件")
    void fixedTaskIsDiscoverableAndDisabledByDefault(@TempDir Path project) throws IOException {
        writeProject(project, "1.21.11", "real", "", """
                assert !loom.fabricBuild.serverSmokeEnabled.get()
                assert !loom.fabricBuild.serverEulaFile.present
                """);

        BuildResult tasks = runner(project, "tasks", "--all", "--offline").build();
        assertTrue(tasks.getOutput().contains("loomFabricRunServer"), tasks::getOutput);
        BuildResult disabled = runner(project, "loomFabricRunServer", "--offline").build();
        assertOutcome(disabled, TaskOutcome.SKIPPED);
        assertNoPublication(disabled);
        assertNoOutputs(project);
    }

    @Test
    @DisplayName("普通 build、check、Fabric 发布和 fixture 不调度服务端任务")
    void ordinaryGraphsNeverScheduleServer(@TempDir Path project) throws IOException {
        writeProject(project, "1.21.11", "real", "serverSmokeEnabled = true\nserverEulaFile = file('absent.txt')", "");
        BuildResult result = runner(project, "build", "check", "loomBuildFabric", "loomBuildFixture", "--dry-run", "--offline")
                .build();

        assertTrue(result.getOutput().contains(":loomFabricPublish SKIPPED"), result::getOutput);
        assertTrue(result.getOutput().contains(":loomBuildFixture SKIPPED"), result::getOutput);
        assertFalse(result.getOutput().contains(":loomFabricRunServer"), result::getOutput);
        assertNoOutputs(project);
    }

    @Test
    @DisplayName("合法服务端 dry-run 只排定同项目发布链而不写出工作区")
    void validDryRunSchedulesCurrentPublicationWithoutActions(@TempDir Path project) throws IOException {
        writeProject(project, "1.21.11", "real", "serverSmokeEnabled = true\nserverEulaFile = file('absent.txt')", "");
        GradleRunner dryRun = runner(project, "loomFabricRunServer", "--dry-run");
        BuildResult first = dryRun.build();
        assertTrue(first.getOutput().contains("Configuration cache entry stored"), first::getOutput);
        BuildResult reused = dryRun.build();
        assertTrue(reused.getOutput().contains("Reusing configuration cache"), reused::getOutput);

        for (BuildResult result : List.of(first, reused)) {
            String output = result.getOutput();
            int publish = output.indexOf(":loomFabricPublish SKIPPED");
            assertTrue(publish >= 0 && publish < output.indexOf(":loomFabricRunServer SKIPPED"), result::getOutput);
            assertFalse(output.contains(":loomUpdateFabricMappingLock"), result::getOutput);
        }
        assertNoOutputs(project);
    }

    @Test
    @DisplayName("无效目标不解析工具链、不调度准备或发布")
    void unsupportedTargetFailsBeforePublication(@TempDir Path project) throws IOException {
        writeProject(project, "1.21.10", "real", "serverSmokeEnabled = true\nserverEulaFile = file('absent.txt')", "");

        BuildResult result = runner(project, "loomFabricRunServer").buildAndFail();
        assertOutcome(result, TaskOutcome.FAILED);
        assertTrue(result.getOutput().contains("AICL-BACKEND-UNSUPPORTED"), result::getOutput);
        assertNoPublication(result);
        assertNoOutputs(project);
    }

    @Test
    @DisplayName("显式开启但未声明 EULA 文件不调度准备或发布")
    void missingEulaDeclarationFailsBeforePublication(@TempDir Path project) throws IOException {
        writeProject(project, "1.21.11", "real", "serverSmokeEnabled = true", "");

        BuildResult result = runner(project, "loomFabricRunServer").buildAndFail();
        assertOutcome(result, TaskOutcome.FAILED);
        assertTrue(result.getOutput().contains("AICL-FABRIC-SERVER-EULA"), result::getOutput);
        assertNoPublication(result);
        assertNoOutputs(project);
    }

    @Test
    @DisplayName("离线直接请求服务端复用既有诊断且不调度准备或发布")
    void offlineRejectsServerBeforePublication(@TempDir Path project) throws IOException {
        writeProject(project, "1.21.11", "real", "serverSmokeEnabled = true\nserverEulaFile = file('absent.txt')", "");

        BuildResult result = runner(project, "loomFabricRunServer", "--offline").buildAndFail();
        assertOutcome(result, TaskOutcome.FAILED);
        assertTrue(result.getOutput().contains("AICL-FABRIC-OFFLINE"), result::getOutput);
        assertNoPublication(result);
        assertNoOutputs(project);
    }

    private static GradleRunner runner(Path project, String... requested) {
        List<String> arguments = new ArrayList<>(List.of(requested));
        arguments.addAll(List.of("--console=plain", "--no-build-cache", "--configuration-cache", "--max-workers=2"));
        return GradleRunner.create()
                .withProjectDir(project.toFile())
                .withPluginClasspath()
                .withArguments(arguments);
    }

    private static void writeProject(Path project, String mc, String mode, String smokeSettings, String checks)
            throws IOException {
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'fabric-server-guards'\n");
        Files.writeString(project.resolve("gradle.properties"), "org.gradle.java.installations.auto-download=false\n");
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'base'; id 'cn.allinmc.loom' }
                loom {
                    minecraft { version = '%s' }
                    loaders { fabric() }
                    fabricBuild {
                        enabled = true
                        mode = '%s'
                        compilerRelease = 21
                        targetNamespace = 'intermediary'
                        sourceRoots = [file('unused-sources').path]
                        %s
                    }
                }
                %s
                """.formatted(mc, mode, smokeSettings, checks) + FabricTestToolchain.offlineDependenciesScript());
    }

    private static void assertOutcome(BuildResult result, TaskOutcome expected) {
        BuildTask task = result.task(":loomFabricRunServer");
        assertNotNull(task, result::getOutput);
        assertEquals(expected, task.getOutcome(), result::getOutput);
    }

    private static void assertNoPublication(BuildResult result) {
        assertNull(result.task(":loomFabricPrepare"), result::getOutput);
        assertNull(result.task(":loomFabricPublish"), result::getOutput);
    }

    private static void assertNoOutputs(Path project) {
        assertFalse(Files.exists(project.resolve("build/allinmc-loom")), "未执行的服务端和构件任务不得创建工作区");
    }
}
