package cn.allinmc.loom.gradle.internal.fabric;

import cn.allinmc.loom.engine.FabricExecutionTransport;
import cn.allinmc.loom.engine.FabricServerException;
import cn.allinmc.loom.engine.FabricServerPreparation;
import cn.allinmc.loom.engine.FabricServerRunner;
import cn.allinmc.loom.engine.JdkFabricExecutionTransport;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFile;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.LocalState;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.jvm.toolchain.JavaLanguageVersion;
import org.gradle.jvm.toolchain.JavaLauncher;
import org.gradle.jvm.toolchain.JavaToolchainService;
import org.gradle.work.DisableCachingByDefault;

/** 使用本次调用已发布的构件运行独立 Fabric 服务端验收。 */
@DisableCachingByDefault(because = "启动及停机证据不能从构建缓存恢复")
@UntrackedTask(because = "服务端验收必须实际运行，日志和报告属于独占的调用级目录")
public abstract class FabricRunServerTask extends DefaultTask {
    private static final int RUNTIME_JAVA = 21;

    @Inject
    public FabricRunServerTask() {
        getServerSmokeEnabled().convention(false);
        getSourceProblem().convention("");
        getOffline().convention(false);
    }

    @Inject
    protected abstract JavaToolchainService getJavaToolchainService();

    @Input
    public abstract Property<Boolean> getServerSmokeEnabled();

    @Input
    public abstract Property<String> getSourceProblem();

    @Input
    public abstract Property<Boolean> getOffline();

    @Input
    public abstract Property<String> getInvocationId();

    @Input
    public abstract Property<String> getTargetToken();

    // 文件内容、存在性和路径约束均由引擎执行期检查，保留稳定诊断。
    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getEulaFile();

    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract DirectoryProperty getSourcesDirectory();

    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getMappingLock();

    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getPackageJar();

    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getPublishResult();

    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract DirectoryProperty getPublicationRoot();

    // Gradle 不预创建本地状态目录本身，保证引擎可以独占创建并拒绝旧运行目录。
    @LocalState
    public abstract DirectoryProperty getRunDirectory();

    @TaskAction
    public final void runServer() {
        if (!getServerSmokeEnabled().get()) {
            return;
        }
        String problem = getSourceProblem().get();
        if (!problem.isEmpty()) {
            throw new GradleException("AICL-BACKEND-UNSUPPORTED: " + problem);
        }
        if (getOffline().get()) {
            throw new GradleException("AICL-FABRIC-OFFLINE: 服务端验收不支持离线模式，请使用联网构建");
        }
        RegularFile eula = getEulaFile().getOrNull();
        if (eula == null) {
            throw new GradleException("AICL-FABRIC-SERVER-EULA: 请显式声明用户准备的 serverEulaFile");
        }
        String invocationId = getInvocationId().get();
        String targetToken = getTargetToken().get();
        var request = new FabricServerPreparation.Request(
                getRunDirectory().get().getAsFile().toPath(),
                eula.getAsFile().toPath(),
                getSourcesDirectory().get().getAsFile().toPath(),
                getMappingLock().get().getAsFile().toPath(),
                getPackageJar().get().getAsFile().toPath(),
                getPublishResult().get().getAsFile().toPath(),
                getPublicationRoot().get().getAsFile().toPath(),
                invocationId,
                targetToken);
        JavaLauncher launcher = resolveLauncher();
        var metadata = launcher.getMetadata();
        var java = new FabricServerRunner.JavaIdentity(
                metadata.getLanguageVersion().asInt(), metadata.getVendor(), metadata.getJavaRuntimeVersion());
        try {
            var inputs = new FabricServerPreparation(createTransport()).prepare(request);
            new FabricServerRunner().run(
                    inputs, launcher.getExecutablePath().getAsFile().toPath(), java, invocationId, targetToken);
        } catch (FabricServerException exception) {
            throw new GradleException(exception.code() + ": " + exception.field() + ": " + exception.getMessage());
        }
    }

    private JavaLauncher resolveLauncher() {
        try {
            return getJavaToolchainService()
                    .launcherFor(spec -> spec.getLanguageVersion().set(JavaLanguageVersion.of(RUNTIME_JAVA)))
                    .get();
        } catch (RuntimeException exception) {
            // 工具链探测错误可含本机路径，不把细节写入任务诊断。
            throw new GradleException("AICL-FABRIC-SERVER-JAVA: 无法选择独立的 Java 21 运行时");
        }
    }

    protected FabricExecutionTransport createTransport() {
        return JdkFabricExecutionTransport.forOfficialArtifacts();
    }
}
