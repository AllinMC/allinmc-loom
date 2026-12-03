package cn.allinmc.loom.engine.internal.planner;

import static cn.allinmc.loom.model.PlannerDiagnosticCode.BACKEND_CAPABILITY_MISSING;
import static cn.allinmc.loom.model.PlannerDiagnosticCode.PLAN_CROSS_TARGET_DEPENDENCY;
import static cn.allinmc.loom.model.PlannerDiagnosticCode.PLAN_EDGE_UNKNOWN;
import static cn.allinmc.loom.model.PlannerDiagnosticCode.PLAN_IDENTITY_MISMATCH;
import static cn.allinmc.loom.model.PlannerDiagnosticCode.PLAN_NODE_DUPLICATE;
import static cn.allinmc.loom.model.PlannerDiagnosticCode.PLAN_PREREQUISITE_MISSING;

import cn.allinmc.loom.model.BuildDag;
import cn.allinmc.loom.model.BuildDagContext;
import cn.allinmc.loom.model.BuildDagContext.TargetPlan;
import cn.allinmc.loom.model.BuildDagResult;
import cn.allinmc.loom.model.BuildEdge;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildNodeType;
import cn.allinmc.loom.model.PlannerDiagnostic;
import cn.allinmc.loom.model.PlannerDiagnosticCode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 对提交的内存图独立核对身份、直接依赖和环；只有全部通过才能发布图。 */
public final class DagValidation {
    private static final Comparator<BuildEdge> EDGE_ORDER = Comparator.comparing(BuildEdge::from)
            .thenComparing(BuildEdge::to).thenComparing(BuildEdge::reason);

    private final Map<BuildNode.Target, TargetPlan> plans = new HashMap<>();
    private final Set<String> submittedIds = new HashSet<>();
    private final Map<String, BuildNode> verified = new TreeMap<>();
    private final Set<BuildEdge> requiredEdges = new HashSet<>();
    private final Set<PlannerDiagnostic> errors = new HashSet<>();

    private DagValidation() {
    }

    public static BuildDagResult validate(BuildDagContext context, List<BuildNode> rawNodes, List<BuildEdge> rawEdges) {
        var check = new DagValidation();
        check.indexPlans(context);
        check.checkNodes(rawNodes);
        check.checkExpectations();
        var edges = check.checkEdges(rawEdges);
        var order = DagTopology.order(check.verified, edges);
        check.errors.addAll(order.diagnostics());
        if (!check.errors.isEmpty()) {
            var diagnostics = new ArrayList<>(context.diagnostics());
            diagnostics.addAll(check.errors);
            return new BuildDagResult.Failure(diagnostics);
        }
        return new BuildDagResult.Success(new VerifiedDag(List.copyOf(check.verified.values()), edges,
                order.ids(), context.diagnostics()));
    }

    private void indexPlans(BuildDagContext context) {
        var ambiguous = new HashSet<BuildNode.Target>();
        for (var plan : context.targets()) {
            var target = plan.target();
            var types = plan.expectedTypes();
            String path = "targets." + DagRules.nodeId(target, BuildNodeType.RESOLVE_DATABASE);
            if (plans.putIfAbsent(target, plan) != null) {
                ambiguous.add(target);
                error(PLAN_IDENTITY_MISMATCH, target.displayId(), path, "上下文重复声明同一目标元组");
            }
            if (!context.database().equals(plan.inputs().database())) {
                error(PLAN_IDENTITY_MISMATCH, target.displayId(), path + ".inputs.database", "目标数据库与图数据库不一致");
            }
            for (var base : DagRules.BASE_TYPES) {
                if (!types.contains(base)) {
                    error(PLAN_PREREQUISITE_MISSING, target.displayId(), path + ".expectedTypes." + base,
                            "目标上下文缺少基础节点 " + base);
                }
            }
            if (target.backendId() == null && !DagRules.BASE_TYPES.containsAll(types)) {
                error(BACKEND_CAPABILITY_MISSING, target.displayId(), path + ".expectedTypes", "无后端的目标只能声明基础节点");
            }
            if (types.contains(BuildNodeType.REMAP) != plan.remapRequired()) {
                error(BACKEND_CAPABILITY_MISSING, target.displayId(), path + ".remapRequired", "重映射要求与期望的 REMAP 节点不一致");
            }
        }
        // 不以第一份或最后一份重复声明为准，否则诊断会随输入顺序改变。
        ambiguous.forEach(plans::remove);
    }

    private void checkNodes(List<BuildNode> rawNodes) {
        var ambiguous = new HashSet<String>();
        for (var node : rawNodes) {
            if (node == null) {
                error(PLAN_IDENTITY_MISMATCH, "graph", "nodes", "提交的节点为空");
            } else if (!submittedIds.add(node.id())) {
                ambiguous.add(node.id());
                error(PLAN_NODE_DUPLICATE, "graph", "nodes." + node.id(), "重复的节点 ID：" + node.id());
            }
        }
        for (var node : rawNodes) {
            if (node == null) {
                continue;
            }
            var plan = plans.get(node.target());
            String owner = plan == null ? "graph" : plan.target().displayId();
            String path = "nodes." + node.id();
            boolean identityMatches = plan != null && owner.equals(node.targetId()) && plan.inputs().equals(node.inputs())
                    && DagRules.nodeId(node.target(), node.type()).equals(node.id());
            if (!identityMatches) {
                error(PLAN_IDENTITY_MISMATCH, owner, path, "节点 ID、目标或具名输入与上下文不符：" + node.id());
            }
            if (plan != null && !plan.expectedTypes().contains(node.type())) {
                error(BACKEND_CAPABILITY_MISSING, owner, path + ".type", "目标未授权节点类型 " + node.type());
            } else if (identityMatches && !ambiguous.contains(node.id())) {
                verified.put(node.id(), node);
            }
        }
    }

    private void checkExpectations() {
        for (var plan : plans.values()) {
            var target = plan.target();
            var types = plan.expectedTypes();
            for (var type : types) {
                String id = DagRules.nodeId(target, type);
                var node = verified.get(id);
                if (node == null || !target.equals(node.target()) || type != node.type()) {
                    error(PLAN_PREREQUISITE_MISSING, target.displayId(), "nodes." + id, "缺少可核实的期望节点 " + type);
                }
                for (var predecessor : DagRules.predecessors(type, types, plan.remapRequired())) {
                    if (!types.contains(predecessor)) {
                        error(PLAN_PREREQUISITE_MISSING, target.displayId(), "nodes." + id + ".predecessors." + predecessor,
                                "目标上下文未声明 " + type + " 的直接前置 " + predecessor);
                    } else {
                        requiredEdges.add(new BuildEdge(DagRules.nodeId(target, predecessor), id,
                                DagRules.reason(predecessor, type)));
                    }
                }
            }
        }
    }

    private List<BuildEdge> checkEdges(List<BuildEdge> rawEdges) {
        var submitted = new HashSet<BuildEdge>();
        var topology = new ArrayList<BuildEdge>();
        for (var edge : rawEdges) {
            if (edge == null) {
                error(PLAN_EDGE_UNKNOWN, "graph", "edges", "提交的边为空");
                continue;
            }
            String path = "edges." + edge.from() + "->" + edge.to();
            if (!submitted.add(edge)) {
                error(PLAN_IDENTITY_MISMATCH, "graph", path, "重复提交直接边：" + edge.reason());
                continue;
            }
            var from = verified.get(edge.from());
            var to = verified.get(edge.to());
            if (!submittedIds.contains(edge.from()) || !submittedIds.contains(edge.to())) {
                error(PLAN_EDGE_UNKNOWN, "graph", path, "直接边的端点不存在：" + edge.from() + " → " + edge.to());
            } else if (from != null && to != null) {
                if (!from.target().equals(to.target())) {
                    error(PLAN_CROSS_TARGET_DEPENDENCY, "graph", path, "直接边跨越不同目标元组");
                    continue;
                }
                if (!requiredEdges.contains(edge)) {
                    error(PLAN_IDENTITY_MISMATCH, to.targetId(), path, "无此直接依赖规则或原因不符：" + edge.reason());
                }
                // 拓扑只取可靠的端点关系，非法反向边也可能形成需要独立报告的环。
                topology.add(edge);
            }
        }
        for (var edge : requiredEdges) {
            var to = verified.get(edge.to());
            if (to != null && verified.containsKey(edge.from()) && !submitted.contains(edge)) {
                error(PLAN_PREREQUISITE_MISSING, to.targetId(), "edges." + edge.from() + "->" + edge.to(),
                        "缺少必需直接边：" + edge.reason());
            }
        }
        return topology.stream().sorted(EDGE_ORDER).toList();
    }

    private void error(PlannerDiagnosticCode code, String target, String path, String message) {
        errors.add(new PlannerDiagnostic(code, target, path, message));
    }

    private record VerifiedDag(List<BuildNode> nodes, List<BuildEdge> edges, List<String> topologicalOrder,
                               List<PlannerDiagnostic> diagnostics) implements BuildDag {
    }
}
