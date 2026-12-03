package cn.allinmc.loom.gradle.internal.fabric;

import cn.allinmc.loom.engine.FabricArtifactVerifier;
import cn.allinmc.loom.engine.FabricSourcePreparation;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.jvm.toolchain.JavaLanguageVersion;
import org.gradle.jvm.toolchain.JavaLauncher;
import org.gradle.jvm.toolchain.JavaToolchainService;
import org.gradle.work.DisableCachingByDefault;
import org.gradle.workers.WorkQueue;
import org.gradle.workers.WorkerExecutor;

/** 使用受控映射和类路径执行 Fabric 重映射。 */
@DisableCachingByDefault(because = "输出属于调用级工作区，结果包含 Worker 进程审计信息")
public abstract class FabricRemapTask extends DefaultTask {
    @Inject
    protected abstract WorkerExecutor getWorkerExecutor();

    @Inject
    protected abstract JavaToolchainService getJavaToolchainService();

    @Input
    public abstract Property<Boolean> getFabricBuildEnabled();

    @InputFile
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getInputArtifact();

    @InputFile
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getMappingFile();

    @Input
    public abstract Property<String> getTargetNamespace();

    @Classpath
    public abstract ConfigurableFileCollection getToolchainClasspath();

    @Optional
    @InputFile
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getPreparedSources();

    @Optional
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getPreparedClasspath();

    @OutputFile
    public abstract RegularFileProperty getOutput();

    @OutputFile
    public abstract RegularFileProperty getResult();

    @TaskAction
    public void remap() {
        if (!getFabricBuildEnabled().get()) {
            return;
        }
        File prepared = getPreparedSources().getAsFile().getOrNull();
        File input = getInputArtifact().getAsFile().get();
        File mapping = getMappingFile().getAsFile().get();
        String namespace = getTargetNamespace().get();
        boolean real = prepared != null;
        if (!(real ? "intermediary" : "named").equals(namespace)) {
            throw new IllegalArgumentException("AICL-FABRIC-REMAP-NAMESPACE: 当前模式不支持请求的目标命名空间");
        }
        File preparedClasspath = getPreparedClasspath().getAsFile().getOrNull();
        if (real != (preparedClasspath != null)) {
            throw new IllegalArgumentException("AICL-FABRIC-REMAP-CLASSPATH: 准备报告与类路径目录必须同时设置");
        }
        String mappingSha256 = real ? verifyMapping(prepared.toPath(), mapping.toPath()) : null;
        List<Path> classpath = real ? FabricSourcePreparation.verifyClasspathDirectory(
                prepared.toPath(), preparedClasspath.toPath()) : List.of();
        if (classpath.contains(input.toPath().toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("AICL-FABRIC-REMAP-CLASSPATH: 模组输入不得进入游戏和库类路径");
        }
        List<String> workerClasspath = classpath.stream().map(Path::toString).toList();
        File javaExecutable = real ? java21Executable() : null;
        WorkQueue queue = getWorkerExecutor().processIsolation(spec -> {
            spec.getClasspath().from(getToolchainClasspath());
            if (javaExecutable != null) {
                spec.getForkOptions().setExecutable(javaExecutable);
                // 正式 Worker 需要读取游戏与库的完整继承层级；堆上限不影响 Gradle 宿主。
                spec.getForkOptions().setMaxHeapSize("1024m");
            }
        });
        queue.submit(FabricRemapWorkAction.class, parameters -> {
            parameters.getInput().fileValue(input);
            parameters.getMappings().fileValue(mapping);
            parameters.getOutput().fileValue(getOutput().getAsFile().get());
            parameters.getResult().fileValue(getResult().getAsFile().get());
            parameters.getHostPid().set(ProcessHandle.current().pid());
            parameters.getNamespace().set(namespace);
            parameters.getClasspath().set(workerClasspath);
            if (mappingSha256 != null) {
                parameters.getExpectedMappingSha256().set(mappingSha256);
            }
        });
    }

    private static String verifyMapping(Path prepared, Path mapping) {
        String expected = FabricSourcePreparation.readFacts(prepared).mappingSha256();
        try {
            if (!expected.equals(FabricArtifactVerifier.sha256(mapping))) {
                throw new IllegalArgumentException("AICL-FABRIC-REMAP-MAPPING: Tiny 映射摘要与准备报告不一致");
            }
            return expected;
        } catch (IOException exception) {
            throw new IllegalStateException("AICL-FABRIC-REMAP-MAPPING: 无法读取 Tiny 映射", exception);
        }
    }

    private File java21Executable() {
        JavaLauncher launcher = getJavaToolchainService()
                .launcherFor(spec -> spec.getLanguageVersion().set(JavaLanguageVersion.of(21)))
                .get();
        return launcher.getExecutablePath().getAsFile();
    }
}
