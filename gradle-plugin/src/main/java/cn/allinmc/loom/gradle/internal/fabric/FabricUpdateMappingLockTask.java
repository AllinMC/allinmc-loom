package cn.allinmc.loom.gradle.internal.fabric;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.work.DisableCachingByDefault;

/** 只在用户显式请求时解析并写入正式 Fabric 映射锁。 */
@DisableCachingByDefault(because = "显式更新项目映射锁，必须重新核验远程来源")
@UntrackedTask(because = "项目映射锁由引擎原子替换，不是 Gradle 的可清理构建产物")
public abstract class FabricUpdateMappingLockTask extends FabricSourceTask {
    @Internal
    public abstract RegularFileProperty getMappingLock();

    @TaskAction
    public void update() {
        if (!sourceAccessAllowed()) {
            return;
        }
        getWorkerExecutor().noIsolation().submit(FabricSourceWorkAction.class, parameters -> {
            parameters.getRefreshLock().set(true);
            parameters.getMappingLock().set(getMappingLock());
        });
    }
}
