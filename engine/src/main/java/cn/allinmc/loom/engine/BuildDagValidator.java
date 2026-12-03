package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.planner.DagValidation;
import cn.allinmc.loom.model.BuildDagContext;
import cn.allinmc.loom.model.BuildDagResult;
import cn.allinmc.loom.model.BuildEdge;
import cn.allinmc.loom.model.BuildNode;
import java.util.List;

/** 独立校验候选图，只有全部约束满足才能发布。 */
public final class BuildDagValidator {
    private BuildDagValidator() {
    }

    public static BuildDagResult validate(BuildDagContext context, List<BuildNode> rawNodes, List<BuildEdge> rawEdges) {
        return DagValidation.validate(context, rawNodes, rawEdges);
    }
}
