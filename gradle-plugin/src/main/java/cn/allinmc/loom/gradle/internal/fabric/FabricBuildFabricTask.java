package cn.allinmc.loom.gradle.internal.fabric;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** Fabric 预览任务链的固定聚合节点。 */
@DisableCachingByDefault(because = "聚合当前调用的正式 Fabric 节点结果")
public abstract class FabricBuildFabricTask extends DefaultTask {
    @Input
    public abstract Property<Boolean> getFabricBuildEnabled();

    @Input
    public abstract ListProperty<String> getDeclaredTargets();

    @InputFiles
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract ConfigurableFileCollection getStepResults();

    private static final Pattern STATUS_FIELD = Pattern.compile("\\\"status\\\"\\s*:\\s*\\\"([^\\\"]*)\\\"");

    @TaskAction
    public void summarize() {
        if (!getFabricBuildEnabled().get()) {
            return;
        }
        List<String> targets = getDeclaredTargets().getOrElse(List.of());
        if (targets.isEmpty()) {
            throw failure("目标声明为空");
        }
        Map<String, Path> results = declaredResults();
        requireRegular(results, "compile.jar", "compile 输出");
        requireRegular(results, "remap.jar", "remap 输出");
        requireRegular(results, "package.jar", "package 输出");
        Path publish = requireRegular(results, "publish.json", "publish 输出");
        verifyCommitted(publish);
    }

    private Map<String, Path> declaredResults() {
        Map<String, Path> results = new LinkedHashMap<>();
        for (var file : getStepResults().getFiles()) {
            Path path = file.toPath().toAbsolutePath().normalize();
            String name = path.getFileName().toString();
            if (results.put(name, path) != null) {
                throw failure("步骤结果文件名重复: " + name);
            }
        }
        return results;
    }

    private static Path requireRegular(Map<String, Path> results, String fileName, String step) {
        Path path = results.get(fileName);
        if (path == null) {
            throw failure("缺少 " + step + "文件: " + fileName);
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw failure(step + "不是普通文件: " + fileName);
        }
        return path;
    }

    private static void verifyCommitted(Path publish) {
        final String json;
        try {
            json = Files.readString(publish, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw failure("publish 结果无法读取: publish.json", exception);
        }
        Matcher matcher = STATUS_FIELD.matcher(json);
        if (!matcher.find() || !"COMMITTED".equals(matcher.group(1))) {
            throw failure("publish.json 的 status 必须为 COMMITTED");
        }
    }

    private static GradleException failure(String message) {
        return new GradleException("AICL-FABRIC-BUILD-AGGREGATE: " + message);
    }

    private static GradleException failure(String message, Exception cause) {
        return new GradleException("AICL-FABRIC-BUILD-AGGREGATE: " + message, cause);
    }
}
