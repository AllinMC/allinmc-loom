package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.planner.TargetResolution;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.PlannerResolution;

/** 只消费内存快照和显式能力的纯目标解析器。 */
public final class PlannerTargetResolver {
    public PlannerResolution resolve(PlannerRequest request) {
        return TargetResolution.resolve(request);
    }
}
