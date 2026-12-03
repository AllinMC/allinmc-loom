package cn.allinmc.loom.gradle.internal.loom;

import cn.allinmc.loom.engine.VersionDatabaseLoader;
import cn.allinmc.loom.engine.VersionDatabaseSummary;
import java.io.IOException;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 在任务执行阶段校验本地版本数据库并写出摘要。 */
@DisableCachingByDefault(because = "数据库验证结果依赖显式本地输入，Phase 2 暂不声明可复用缓存语义")
public abstract class LoomValidateDatabaseTask extends DefaultTask {
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getSnapshotFile();

    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getDigestFile();

    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getSchemaFile();

    @OutputFile
    public abstract RegularFileProperty getSummaryFile();

    @TaskAction
    public void validateDatabase() {
        VersionDatabaseLoader loader = new VersionDatabaseLoader(getSchemaFile().get().getAsFile().toPath());
        var snapshot = loader.load(
                getSnapshotFile().get().getAsFile().toPath(),
                getDigestFile().get().getAsFile().toPath());
        try {
            VersionDatabaseSummary.write(getSummaryFile().get().getAsFile().toPath(), snapshot);
        } catch (IOException exception) {
            throw new IllegalStateException("无法写入版本数据库摘要：" + exception.getMessage(), exception);
        }
        getLogger().lifecycle("AllinMC Loom 版本数据库校验通过：{} 条记录", snapshot.records().size());
    }
}
