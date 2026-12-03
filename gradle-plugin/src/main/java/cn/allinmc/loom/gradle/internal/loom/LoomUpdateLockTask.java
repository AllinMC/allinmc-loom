package cn.allinmc.loom.gradle.internal.loom;

import cn.allinmc.loom.engine.MappingLockWorkflow;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.work.DisableCachingByDefault;

/** 显式重新选择并发布项目自己的映射锁文件。 */
@DisableCachingByDefault(because = "显式更新用户配置文件，不具备构建缓存语义")
@UntrackedTask(because = "用户映射锁不是 Gradle 构建产物，不能由缓存恢复或 clean 删除")
public abstract class LoomUpdateLockTask extends AbstractLoomMappingTask {
    @TaskAction
    public void updateLock() {
        var snapshot = buildSnapshot();
        MappingLockWorkflow.update(
                projectDirectoryPath(),
                snapshot,
                fixtureCatalogPathOrNull(),
                databaseSnapshotPath(),
                databaseDigestPath(),
                databaseSchemaPath());
        getLogger().lifecycle("AllinMC Loom 映射锁已更新");
    }
}
