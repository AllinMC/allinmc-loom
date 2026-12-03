package cn.allinmc.loom.gradle.internal.fabric;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 按正式锁准备当前调用的编译和重映射输入。 */
@DisableCachingByDefault(because = "按调用获取并验证正式来源，输出不会跨调用缓存")
public abstract class FabricPrepareTask extends FabricSourceTask {
    private final Property<String> wcpeCacheDirectory;
    private final Property<String> wcpeGradleUserHome;

    // 保留无参构造，不要求现有任务子类实现新的抽象方法。
    public FabricPrepareTask() {
        ObjectFactory objects = getProject().getObjects();
        this.wcpeCacheDirectory = objects.property(String.class);
        this.wcpeGradleUserHome = objects.property(String.class);
    }

    @Input
    @Optional
    public Property<String> getWcpeCacheDirectory() {
        return wcpeCacheDirectory;
    }

    @Input
    @Optional
    public Property<String> getWcpeGradleUserHome() {
        return wcpeGradleUserHome;
    }

    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getMappingLock();

    @OutputDirectory
    @Optional
    public abstract DirectoryProperty getOutputDirectory();

    @TaskAction
    public void prepare() {
        if (!sourceAccessAllowed()) {
            return;
        }
        File lock = getMappingLock().get().getAsFile();
        if (Files.notExists(lock.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new GradleException("AICL-FABRIC-LOCK-MISSING: 缺少正式 Fabric 映射锁，请先运行 loomUpdateFabricMappingLock");
        }
        File output = getOutputDirectory().get().getAsFile();
        String cacheDirectory = getWcpeCacheDirectory().getOrNull();
        String gradleUserHome = getWcpeGradleUserHome().getOrNull();
        getWorkerExecutor().noIsolation().submit(FabricSourceWorkAction.Prepare.class, parameters -> {
            parameters.getMappingLock().fileValue(lock);
            parameters.getOutputDirectory().fileValue(output);
            parameters.getWcpeCacheDirectory().set(cacheDirectory);
            parameters.getWcpeGradleUserHome().set(gradleUserHome);
        });
    }
}
