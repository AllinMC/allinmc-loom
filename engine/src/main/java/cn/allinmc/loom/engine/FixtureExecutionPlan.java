package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.fixture.FixturePlanBinding;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildNodeType;
import cn.allinmc.loom.model.BuildPlanResult;
import cn.allinmc.loom.model.PlannerRequest;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 同一调用的演练计划只读投影，不执行节点，也不以拓扑顺序编排任务。 */
public final class FixtureExecutionPlan {
    private static final String REQUESTED_TARGETS = "/content/requestedTargets";

    private final String planId;
    private final String planSha256;
    private final FixturePlanBinding<Node> binding;

    private FixtureExecutionPlan(JsonNode document) {
        this.binding = FixturePlanBinding.project(document, PlanNode::new);
        this.planId = document.get("planId").textValue();
        this.planSha256 = document.get("planSha256").textValue();
    }

    /** 对同一份请求重放一次，只有完整信封字节相等才绑定演练槽位。 */
    public static FixtureExecutionPlan verify(byte[] bytes, PlannerRequest request, String expectedPlanId,
            List<FixtureTargetSlot> declared) {
        var document = FixturePlanShape.read(bytes, expectedPlanId);
        verifyReplay(bytes, request, expectedPlanId);
        var plan = new FixtureExecutionPlan(document);
        if (declared == null || declared.size() != plan.slots().size()
                || !new HashSet<>(declared).equals(Set.copyOf(plan.slots()))) {
            throw new FixtureExecutionException("AICL-EXECUTION-TARGET-MISMATCH", REQUESTED_TARGETS,
                    "计划请求与声明槽位必须一一对应");
        }
        return plan;
    }

    /** 仅供同一调用消费已检查的内部副本，不替代首次重放守门。 */
    public static FixtureExecutionPlan readAccepted(byte[] bytes, String expectedPlanId) {
        return new FixtureExecutionPlan(FixturePlanShape.read(bytes, expectedPlanId));
    }

    public String planId() {
        return planId;
    }

    public String planSha256() {
        return planSha256;
    }

    public List<FixtureTargetSlot> slots() {
        return binding.slots();
    }

    public Optional<Node> node(FixtureTargetSlot slot, BuildNodeType type) {
        return binding.node(slot, type);
    }

    /** 只返回实际入边的来源节点，按原始节点标识升序。 */
    public List<Node> predecessors(Node node) {
        return binding.predecessors(node);
    }

    /** 仅提供配置期同槽位静态边的并集；不替代实际计划的直接前置。 */
    public static Set<BuildNodeType> staticPredecessors(BuildNodeType type) {
        return FixturePlanBinding.staticPredecessors(type);
    }

    /** 已绑定的节点视图；保留计划中的节点标识原值。 */
    public sealed interface Node permits PlanNode {
        String id();

        FixtureTargetSlot slot();

        BuildNodeType type();

        BuildNode.Target target();
    }

    private static void verifyReplay(byte[] bytes, PlannerRequest request, String expectedPlanId) {
        BuildPlanResult result;
        try {
            // 构建器已用独立的 FR-07B 校验器检查节点身份和边，无须从线格式推断规划期望。
            result = BuildPlanBuilder.build(request, expectedPlanId);
        } catch (RuntimeException exception) {
            throw FixturePlanShape.invalid("/content", "无法重放本次演练计划");
        }
        if (!(result instanceof BuildPlanResult.Success success)) {
            throw FixturePlanShape.invalid("/content", "本次演练计划重放未通过图校验");
        }
        if (!Arrays.equals(bytes, success.plan().jsonBytes())) {
            throw FixturePlanShape.invalid("/content", "完整计划字节与本次演练重放不一致");
        }
    }

    private record PlanNode(String id, FixtureTargetSlot slot, BuildNodeType type, BuildNode.Target target) implements Node {
    }
}
