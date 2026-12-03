package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.path.PathSyntax;
import cn.allinmc.loom.engine.internal.planner.DagFragments;
import cn.allinmc.loom.model.BuildDagResult;
import cn.allinmc.loom.model.BuildPlanResult;
import cn.allinmc.loom.model.PlannerRequest;

/** 从一次目标解析构建计划，仅对通过整图校验的结果生成规范 JSON。 */
public final class BuildPlanBuilder {
    private static final int MAX_PLAN_ID_LENGTH = 128;

    private BuildPlanBuilder() {
    }

    /** 调用标识只用于标记本次计划，不参与内容身份计算。 */
    public static BuildPlanResult build(PlannerRequest request, String planId) {
        if (!isPlanId(planId)) {
            throw new IllegalArgumentException("planId 必须符合 [A-Za-z0-9][A-Za-z0-9._-]{0,127}");
        }
        var draft = DagFragments.prepare(request);
        return assemble(request, planId, draft);
    }

    static boolean isPlanId(String planId) {
        if (planId == null || planId.isEmpty() || planId.length() > MAX_PLAN_ID_LENGTH
                || !PathSyntax.isAsciiAlphanumeric(planId.charAt(0))) {
            return false;
        }
        for (int index = 1; index < planId.length(); index++) {
            char value = planId.charAt(index);
            if (!PathSyntax.isAsciiAlphanumeric(value) && value != '.' && value != '_' && value != '-') {
                return false;
            }
        }
        return true;
    }

    static BuildPlanResult assemble(PlannerRequest request, String planId, DagFragments.Draft draft) {
        var result = BuildDagValidator.validate(draft.context(), draft.nodes(), draft.edges());
        if (result instanceof BuildDagResult.Failure failure) {
            return new BuildPlanResult.Failure(BuildPlanJson.portableDiagnostics(failure.diagnostics()));
        }
        var success = (BuildDagResult.Success) result;
        return new BuildPlanResult.Success(BuildPlanJson.write(request, planId, draft, success.dag()));
    }
}
