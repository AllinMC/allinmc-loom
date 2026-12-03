package cn.allinmc.loom.model;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** 已校验且按记录 ID 稳定排序的版本数据库快照。 */
public record VersionDatabaseSnapshot(
        int schema,
        String snapshotId,
        String generatedAt,
        String parserVersion,
        String contentSha256,
        List<VersionRecord> records) {
    public VersionDatabaseSnapshot {
        Objects.requireNonNull(snapshotId, "snapshotId");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Objects.requireNonNull(parserVersion, "parserVersion");
        Objects.requireNonNull(contentSha256, "contentSha256");
        records = records.stream()
                .sorted(Comparator.comparing(VersionRecord::id))
                .toList();
    }
}
