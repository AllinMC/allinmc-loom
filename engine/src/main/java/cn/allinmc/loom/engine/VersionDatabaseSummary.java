package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.database.DatabaseSnapshotReport;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/** 版本数据库验证任务输出的稳定摘要。 */
public final class VersionDatabaseSummary {
    private VersionDatabaseSummary() {
    }

    public static void write(Path output, VersionDatabaseSnapshot snapshot) throws IOException {
        DatabaseSnapshotReport.write(output, snapshot);
    }

    public static Map<String, Object> from(VersionDatabaseSnapshot snapshot) {
        return DatabaseSnapshotReport.from(snapshot);
    }
}
