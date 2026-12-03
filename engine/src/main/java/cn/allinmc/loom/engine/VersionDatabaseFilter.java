package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.database.DatabaseTargetSelection;
import cn.allinmc.loom.model.TargetQuery;
import cn.allinmc.loom.model.TargetSelection;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;

/** 只基于已加载快照执行确定性目标过滤。 */
public final class VersionDatabaseFilter {
    public TargetSelection select(VersionDatabaseSnapshot snapshot, TargetQuery query) {
        return DatabaseTargetSelection.select(snapshot, query);
    }
}
