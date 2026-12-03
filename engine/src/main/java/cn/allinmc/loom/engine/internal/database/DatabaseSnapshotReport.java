package cn.allinmc.loom.engine.internal.database;

import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** 版本数据库验证任务输出的稳定摘要。 */
public final class DatabaseSnapshotReport {
    private DatabaseSnapshotReport() {
        // 仅提供摘要构造方法。
    }

    public static void write(Path output, VersionDatabaseSnapshot snapshot) throws IOException {
        Files.createDirectories(output.toAbsolutePath().getParent());
        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        mapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), from(snapshot));
    }

    public static Map<String, Object> from(VersionDatabaseSnapshot snapshot) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("schema", snapshot.schema());
        summary.put("snapshotId", snapshot.snapshotId());
        summary.put("contentSha256", snapshot.contentSha256());
        summary.put("recordCount", snapshot.records().size());
        summary.put("recordIds", snapshot.records().stream().map(record -> record.id()).toList());
        return summary;
    }
}
