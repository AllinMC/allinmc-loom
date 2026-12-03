package cn.allinmc.loom.engine.internal.planner;

import cn.allinmc.loom.model.BuildDagContext;
import cn.allinmc.loom.model.BuildEdge;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildNodeType;
import cn.allinmc.loom.model.PlannerDiagnostic;
import cn.allinmc.loom.model.PlannerDiagnosticCode;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.PlannerResolution;
import cn.allinmc.loom.model.ResolvedTarget;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 先逐目标核对声明，再将被接纳的目标展开为待验证的节点和边。 */
public final class DagFragments {
    private DagFragments() {
    }

    /** 原始图及其生成依据；保留同一次解析结果，不从节点反推跳过或排除的目标。 */
    public record Draft(BuildDagContext context, List<BuildNode> nodes, List<BuildEdge> edges,
            PlannerResolution resolution, List<ExcludedTarget> excludedTargets) {
        public Draft {
            Objects.requireNonNull(context, "context");
            nodes = List.copyOf(nodes);
            edges = List.copyOf(edges);
            Objects.requireNonNull(resolution, "resolution");
            excludedTargets = List.copyOf(excludedTargets);
        }
    }

    /** 只记录使该目标无法展开的声明错误，不包含解析阶段的告警。 */
    public record ExcludedTarget(BuildNode.Target target, List<PlannerDiagnostic> diagnostics) {
        public ExcludedTarget {
            Objects.requireNonNull(target, "target");
            diagnostics = List.copyOf(diagnostics);
        }
    }

    public static Draft prepare(PlannerRequest request) {
        var resolution = TargetResolution.resolve(request);
        var snapshot = request.database();
        var database = new BuildNode.Database(snapshot.schema(), snapshot.snapshotId(), snapshot.contentSha256());
        var diagnostics = new ArrayList<>(resolution.diagnostics());
        var plans = new ArrayList<BuildDagContext.TargetPlan>();
        var excludedTargets = new ArrayList<ExcludedTarget>();
        for (var resolved : resolution.resolvedTargets()) {
            collectPlan(resolved, database, plans, diagnostics, excludedTargets);
        }
        var nodes = new ArrayList<BuildNode>();
        var edges = new ArrayList<BuildEdge>();
        for (var plan : plans) {
            expand(plan, nodes, edges);
        }
        return new Draft(new BuildDagContext(database, plans, diagnostics), nodes, edges, resolution, excludedTargets);
    }

    /** 构图和计划投影使用同一完整目标元组，不拆解显示标识或后端配置字符串。 */
    public static BuildNode.Target targetOf(ResolvedTarget resolved) {
        var identity = resolved.identity();
        var backend = resolved.backend();
        return new BuildNode.Target(resolved.recordId(), identity.minecraftVersion(), identity.loaderId(),
                identity.loaderVersion(), backend == null ? null : backend.backendId(),
                backend == null ? null : backend.profileVersion(), identity.mappingIdentity());
    }

    private static void collectPlan(ResolvedTarget resolved, BuildNode.Database database,
            List<BuildDagContext.TargetPlan> plans, List<PlannerDiagnostic> diagnostics,
            List<ExcludedTarget> excludedTargets) {
        var target = targetOf(resolved);
        var backend = resolved.backend();
        boolean remap = backend != null && backend.remapRequired();
        Set<String> declarations = backend == null ? Set.of() : backend.plannedNodeTypes();
        var errors = new ArrayList<PlannerDiagnostic>();
        var types = declaredTypes(target.displayId(), declarations, remap, errors);
        if (errors.isEmpty()) {
            checkPrerequisites(target.displayId(), types, remap, errors);
        }
        if (!errors.isEmpty()) {
            diagnostics.addAll(errors);
            excludedTargets.add(new ExcludedTarget(target, errors));
            return;
        }
        var inputs = new BuildNode.Inputs(database, resolved.overlay().contentSha256(),
                resolved.versionRecord().java(), resolved.javaAvailability());
        plans.add(new BuildDagContext.TargetPlan(target, inputs, types, remap));
    }

    private static Set<BuildNodeType> declaredTypes(String targetId, Set<String> declarations, boolean remap,
            List<PlannerDiagnostic> errors) {
        var types = EnumSet.copyOf(DagRules.BASE_TYPES);
        for (String declaration : declarations) {
            try {
                types.add(BuildNodeType.valueOf(asciiUppercase(declaration)));
            } catch (IllegalArgumentException exception) {
                errors.add(new PlannerDiagnostic(PlannerDiagnosticCode.BACKEND_CAPABILITY_MISSING, targetId,
                        "backend.plannedNodeTypes." + declaration, "后端声明了未知节点类型：" + declaration));
            }
        }
        if (!remap) {
            types.remove(BuildNodeType.REMAP);
        } else if (!types.contains(BuildNodeType.REMAP)) {
            errors.add(new PlannerDiagnostic(PlannerDiagnosticCode.BACKEND_CAPABILITY_MISSING, targetId,
                    "backend.plannedNodeTypes.REMAP", "此目标需要重映射，但后端未声明 REMAP 节点"));
        }
        return types;
    }

    private static String asciiUppercase(String declaration) {
        char[] chars = declaration.toCharArray();
        for (int index = 0; index < chars.length; index++) {
            if (chars[index] >= 'a' && chars[index] <= 'z') {
                chars[index] -= 'a' - 'A';
            }
        }
        return new String(chars);
    }

    private static void checkPrerequisites(String targetId, Set<BuildNodeType> types, boolean remap,
            List<PlannerDiagnostic> errors) {
        for (var type : types) {
            for (var predecessor : DagRules.predecessors(type, types, remap)) {
                if (!types.contains(predecessor)) {
                    errors.add(new PlannerDiagnostic(PlannerDiagnosticCode.PLAN_PREREQUISITE_MISSING, targetId,
                            "backend.plannedNodeTypes." + type.name(),
                            "声明节点 " + type.name() + " 缺少直接前置：" + predecessor.name()));
                }
            }
        }
    }

    private static void expand(BuildDagContext.TargetPlan plan, List<BuildNode> nodes, List<BuildEdge> edges) {
        // 地址表只在本目标内使用，避免按可能相同的显示标识借用其他目标的节点。
        var ids = new EnumMap<BuildNodeType, String>(BuildNodeType.class);
        for (var type : plan.expectedTypes()) {
            String id = DagRules.nodeId(plan.target(), type);
            ids.put(type, id);
            nodes.add(new BuildNode(id, plan.target().displayId(), plan.target(), type, plan.inputs()));
        }
        for (var type : plan.expectedTypes()) {
            for (var predecessor : DagRules.predecessors(type, plan.expectedTypes(), plan.remapRequired())) {
                edges.add(new BuildEdge(ids.get(predecessor), ids.get(type), DagRules.reason(predecessor, type)));
            }
        }
    }
}
