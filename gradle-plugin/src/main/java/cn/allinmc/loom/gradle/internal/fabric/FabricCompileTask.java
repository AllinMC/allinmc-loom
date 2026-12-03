package cn.allinmc.loom.gradle.internal.fabric;

import cn.allinmc.loom.engine.FabricSourcePreparation;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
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

/** 使用独立 Java 工具链 Worker 编译 Fabric 源文件。 */
@DisableCachingByDefault(because = "编译产物属于调用级工作区，尚未定义跨调用缓存身份")
public abstract class FabricCompileTask extends DefaultTask {
    @Inject
    protected abstract WorkerExecutor getWorkerExecutor();

    @Inject
    protected abstract JavaToolchainService getJavaToolchainService();

    @Input
    public abstract Property<Boolean> getFabricBuildEnabled();

    @Optional
    @InputFile
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getInputArtifact();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSourceFiles();

    @Classpath
    public abstract ConfigurableFileCollection getClasspath();

    @Optional
    @InputFile
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getPreparedSources();

    @Optional
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getPreparedClasspath();

    @Optional
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getOverlaySources();

    @Optional
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getOverlayManifest();

    @Input
    public abstract Property<Integer> getCompilerRelease();

    @Input
    public abstract ListProperty<String> getCompilerArguments();

    @OutputFile
    public abstract RegularFileProperty getOutput();

    @TaskAction
    public void compile() {
        if (!getFabricBuildEnabled().get()) {
            return;
        }
        File prepared = getPreparedSources().getAsFile().getOrNull();
        boolean real = prepared != null;
        int compilerRelease = getCompilerRelease().get();
        List<String> arguments = getCompilerArguments().get();
        if (real && (compilerRelease != 21 || !arguments.isEmpty())) {
            throw new IllegalArgumentException("AICL-FABRIC-COMPILE-OPTIONS: 正式编译只允许 Java 21 和内置 javac 参数");
        }
        List<String> sourceRoots = getSourceFiles().getFiles().stream()
                .map(file -> file.toPath().toAbsolutePath().normalize().toString())
                .toList();
        File overlaySources = getOverlaySources().getAsFile().getOrNull();
        File overlayManifest = getOverlayManifest().getAsFile().getOrNull();
        if ((overlaySources == null) != (overlayManifest == null)
                || (overlaySources != null && (!real || !sourceRoots.isEmpty()))) {
            throw new IllegalArgumentException("AICL-FABRIC-COMPILE-OVERLAY: 选中目录与清单必须成对提供，仅正式编译可用且不能与直接源根共存");
        }
        File preparedClasspath = getPreparedClasspath().getAsFile().getOrNull();
        if (real != (preparedClasspath != null)) {
            throw new IllegalArgumentException("AICL-FABRIC-COMPILE-CLASSPATH: 准备报告与类路径目录必须同时设置");
        }
        List<Path> localClasspath = new ArrayList<>(getClasspath().getFiles().stream().map(File::toPath).toList());
        if (getInputArtifact().isPresent()) {
            localClasspath.add(getInputArtifact().getAsFile().get().toPath());
        }
        if (real && !localClasspath.isEmpty()) {
            throw new IllegalArgumentException("AICL-FABRIC-COMPILE-CLASSPATH: 正式编译不允许额外类路径");
        }
        List<Path> verifiedClasspath = real
                ? FabricSourcePreparation.verifyClasspathDirectory(prepared.toPath(), preparedClasspath.toPath())
                : localClasspath;
        List<String> classpath = verifiedClasspath.stream()
                .map(path -> path.toAbsolutePath().normalize().toString()).toList();
        JavaLauncher launcher = getJavaToolchainService()
                .launcherFor(spec -> spec.getLanguageVersion().set(JavaLanguageVersion.of(compilerRelease)))
                .get();
        WorkQueue queue = getWorkerExecutor().processIsolation(spec ->
                spec.getForkOptions().setExecutable(launcher.getExecutablePath().getAsFile()));
        queue.submit(FabricCompileWorkAction.class, parameters -> {
            parameters.getSourceRoots().set(sourceRoots);
            if (overlaySources != null) {
                parameters.getOverlaySources().set(overlaySources.toPath().toAbsolutePath().normalize().toString());
                parameters.getOverlayManifest().set(overlayManifest.toPath().toAbsolutePath().normalize().toString());
            }
            parameters.getClasspath().set(classpath);
            parameters.getCompilerRelease().set(compilerRelease);
            parameters.getCompilerArguments().set(arguments);
            parameters.getReal().set(real);
            parameters.getOutput().fileValue(getOutput().getAsFile().get());
        });
    }
}
