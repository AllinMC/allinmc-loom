package cn.allinmc.loom.model;

import java.util.EnumSet;
import java.util.Set;

/** 版本数据库目标过滤条件。 */
public record TargetQuery(
        String minecraft,
        LoaderId loader,
        Set<DatabaseStatus> allowedStatuses,
        boolean allowUnverified,
        Integer maxHostJava) {
    public TargetQuery {
        allowedStatuses = allowedStatuses == null || allowedStatuses.isEmpty()
                ? Set.of()
                : Set.copyOf(EnumSet.copyOf(allowedStatuses));
    }

    public String targetId() {
        return minecraft == null ? "<any>" : minecraft + (loader == null ? "" : ":" + loader.value());
    }
}
