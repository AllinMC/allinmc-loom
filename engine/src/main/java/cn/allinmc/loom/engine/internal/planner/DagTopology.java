package cn.allinmc.loom.engine.internal.planner;

import cn.allinmc.loom.model.BuildEdge;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.PlannerDiagnostic;
import cn.allinmc.loom.model.PlannerDiagnosticCode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;

/** 对已确认端点的图排序；遇环时只返回强连通分量诊断。 */
public final class DagTopology {
    private DagTopology() {}

    public record Order(List<String> ids, List<PlannerDiagnostic> diagnostics) {
        public Order {
            ids = List.copyOf(ids);
            diagnostics = PlannerDiagnostic.sorted(diagnostics);
        }
    }

    public static Order order(Map<String, BuildNode> nodes, List<BuildEdge> edges) {
        Map<String, Set<String>> outgoing = new HashMap<>();
        Map<String, Integer> indegree = new HashMap<>();
        for (String id : nodes.keySet()) {
            outgoing.put(id, new TreeSet<>());
            indegree.put(id, 0);
        }
        for (BuildEdge edge : edges) {
            if (outgoing.get(edge.from()).add(edge.to())) {
                indegree.merge(edge.to(), 1, Integer::sum);
            }
        }

        var ready = new PriorityQueue<String>();
        indegree.forEach((id, count) -> {
            if (count == 0) ready.add(id);
        });
        var ordered = new ArrayList<String>(nodes.size());
        while (!ready.isEmpty()) {
            String id = ready.remove();
            ordered.add(id);
            for (String next : outgoing.get(id)) {
                if (indegree.merge(next, -1, Integer::sum) == 0) ready.add(next);
            }
        }
        if (ordered.size() == nodes.size()) return new Order(ordered, List.of());

        // 剩余节点可能只是被环阻塞，不能一概报告为环成员。
        var remaining = indegree.entrySet().stream().filter(entry -> entry.getValue() > 0)
                .map(Map.Entry::getKey).sorted().toList();
        return new Order(List.of(), cycleDiagnostics(nodes, outgoing, remaining));
    }

    private static List<PlannerDiagnostic> cycleDiagnostics(Map<String, BuildNode> nodes,
            Map<String, Set<String>> outgoing, List<String> remaining) {
        Map<String, List<String>> incoming = new HashMap<>();
        for (String id : remaining) incoming.put(id, new ArrayList<>());
        // 剩余节点的后继也未出队；按源 ID 遍历，反向邻接表自然有序。
        for (String id : remaining) {
            for (String next : outgoing.get(id)) incoming.get(next).add(id);
        }

        var finish = finishingOrder(outgoing, remaining);
        var unseen = new HashSet<>(remaining);
        var stack = new ArrayDeque<String>();
        var diagnostics = new ArrayList<PlannerDiagnostic>();
        while (!finish.isEmpty()) {
            String root = finish.pop();
            if (!unseen.remove(root)) continue;
            var members = new ArrayList<String>();
            stack.push(root);
            while (!stack.isEmpty()) {
                String id = stack.pop();
                members.add(id);
                for (String prev : incoming.get(id)) {
                    if (unseen.remove(prev)) stack.push(prev);
                }
            }
            boolean singleton = members.size() == 1;
            if (singleton && !outgoing.get(root).contains(root)) continue;
            members.sort(String::compareTo);
            String first = members.get(0);
            diagnostics.add(new PlannerDiagnostic(
                    singleton ? PlannerDiagnosticCode.PLAN_SELF_CYCLE : PlannerDiagnosticCode.PLAN_CYCLE,
                    nodes.get(first).targetId(), "nodes[" + first + "]",
                    singleton ? "节点存在自环：" + first : "循环依赖涉及节点：" + String.join("、", members)));
        }
        return diagnostics;
    }

    private record Frame(String id, Iterator<String> successors) {}

    private static ArrayDeque<String> finishingOrder(Map<String, Set<String>> outgoing, List<String> remaining) {
        // 显式保存未扫描完的邻接迭代器：节点退栈时才算完成，不消耗递归栈。
        var stack = new ArrayDeque<Frame>();
        var finish = new ArrayDeque<String>();
        var visited = new HashSet<String>();
        for (String root : remaining) {
            if (!visited.add(root)) continue;
            stack.push(new Frame(root, outgoing.get(root).iterator()));
            while (!stack.isEmpty()) {
                Frame frame = stack.peek();
                if (frame.successors().hasNext()) {
                    String next = frame.successors().next();
                    if (visited.add(next)) stack.push(new Frame(next, outgoing.get(next).iterator()));
                } else {
                    finish.push(stack.pop().id());
                }
            }
        }
        return finish;
    }
}
