package cn.allinmc.loom.model;

import java.util.List;

/** 通过结构校验后的只读构建图。所有访问器均返回不可修改的快照。 */
public interface BuildDag {
    /** 按节点标识的自然顺序排列。 */
    List<BuildNode> nodes();

    /** 按起点、终点和规则标识依次排列。 */
    List<BuildEdge> edges();

    /** 完整的节点标识拓扑序，每步选择当前就绪的最小标识。 */
    List<String> topologicalOrder();

    /** 保留规划期间的稳定诊断，包括被排除目标的原因。 */
    List<PlannerDiagnostic> diagnostics();
}
