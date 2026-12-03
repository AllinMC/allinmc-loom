package cn.allinmc.loom.engine.internal.fixture;

import cn.allinmc.loom.engine.FixtureExecutionException;
import cn.allinmc.loom.engine.FixtureTargetSlot;
import cn.allinmc.loom.engine.internal.planner.DagRules;
import cn.allinmc.loom.engine.internal.planner.PlanFields;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildNodeType;
import cn.allinmc.loom.model.LoaderId;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 从已验形的计划文档绑定槽位、节点和实际直接前置。 */
public final class FixturePlanBinding<N> {
    private static final String REQUESTED_TARGETS = "/content/requestedTargets";
    private static final String RESOLVED_TARGETS = "/content/resolvedTargets";
    private static final String EXCLUDED_TARGETS = "/content/excludedTargets";
    private static final String NODES = "/content/nodes";
    private static final String EDGES = "/content/edges";
    private static final String TOPOLOGY = "/content/topologicalOrder";
    private static final Map<BuildNodeType, Set<BuildNodeType>> STATIC_PREDECESSORS = staticPredecessorTypes();

    private final List<FixtureTargetSlot> slots;
    private final Map<NodeKey, N> nodes;
    private final Map<N, List<N>> predecessors;

    private FixturePlanBinding(List<FixtureTargetSlot> slots, Map<NodeKey, PlanNode> nodes,
            Map<PlanNode, List<PlanNode>> predecessors, NodeFactory<N> factory) {
        this.slots = List.copyOf(slots);
        var boundByKey = new HashMap<NodeKey, N>();
        var boundByNode = new HashMap<PlanNode, N>();
        nodes.forEach((key, node) -> {
            var value = factory.create(node.id(), node.slot(), node.type(), node.target());
            boundByKey.put(key, value);
            boundByNode.put(node, value);
        });
        this.nodes = Map.copyOf(boundByKey);
        var boundPredecessors = new HashMap<N, List<N>>();
        predecessors.forEach((node, incoming) -> boundPredecessors.put(
                boundByNode.get(node), incoming.stream().map(boundByNode::get).toList()));
        this.predecessors = Map.copyOf(boundPredecessors);
    }

    /** 用边界要求的节点值封装投影，不让演练投影依赖计划入口。 */
    @FunctionalInterface
    public interface NodeFactory<N> {
        N create(String id, FixtureTargetSlot slot, BuildNodeType type, BuildNode.Target target);
    }

    public List<FixtureTargetSlot> slots() {
        return slots;
    }

    public Optional<N> node(FixtureTargetSlot slot, BuildNodeType type) {
        return Optional.ofNullable(nodes.get(new NodeKey(slot, type)));
    }

    public List<N> predecessors(N node) {
        var incoming = node == null ? null : predecessors.get(node);
        if (incoming == null) {
            throw mismatch(NODES, "节点不属于此计划投影");
        }
        return incoming;
    }

    public static Set<BuildNodeType> staticPredecessors(BuildNodeType type) {
        return STATIC_PREDECESSORS.get(type);
    }

    private static Map<BuildNodeType, Set<BuildNodeType>> staticPredecessorTypes() {
        var generated = EnumSet.allOf(BuildNodeType.class);
        var template = new EnumMap<BuildNodeType, Set<BuildNodeType>>(BuildNodeType.class);
        for (BuildNodeType type : generated) {
            var union = EnumSet.noneOf(BuildNodeType.class);
            union.addAll(DagRules.predecessors(type, generated, false));
            union.addAll(DagRules.predecessors(type, generated, true));
            template.put(type, Collections.unmodifiableSet(union));
        }
        return Map.copyOf(template);
    }

    public static <N> FixturePlanBinding<N> project(JsonNode document, NodeFactory<N> factory) {
        var content = document.get("content");
        var requested = requestedSlots(content.get("requestedTargets"));
        var activeTargets = activeTargets(content, requested);
        Map<NodeKey, PlanNode> nodes = new HashMap<>();
        Map<String, PlanNode> byId = new HashMap<>();
        for (var row : content.get("nodes")) {
            String id = row.get("id").textValue();
            var target = target(row.get("target"), NODES);
            var slot = activeTargets.get(target);
            if (slot == null) {
                var candidate = requested.get(new SlotKey(target.minecraftVersion(), target.loaderId()));
                throw nodeMismatch(NODES, candidate, id, "节点未绑定到同槽位的未排除完整目标");
            }
            var node = new PlanNode(id, slot, BuildNodeType.valueOf(row.get("type").textValue()), target);
            if (nodes.putIfAbsent(new NodeKey(node.slot(), node.type()), node) != null
                    || byId.putIfAbsent(node.id(), node) != null) {
                throw nodeMismatch(NODES, node, "槽位节点类型或节点标识重复");
            }
        }
        var predecessors = bindEdges(content.get("edges"), byId);
        checkTopologyReferences(content.get("topologicalOrder"), byId.keySet());
        var slots = requested.values().stream().sorted(Comparator.comparing(FixtureTargetSlot::token)).toList();
        return new FixturePlanBinding<>(slots, nodes, predecessors, factory);
    }

    private static Map<SlotKey, FixtureTargetSlot> requestedSlots(JsonNode rows) {
        Map<SlotKey, FixtureTargetSlot> slots = new HashMap<>();
        Set<String> tokens = new HashSet<>();
        for (var row : rows) {
            FixtureTargetSlot slot;
            try {
                slot = FixtureTargetSlot.of(row.get("minecraftVersion").textValue(), row.get("loaderId").textValue());
            } catch (FixtureExecutionException exception) {
                throw mismatch(REQUESTED_TARGETS, "计划请求不能表示为演练槽位");
            }
            var key = new SlotKey(slot.minecraftVersion(), slot.loaderId());
            if (slots.putIfAbsent(key, slot) != null || !tokens.add(slot.token())) {
                throw mismatch(REQUESTED_TARGETS, "计划请求槽位或槽位令牌重复");
            }
        }
        return slots;
    }

    private static Map<BuildNode.Target, FixtureTargetSlot> activeTargets(JsonNode content,
            Map<SlotKey, FixtureTargetSlot> requested) {
        Map<BuildNode.Target, FixtureTargetSlot> active = new HashMap<>();
        for (var row : content.get("resolvedTargets")) {
            var target = target(row.get("target"), RESOLVED_TARGETS);
            var slot = requested.get(new SlotKey(target.minecraftVersion(), target.loaderId()));
            if (slot == null || active.putIfAbsent(target, slot) != null) {
                throw mismatch(RESOLVED_TARGETS, "解析目标不属于请求槽位或完整目标重复");
            }
        }
        // 计划保留后来被排除的解析目标，排除仅按完整元组生效。
        for (var row : content.get("excludedTargets")) {
            var target = target(row.get("target"), EXCLUDED_TARGETS);
            if (active.remove(target) == null) {
                throw mismatch(EXCLUDED_TARGETS, "排除项未关联到唯一的完整解析目标");
            }
        }
        if (new HashSet<>(active.values()).size() != active.size()) {
            throw mismatch(RESOLVED_TARGETS, "同一槽位存在不同的未排除完整目标");
        }
        return active;
    }

    private static BuildNode.Target target(JsonNode row, String fieldPath) {
        try {
            return PlanFields.readTarget(row);
        } catch (IllegalArgumentException exception) {
            throw mismatch(fieldPath, "无法绑定完整目标元组");
        }
    }

    private static Map<PlanNode, List<PlanNode>> bindEdges(JsonNode edges, Map<String, PlanNode> nodes) {
        Map<PlanNode, List<PlanNode>> incoming = new HashMap<>();
        nodes.values().forEach(node -> incoming.put(node, new ArrayList<>()));
        for (var edge : edges) {
            var from = nodes.get(edge.get("from").textValue());
            var to = nodes.get(edge.get("to").textValue());
            if (from == null || to == null) {
                var known = to == null ? from : to;
                String message = "直接边的端点不存在于计划节点中";
                throw known == null ? mismatch(EDGES, message) : nodeMismatch(EDGES, known, message);
            }
            if (!from.target().equals(to.target()) || !staticPredecessors(to.type()).contains(from.type())
                    || !DagRules.reason(from.type(), to.type()).equals(edge.get("reason").textValue())) {
                throw nodeMismatch(EDGES, to, "直接边不符合实际端点身份及静态模板");
            }
            var predecessors = incoming.get(to);
            if (predecessors.contains(from)) {
                throw nodeMismatch(EDGES, to, "直接前置重复");
            }
            predecessors.add(from);
        }
        incoming.replaceAll((node, list) -> list.stream().sorted(Comparator.comparing(PlanNode::id)).toList());
        return incoming;
    }

    private static void checkTopologyReferences(JsonNode order, Set<String> nodeIds) {
        var remaining = new HashSet<>(nodeIds);
        for (var id : order) {
            if (!remaining.remove(id.textValue())) {
                throw mismatch(TOPOLOGY, "拓扑清单含未知或重复的节点引用");
            }
        }
        if (!remaining.isEmpty()) {
            throw mismatch(TOPOLOGY, "拓扑清单缺少节点引用");
        }
    }

    private static FixtureExecutionException nodeMismatch(String fieldPath, PlanNode node, String message) {
        return nodeMismatch(fieldPath, node.slot(), node.id(), message);
    }

    private static FixtureExecutionException nodeMismatch(String fieldPath, FixtureTargetSlot slot, String id, String message) {
        String token = slot == null ? "未绑定" : slot.token();
        return mismatch(fieldPath, "槽位=" + token + " 节点=" + id + "：" + message);
    }

    private static FixtureExecutionException mismatch(String fieldPath, String message) {
        return new FixtureExecutionException("AICL-EXECUTION-TARGET-MISMATCH", fieldPath, message);
    }

    private record SlotKey(String minecraftVersion, LoaderId loader) {
    }

    private record NodeKey(FixtureTargetSlot slot, BuildNodeType type) {
    }

    private record PlanNode(String id, FixtureTargetSlot slot, BuildNodeType type, BuildNode.Target target) {
    }
}
