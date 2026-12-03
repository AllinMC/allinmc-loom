package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.planner.DagFragments;
import cn.allinmc.loom.model.BuildDagResult;
import cn.allinmc.loom.model.PlannerRequest;

/** 从规划请求构建内存图，仅通过校验器发布结果。 */
public final class BuildDagBuilder {
    private BuildDagBuilder() {
    }

    public static BuildDagResult build(PlannerRequest request) {
        var draft = DagFragments.prepare(request);
        return BuildDagValidator.validate(draft.context(), draft.nodes(), draft.edges());
    }
}
