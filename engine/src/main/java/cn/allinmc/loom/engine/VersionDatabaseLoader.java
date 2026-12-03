package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.database.DatabaseSnapshotReader;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;

/** 从本地 UTF-8 JSON 和摘要文件加载不可变版本数据库。 */
public final class VersionDatabaseLoader {
    private final DatabaseSnapshotReader reader;

    public VersionDatabaseLoader(Path schemaPath) {
        this(new DatabaseSnapshotReader(schemaPath));
    }

    static VersionDatabaseLoader forLocalSchema(JsonNode localSchema) {
        return new VersionDatabaseLoader(DatabaseSnapshotReader.forLocalSchema(localSchema));
    }

    private VersionDatabaseLoader(DatabaseSnapshotReader reader) {
        this.reader = reader;
    }

    public VersionDatabaseSnapshot load(Path snapshotPath, Path digestPath) {
        return reader.load(snapshotPath, digestPath);
    }
}
