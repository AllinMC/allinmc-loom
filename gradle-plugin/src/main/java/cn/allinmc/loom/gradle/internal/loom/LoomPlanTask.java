package cn.allinmc.loom.gradle.internal.loom;

import cn.allinmc.loom.engine.BuildPlanBuilder;
import cn.allinmc.loom.engine.PlannerFixtureLoader;
import cn.allinmc.loom.model.BuildPlanResult;
import cn.allinmc.loom.model.PlannerDiagnostic;
import cn.allinmc.loom.model.PlannerRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.stream.Collectors;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 在任务执行阶段读取规划 fixture 并写出规范计划。 */
@DisableCachingByDefault(because = "计划包含调用级标识，当前不声明可复用缓存语义")
public abstract class LoomPlanTask extends DefaultTask {
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getInput();

    @OutputFile
    public abstract RegularFileProperty getOutput();

    @Input
    public abstract Property<String> getPlanId();

    @TaskAction
    public void writePlan() {
        Path temporary = null;
        try {
            Path input = getInput().get().getAsFile().toPath();
            Path output = getOutput().get().getAsFile().toPath();
            String planId = getPlanId().get();
            PlannerRequest request = PlannerFixtureLoader.load(input);
            BuildPlanResult result = BuildPlanBuilder.build(request, planId);
            if (result instanceof BuildPlanResult.Failure failure) {
                throw new GradleException(formatDiagnostics(failure.diagnostics()));
            }
            BuildPlanResult.Success success = (BuildPlanResult.Success) result;
            byte[] jsonBytes = success.plan().jsonBytes();
            Path parent = output.toAbsolutePath().getParent();
            if (parent == null) {
                throw new IOException("无法确定计划文件输出目录");
            }
            Files.createDirectories(parent);
            temporary = Files.createTempFile(parent, "allinmc-plan-", ".tmp");
            Files.write(temporary, jsonBytes);
            // 临时文件与目标同目录；无法原子发布时失败，不退回可能留下部分计划的写法。
            try {
                Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE);
            } catch (UnsupportedOperationException exception) {
                throw new IOException("输出文件系统不支持原子发布计划", exception);
            }
            temporary = null;
            getLogger().lifecycle("AllinMC Loom 计划已生成：{}", output);
        } catch (GradleException exception) {
            throw exception;
        } catch (IllegalArgumentException exception) {
            throw new GradleException(
                    "code=AICL-PLANNER-INPUT-INVALID field=planner.input message=" + exception.getMessage(),
                    exception);
        } catch (IOException exception) {
            throw new GradleException(
                    "code=AICL-PLANNER-OUTPUT-WRITE-FAILED field=planner.output message=无法写入计划文件："
                            + exception.getMessage(),
                    exception);
        } catch (RuntimeException exception) {
            throw new GradleException(
                    "code=AICL-PLANNER-EXECUTION-FAILED field=planner message=规划执行失败："
                            + exception.getMessage(),
                    exception);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException | SecurityException exception) {
                    getLogger().warn("无法清理计划临时文件：{}，原因：{}", temporary, exception.getMessage());
                }
            }
        }
    }

    private static String formatDiagnostics(List<PlannerDiagnostic> diagnostics) {
        return diagnostics.stream()
                .map(diagnostic -> "code=" + diagnostic.code().value()
                        + " field=" + diagnostic.fieldPath()
                        + " message=" + diagnostic.message())
                .collect(Collectors.joining(System.lineSeparator()));
    }
}
