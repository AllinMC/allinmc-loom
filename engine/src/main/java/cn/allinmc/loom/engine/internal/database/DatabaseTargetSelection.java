package cn.allinmc.loom.engine.internal.database;

import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.TargetQuery;
import cn.allinmc.loom.model.TargetSelection;
import cn.allinmc.loom.model.TargetSkipReason;
import cn.allinmc.loom.model.TargetSkipReasonCode;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import cn.allinmc.loom.model.VersionRecord;
import java.util.ArrayList;
import java.util.List;

/** 只基于已加载快照执行确定性目标过滤。 */
public final class DatabaseTargetSelection {
    private DatabaseTargetSelection() {
    }

    public static TargetSelection select(VersionDatabaseSnapshot snapshot, TargetQuery query) {
        List<VersionRecord> candidates = snapshot.records().stream()
                .filter(record -> query.minecraft() == null || query.minecraft().equals(record.minecraft()))
                .toList();
        List<TargetSkipReason> skipped = new ArrayList<>();
        List<VersionRecord> matches = new ArrayList<>();

        if (candidates.isEmpty()) {
            skipped.add(new TargetSkipReason(
                    TargetSkipReasonCode.TARGET_NOT_FOUND,
                    query.targetId(),
                    "/records",
                    "没有匹配的 Minecraft 目标记录"));
            return new TargetSelection(matches, skipped);
        }

        for (VersionRecord record : candidates) {
            String targetId = record.id();
            if (query.loader() != null && query.loader() != record.loader()) {
                skipped.add(new TargetSkipReason(
                        TargetSkipReasonCode.LOADER_MISMATCH,
                        targetId,
                        "/records/" + targetId + "/loader",
                        "Loader 与查询条件不匹配"));
                continue;
            }
            if (!query.allowedStatuses().isEmpty() && !query.allowedStatuses().contains(record.status())) {
                skipped.add(new TargetSkipReason(
                        TargetSkipReasonCode.STATUS_NOT_ALLOWED,
                        targetId,
                        "/records/" + targetId + "/status",
                        "目标状态不在允许集合中"));
                continue;
            }
            if (!query.allowUnverified() && record.status() == DatabaseStatus.UNVERIFIED) {
                skipped.add(new TargetSkipReason(
                        TargetSkipReasonCode.UNVERIFIED_TARGET,
                        targetId,
                        "/records/" + targetId + "/status",
                        "目标仍处于 unverified 状态"));
                continue;
            }
            if (query.maxHostJava() != null && record.java().hostMin() > query.maxHostJava()) {
                skipped.add(new TargetSkipReason(
                        TargetSkipReasonCode.JAVA_REQUIREMENT_UNMET,
                        targetId,
                        "/records/" + targetId + "/java/hostMin",
                        "目标要求的 Gradle 主机 Java 高于查询上限"));
                continue;
            }
            matches.add(record);
        }
        return new TargetSelection(matches, skipped);
    }
}
