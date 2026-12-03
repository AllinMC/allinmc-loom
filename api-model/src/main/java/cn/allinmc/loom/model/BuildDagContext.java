package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 图校验的独立依据，从请求及已接纳的目标声明取得，不从待校验节点反推。 */
public record BuildDagContext(
        BuildNode.Database database,
        List<TargetPlan> targets,
        List<PlannerDiagnostic> diagnostics) {
    public BuildDagContext {
        Objects.requireNonNull(database, "database");
        targets = List.copyOf(targets);
        diagnostics = PlannerDiagnostic.sorted(List.copyOf(diagnostics));
    }

    /** 一个已接纳目标的输入、应有节点及重映射要求。类型按枚举声明顺序迭代。 */
    public record TargetPlan(
            BuildNode.Target target,
            BuildNode.Inputs inputs,
            Set<BuildNodeType> expectedTypes,
            boolean remapRequired) {
        public TargetPlan {
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(inputs, "inputs");
            var types = EnumSet.noneOf(BuildNodeType.class);
            types.addAll(expectedTypes);
            expectedTypes = Collections.unmodifiableSet(types);
        }
    }
}
