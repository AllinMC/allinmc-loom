package cn.allinmc.loom.model;

import java.util.List;

/** 版本数据库查询的匹配记录与结构化跳过结果。 */
public record TargetSelection(List<VersionRecord> matches, List<TargetSkipReason> skipped) {
    public TargetSelection {
        matches = List.copyOf(matches);
        skipped = List.copyOf(skipped);
    }
}
