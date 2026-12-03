package cn.allinmc.loom.gradle.internal.fabric;

import cn.allinmc.loom.gradle.FabricBuildSpec;
import cn.allinmc.loom.gradle.LoaderSpec;
import cn.allinmc.loom.gradle.MinecraftSpec;
import cn.allinmc.loom.gradle.internal.loom.LoomResolveSourcesTask;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;
import java.util.concurrent.Callable;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.attributes.Bundling;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;

/** 在配置阶段注册 Fabric 预览任务链，不参与执行期模型访问。 */
public final class FabricTaskRegistration {
    private static final String TARGET_TOKEN = "fabric-1-21-11";
    private static final String LOCAL = "local";
    private static final String REAL = "real";

    private final Project project;
    private final TaskContainer tasks;
    private final DirectoryProperty buildDirectory;
    private final Provider<String> workspaceId;
    private final FabricBuildSpec fabricBuild;
    private final MinecraftSpec minecraft;
    private final LoaderSpec loaders;

    private FabricTaskRegistration(
            Project project,
            DirectoryProperty buildDirectory,
            Provider<String> workspaceId,
            FabricBuildSpec fabricBuild,
            MinecraftSpec minecraft,
            LoaderSpec loaders) {
        this.project = project;
        this.tasks = project.getTasks();
        this.buildDirectory = buildDirectory;
        this.workspaceId = workspaceId;
        this.fabricBuild = fabricBuild;
        this.minecraft = minecraft;
        this.loaders = loaders;
    }

    public static void register(
            Project project, DirectoryProperty buildDirectory, Provider<String> workspaceId,
            FabricBuildSpec fabricBuild, MinecraftSpec minecraft, LoaderSpec loaders,
            TaskProvider<LoomResolveSourcesTask> resolveSources, Provider<Directory> overlayDirectory) {
        new FabricTaskRegistration(project, buildDirectory, workspaceId, fabricBuild, minecraft, loaders)
                .register(resolveSources, overlayDirectory);
    }

    private void register(TaskProvider<LoomResolveSourcesTask> resolveSources, Provider<Directory> overlayDirectory) {
        var toolchain = project.getConfigurations().maybeCreate("fabricToolchain");
        toolchain.setCanBeConsumed(false);
        toolchain.getAttributes().attribute(
                Bundling.BUNDLING_ATTRIBUTE, project.getObjects().named(Bundling.class, Bundling.EXTERNAL));
        project.getDependencies().add("fabricToolchain", "net.fabricmc:tiny-remapper:0.15.0");
        project.getDependencies().add("fabricToolchain", "net.fabricmc:mapping-io:0.7.1");
        boolean offline = project.getGradle().getStartParameter().isOffline();
        Provider<Boolean> enabled = fabricBuild.getEnabled();
        Provider<String> mode = fabricBuild.getMode();
        Provider<Boolean> local = enabled.zip(mode, (on, value) -> on && LOCAL.equals(value));
        Provider<Boolean> real = enabled.zip(mode, (on, value) -> on && REAL.equals(value));
        Provider<Boolean> needsPrepare = enabled.zip(mode, (on, value) -> on && !LOCAL.equals(value));
        Provider<String> sourceProblem = sourceProblem(mode);
        Provider<List<String>> directRoots = fabricBuild.getSourceRoots();
        Provider<Boolean> useOverlay = real.zip(sourceProblem, (on, problem) -> on && problem.isEmpty())
                .zip(directRoots, (allowed, roots) -> allowed && roots.isEmpty());
        Provider<Boolean> onlineSource = enabled.zip(sourceProblem, (on, problem) -> on && problem.isEmpty() && !offline);
        Provider<RegularFile> mappingLock = fabricBuild.getMappingLock();
        Provider<Boolean> remapToolNeeded = onlineSource.flatMap(on -> on
                ? mappingLock.map(lock -> Files.isRegularFile(lock.getAsFile().toPath(), LinkOption.NOFOLLOW_LINKS)).orElse(false)
                : local);

        Provider<Directory> workspace = buildDirectory.dir(workspaceId.map(id -> "allinmc-loom/fabric/" + id));
        Provider<Directory> sources = workspace.map(directory -> directory.dir("sources"));
        Provider<RegularFile> preparedFacts = sources.map(directory -> directory.file("sources.json"));
        Provider<RegularFile> preparedMappings = sources.map(directory -> directory.file("mappings.tiny"));
        Provider<Directory> preparedClasspath = sources.map(directory -> directory.dir("classpath"));
        Provider<RegularFile> compileOutput = workspace.map(directory -> directory.file("compile.jar"));
        Provider<RegularFile> remapOutput = workspace.map(directory -> directory.file("remap.jar"));
        Provider<RegularFile> remapResult = workspace.map(directory -> directory.file("remap-result.json"));
        Provider<RegularFile> packageOutput = workspace.map(directory -> directory.file("package.jar"));
        Provider<RegularFile> publishResult = workspace.map(directory -> directory.file("publish.json"));
        Provider<List<String>> targets = minecraft.getVersion()
                .zip(loaders.getIds(), (version, ids) -> List.of(version, String.join(",", ids)));
        Provider<String> toolchainIdentity = real.zip(fabricBuild.getCompilerRelease(), (official, release) -> official
                ? "toolchain:compiler-worker-" + release
                : "toolchain:compiler-" + release + "-worker-" + release + "-runtime-" + release);
        Provider<RegularFile> noFile = project.getProviders().provider(() -> null);
        Provider<Directory> noDirectory = project.getProviders().provider(() -> null);
        resolveSources.configure(task -> task.getSelectedDirectory().set(
                useOverlay.flatMap(on -> on ? overlayDirectory : noDirectory)));
        Provider<RegularFile> overlayManifest = useOverlay.flatMap(on -> on
                ? resolveSources.flatMap(LoomResolveSourcesTask::getManifestFile) : noFile);
        Provider<Directory> overlaySources = useOverlay.flatMap(on -> on
                ? resolveSources.flatMap(LoomResolveSourcesTask::getSelectedDirectory) : noDirectory);
        Provider<RegularFile> activeLock = onlineSource.flatMap(on -> on ? mappingLock : noFile);
        Provider<RegularFile> realFacts = real.flatMap(on -> on ? preparedFacts : noFile);
        Provider<RegularFile> realRemapResult = real.flatMap(on -> on ? remapResult : noFile);
        Provider<Directory> realClasspath = real.flatMap(on -> on ? preparedClasspath : noDirectory);

        tasks.register("loomUpdateFabricMappingLock", FabricUpdateMappingLockTask.class, task -> {
            task.setGroup("allinmc loom");
            task.setDescription("显式更新正式 Fabric 项目的映射锁");
            configureSourceTask(task, enabled, sourceProblem, offline);
            task.getMappingLock().set(activeLock);
        });
        TaskProvider<FabricPrepareTask> prepare = tasks.register("loomFabricPrepare", FabricPrepareTask.class, task -> {
            task.setGroup("allinmc loom");
            task.setDescription("验证正式 Fabric 映射锁并准备当前调用的输入");
            configureSourceTask(task, enabled, sourceProblem, offline);
            dependWhen(task, useOverlay, resolveSources);
            task.getMappingLock().set(activeLock);
            task.getOutputDirectory().set(onlineSource.flatMap(on -> on ? sources : noDirectory));
            configureWcpeCache(task, onlineSource);
        });
        Provider<RegularFile> declaredArtifact = fabricBuild.getInputArtifact();
        Provider<RegularFile> declaredMappings = fabricBuild.getMappingFile();
        Provider<List<String>> declaredClasspath = fabricBuild.getClasspath();
        Provider<RegularFile> localArtifact = local.flatMap(on -> on ? declaredArtifact : noFile);
        Provider<List<String>> localClasspath = local.zip(declaredClasspath, (on, paths) -> on ? paths : List.of());
        Provider<RegularFile> mappings = real.flatMap(on -> on ? preparedMappings : declaredMappings);
        TaskProvider<FabricCompileTask> compile = tasks.register("loomFabricCompile", FabricCompileTask.class, task -> {
            task.setGroup("allinmc loom");
            task.setDescription("编译 opt-in Fabric 预览目标");
            dependWhen(task, needsPrepare, prepare);
            configureEnabled(task, task.getFabricBuildEnabled(), enabled);
            task.getInputArtifact().set(localArtifact);
            task.getSourceFiles().from(directRoots);
            task.getOverlaySources().set(overlaySources);
            task.getOverlayManifest().set(overlayManifest);
            task.getClasspath().from(localClasspath);
            task.getPreparedClasspath().set(realClasspath);
            task.getPreparedSources().set(realFacts);
            task.getCompilerRelease().set(fabricBuild.getCompilerRelease());
            task.getCompilerArguments().set(fabricBuild.getCompilerArguments());
            task.getOutput().set(compileOutput);
        });
        TaskProvider<FabricRemapTask> remap = tasks.register("loomFabricRemap", FabricRemapTask.class, task -> {
            task.setGroup("allinmc loom");
            task.setDescription("重映射 opt-in Fabric 预览目标");
            dependWhen(task, enabled, compile);
            configureEnabled(task, task.getFabricBuildEnabled(), enabled);
            task.getInputArtifact().set(compileOutput);
            task.getMappingFile().set(mappings);
            task.getPreparedClasspath().set(realClasspath);
            task.getPreparedSources().set(realFacts);
            task.getTargetNamespace().set(fabricBuild.getTargetNamespace());
            // 配置缓存可能在输入快照之前实现依赖文件集合；无效目标不能触发工具解析。
            task.getToolchainClasspath().from(remapToolNeeded.map(on -> on ? toolchain : List.of()));
            task.getOutput().set(remapOutput);
            task.getResult().set(remapResult);
        });
        TaskProvider<FabricPackageTask> packageTask = tasks.register("loomFabricPackage", FabricPackageTask.class, task -> {
            task.setGroup("allinmc loom");
            task.setDescription("生成确定性 Fabric 预览 JAR");
            dependWhen(task, enabled, remap);
            configureEnabled(task, task.getFabricBuildEnabled(), enabled);
            task.getInputArtifact().set(remapOutput);
            task.getCompiledArtifact().set(real.flatMap(on -> on ? compileOutput : noFile));
            task.getPreparedSources().set(realFacts);
            task.getRemapFacts().set(realRemapResult);
            task.getRealMode().set(real);
            task.getTargetNamespace().set(fabricBuild.getTargetNamespace());
            task.getTargetToken().set(TARGET_TOKEN);
            task.getCompileIdentity().set("compile:loomFabricCompile");
            task.getRemapIdentity().set("remap:tiny-remapper-0.15.0");
            task.getMappingIdentity().set("mapping:tiny-v2");
            task.getOverlayIdentity().set("overlay:source-provider");
            task.getOverlayManifest().set(overlayManifest);
            task.getToolchainIdentity().set(toolchainIdentity);
            task.getStagingRoot().set(workspace);
            task.getOutput().set(packageOutput);
        });
        TaskProvider<FabricPublishTask> publish = tasks.register("loomFabricPublish", FabricPublishTask.class, task -> {
            task.setGroup("allinmc loom");
            task.setDescription("发布 opt-in Fabric 预览构件");
            dependWhen(task, enabled, packageTask);
            configureEnabled(task, task.getFabricBuildEnabled(), enabled);
            task.getInputArtifact().set(packageOutput);
            task.getPreparedSources().set(realFacts);
            task.getRemapFacts().set(realRemapResult);
            task.getRealMode().set(real);
            task.getTargetNamespace().set(fabricBuild.getTargetNamespace());
            task.getInvocationId().set(workspaceId);
            task.getTargetToken().set(TARGET_TOKEN);
            task.getToolchainIdentity().set(toolchainIdentity);
            task.getStorageRoot().set(fabricBuild.getPublicationRoot());
            task.getOverlayManifest().set(overlayManifest);
            task.getResult().set(publishResult);
        });
        Provider<Boolean> smokeEnabled = fabricBuild.getServerSmokeEnabled();
        // EULA 必须由用户事先准备；依赖图只观察声明的位置，不读取文件或调度其生产者。
        Provider<RegularFile> eula = fabricBuild.getServerEulaFile().getLocationOnly();
        Provider<Directory> publicationRoot = fabricBuild.getPublicationRoot();
        Provider<String> osName = project.getProviders().systemProperty("os.name").orElse("");
        Provider<String> serverProblem = enabled.zip(sourceProblem, (on, problem) -> on
                        ? problem : "服务端验收要求先启用正式 Fabric 构建")
                .zip(osName, (problem, os) -> "Linux".equalsIgnoreCase(os) ? problem : "服务端验收仅支持 Linux");
        Provider<Boolean> serverReady = smokeEnabled.zip(serverProblem, (on, problem) -> on && problem.isEmpty() && !offline)
                .zip(eula.map(file -> true).orElse(false), (allowed, declared) -> allowed && declared);
        Provider<Directory> runDirectory = workspace.map(directory -> directory.dir("server-smoke"));
        tasks.register("loomFabricRunServer", FabricRunServerTask.class, task -> {
            task.setGroup("allinmc loom");
            task.setDescription("使用本次已发布构件执行 Linux Fabric 服务端验收");
            // 显式在任务图计算时读取守门值；直接传入映射 Provider 可能只遍历其值来源。
            task.dependsOn((Callable<List<TaskProvider<?>>>) () -> serverReady.get() ? List.of(publish) : List.of());
            Property<Boolean> taskEnabled = task.getServerSmokeEnabled();
            taskEnabled.set(smokeEnabled);
            task.onlyIf("Fabric 服务端验收已显式启用", ignored -> taskEnabled.get());
            task.getSourceProblem().set(serverProblem);
            task.getOffline().set(offline);
            task.getEulaFile().set(serverReady.flatMap(on -> on ? eula : noFile));
            task.getSourcesDirectory().set(serverReady.flatMap(on -> on ? sources : noDirectory));
            task.getMappingLock().set(serverReady.flatMap(on -> on ? mappingLock : noFile));
            task.getPackageJar().set(serverReady.flatMap(on -> on ? packageOutput : noFile));
            task.getPublishResult().set(serverReady.flatMap(on -> on ? publishResult : noFile));
            task.getPublicationRoot().set(serverReady.flatMap(on -> on ? publicationRoot : noDirectory));
            task.getRunDirectory().set(serverReady.flatMap(on -> on ? runDirectory : noDirectory));
            task.getInvocationId().set(workspaceId);
            task.getTargetToken().set(TARGET_TOKEN);
        });
        tasks.register("loomBuildFabric", FabricBuildFabricTask.class, task -> {
            task.setGroup("allinmc loom");
            task.setDescription("执行 opt-in Fabric 预览任务链");
            dependWhen(task, enabled, publish);
            configureEnabled(task, task.getFabricBuildEnabled(), enabled);
            task.getDeclaredTargets().set(targets);
            task.getStepResults().from(compileOutput, remapOutput, packageOutput, publishResult);
        });
    }

    private Provider<String> sourceProblem(Provider<String> mode) {
        Provider<Boolean> target = minecraft.getVersion().orElse("")
                .zip(loaders.getIds(), (version, ids) -> "1.21.11".equals(version) && List.of("fabric").equals(ids));
        Provider<Boolean> compiler = fabricBuild.getCompilerRelease().zip(
                fabricBuild.getTargetNamespace(), (release, namespace) -> release == 21 && "intermediary".equals(namespace));
        Provider<Boolean> manualInputs = fabricBuild.getInputArtifact().map(file -> true).orElse(false)
                .zip(fabricBuild.getMappingFile().map(file -> true).orElse(false), (a, b) -> a || b)
                .zip(fabricBuild.getClasspath(), (present, classpath) -> present || !classpath.isEmpty());
        return mode.zip(target.zip(compiler, (compatibleTarget, compatibleCompiler) -> compatibleTarget && compatibleCompiler),
                        (value, compatible) -> REAL.equals(value) && compatible)
                .zip(manualInputs, (compatible, manual) -> {
                    if (!compatible) {
                        return "正式来源仅接受 mode=real、Minecraft 1.21.11、仅 Fabric、Java 21 与 intermediary 命名空间";
                    }
                    return manual ? "正式来源不接受手填 inputArtifact、mappingFile 或 classpath" : "";
                });
    }

    private void configureWcpeCache(FabricPrepareTask task, Provider<Boolean> onlineSource) {
        var providers = project.getProviders();
        Provider<Boolean> reuse = onlineSource.zip(providers.gradleProperty("loomWcpeCacheReuse").orElse(""),
                (online, optIn) -> online && "true".equals(optIn));
        // 空系统属性按未设置处理；非空原值的路径校验由引擎执行。
        Provider<String> override = providers.systemProperty("fabric.loom.cache.dir").orElse("");
        String gradleUserHome = project.getGradle().getGradleUserHomeDir().getPath();
        Provider<String> cacheDirectory = override.map(path -> path.isEmpty() ? null : path);
        Provider<String> defaultUserHome = override.map(path -> path.isEmpty() ? gradleUserHome : null);
        Provider<String> noPath = providers.provider(() -> null);
        task.getWcpeCacheDirectory().set(reuse.flatMap(on -> on ? cacheDirectory : noPath));
        task.getWcpeGradleUserHome().set(reuse.flatMap(on -> on ? defaultUserHome : noPath));
        task.getWcpeCacheDirectory().disallowChanges();
        task.getWcpeGradleUserHome().disallowChanges();
    }

    private static void configureSourceTask(
            FabricSourceTask task, Provider<Boolean> enabled, Provider<String> problem, boolean offline) {
        configureEnabled(task, task.getFabricBuildEnabled(), enabled);
        task.getSourceProblem().set(problem);
        task.getOffline().set(offline);
    }

    private static void configureEnabled(Task task, Property<Boolean> taskEnabled, Provider<Boolean> enabled) {
        taskEnabled.set(enabled);
        task.onlyIf("Fabric 构建已显式启用", ignored -> taskEnabled.get());
    }

    private static void dependWhen(Task task, Provider<Boolean> enabled, TaskProvider<?> dependency) {
        task.dependsOn(enabled.map(on -> on ? List.of(dependency) : List.of()));
    }
}
