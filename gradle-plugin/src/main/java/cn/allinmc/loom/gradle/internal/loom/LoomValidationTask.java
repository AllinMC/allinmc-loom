package cn.allinmc.loom.gradle.internal.loom;

import cn.allinmc.loom.engine.MappingLockWorkflow;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 在任务边界校验 DSL 并只读重放映射锁。 */
@DisableCachingByDefault(because = "校验任务只报告声明值，不产生可复用输出")
public abstract class LoomValidationTask extends AbstractLoomMappingTask {
    @TaskAction
    public void validateDsl() {
        var snapshot = buildSnapshot();
        MappingLockWorkflow.validate(
                projectDirectoryPath(),
                snapshot,
                fixtureCatalogPathOrNull(),
                databaseSnapshotPath(),
                databaseDigestPath(),
                databaseSchemaPath());
        getLogger().lifecycle("AllinMC Loom DSL 校验通过：{} 个目标", snapshot.targets().size());
    }
}
