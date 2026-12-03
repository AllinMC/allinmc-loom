package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.digest.Sha256;
import cn.allinmc.loom.engine.internal.fixture.FixtureIdentities;
import cn.allinmc.loom.engine.internal.fixture.FixtureNodeWire;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildNodeType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 一份与已校验计划绑定的只读节点状态，不包含任务或文件系统对象。 */
public final class FixtureNodeState {
    private static final Comparator<FixtureNodeState> FAILURE_ORDER = Comparator
            .comparing((FixtureNodeState state) -> state.slot().token())
            .thenComparing(state -> state.type().name())
            .thenComparing(FixtureNodeState::nodeId);

    /** 节点演练的逻辑结果，和构建工具的任务结果无关。 */
    public enum Status {
        SUCCEEDED, NOT_PLANNED, FAILED, BLOCKED
    }

    private final Binding binding;
    private final Status status;
    private final List<String> blockedBy;
    private final String fixtureResultSha256;

    private FixtureNodeState(Binding binding, Status status, List<String> blockedBy, String fixtureResultSha256) {
        this.binding = binding;
        this.status = status;
        this.blockedBy = List.copyOf(blockedBy);
        this.fixtureResultSha256 = fixtureResultSha256;
    }

    public FixtureTargetSlot slot() {
        return binding.slot();
    }

    public BuildNodeType type() {
        return binding.type();
    }

    public String nodeId() {
        return binding.nodeId();
    }

    public BuildNode.Target target() {
        return binding.target();
    }

    public Status status() {
        return status;
    }

    public List<String> blockedBy() {
        return blockedBy;
    }

    public String fixtureResultSha256() {
        return fixtureResultSha256;
    }

    /** 任务侧准备结果：立即状态与供 Worker 使用的前置摘要互斥。 */
    public static final class Prepared {
        private final FixtureNodeState immediate;
        private final Map<String, String> predecessorDigests;

        private Prepared(FixtureNodeState immediate, Map<String, String> predecessorDigests) {
            this.immediate = immediate;
            this.predecessorDigests = predecessorDigests;
        }

        /** 未计划或被阻断时直接发布；可执行时返回空引用。 */
        public FixtureNodeState immediate() {
            return immediate;
        }

        /** 按节点 ID 升序的不可变摘要投影；有立即状态时为空。 */
        public Map<String, String> predecessorDigests() {
            return predecessorDigests;
        }
    }

    /** 校验实际直接前置；未计划的节点不读取任何前置，也不生成 Worker 参数。 */
    public static Prepared prepare(FixtureExecutionPlan plan, FixtureTargetSlot slot, BuildNodeType type,
            Map<BuildNodeType, FixtureNodeState> actualPredecessors) {
        var node = declaredNode(plan, slot, type);
        var binding = Binding.of(plan, slot, type, node);
        if (node == null) {
            return new Prepared(new FixtureNodeState(binding, Status.NOT_PLANNED, List.of(), null), Map.of());
        }
        var inputs = directInputs(plan, node, actualPredecessors);
        var blockers = blockerIds(inputs);
        if (!blockers.isEmpty()) {
            return new Prepared(new FixtureNodeState(binding, Status.BLOCKED, blockers, null), Map.of());
        }
        return new Prepared(null, Collections.unmodifiableMap(resultDigests(inputs)));
    }

    /** 只编码受检计划的目标元组，保留显式空后端字段。 */
    public static String encodeTarget(BuildNode.Target target) {
        if (target == null) {
            throw invalid("/target", "缺少 Worker 的完整目标元组");
        }
        try {
            return FixtureNodeWire.encodeTarget(target);
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw invalid("/target", "无法编码 Worker 的完整目标元组");
        }
    }

    /** 仅用任务已校验的标量演练本节点；绝不重读计划或从元组重算计划中的节点 ID。 */
    public static FixtureNodeState run(String planId, String planSha256, FixtureTargetSlot slot, BuildNodeType type,
            String nodeId, String targetJson, Map<String, String> predecessorDigests, boolean fixtureFailure) {
        var binding = workerBinding(planId, planSha256, slot, type, nodeId, targetJson);
        var orderedDigests = readWorkerDigests(predecessorDigests, binding);
        return complete(binding, orderedDigests, fixtureFailure);
    }

    /** 兼容原同步入口；整条路径与 Worker 共用前置准备及结果运算。 */
    public static FixtureNodeState evaluate(FixtureExecutionPlan plan, FixtureTargetSlot slot, BuildNodeType type,
            boolean fixtureFailure, Map<BuildNodeType, FixtureNodeState> actualPredecessors) {
        var prepared = prepare(plan, slot, type, actualPredecessors);
        if (prepared.immediate() != null) {
            return prepared.immediate();
        }
        var binding = Binding.of(plan, slot, type, plan.node(slot, type).orElseThrow());
        return complete(binding, prepared.predecessorDigests(), fixtureFailure);
    }

    /** 读取单份状态，只验证身份、形状和可能的阻断者；跨状态一致性由聚合验证。 */
    public static FixtureNodeState read(byte[] bytes, FixtureExecutionPlan plan, FixtureTargetSlot slot, BuildNodeType type) {
        var node = declaredNode(plan, slot, type);
        var binding = Binding.of(plan, slot, type, node);
        var root = readObject(bytes, binding);
        var identity = binding.jsonFields();
        for (var field : identity.properties()) {
            if (!field.getValue().equals(root.get(field.getKey()))) {
                throw binding.invalid("/" + field.getKey(), "状态身份与已校验计划不一致");
            }
        }
        var status = readStatus(root.path("status"), binding);
        if ((node == null) != (status == Status.NOT_PLANNED)) {
            throw binding.invalid("/status", "状态与节点是否已计划不一致");
        }
        var blockers = readBlockers(root.path("blockedBy"), binding, status, plan, node);
        var digest = readDigest(root.path("fixtureResultSha256"), binding, status);
        // 身份与三个结果字段均已逐一验证，字段数不同只能是额外字段。
        if (root.size() != identity.size() + 3) {
            throw binding.invalid("/", "状态对象包含未知字段");
        }
        return new FixtureNodeState(binding, status, blockers, digest);
    }

    public byte[] jsonBytes() {
        try {
            return FixtureNodeWire.writeState(binding.jsonFields(), status.name(), blockedBy, fixtureResultSha256);
        } catch (JsonProcessingException exception) {
            throw binding.invalid("/", "无法编码节点状态");
        }
    }

    /** 验证全部槽位状态，返回有序的失败及阻断结果，不执行任何节点。 */
    public static List<FixtureNodeState> validateAggregate(FixtureExecutionPlan plan,
            Map<FixtureTargetSlot, Map<BuildNodeType, FixtureNodeState>> states) {
        if (states == null) {
            throw invalid("/states", "缺少聚合状态");
        }
        var failures = new ArrayList<FixtureNodeState>();
        var slots = plan.slots();
        var types = BuildNodeType.values();
        for (var slot : slots) {
            var slotStates = states.get(slot);
            if (slotStates == null) {
                throw invalid("/states", "缺少槽位 " + slot.token() + " 的状态组");
            }
            for (var type : types) {
                var node = plan.node(slot, type).orElse(null);
                var expected = Binding.of(plan, slot, type, node);
                var state = requireState(slotStates.get(type), expected, "/states/" + type.name());
                if (node != null) {
                    state.validateDependencies(node, directInputs(plan, node, slotStates));
                }
                if (state.isFailedOrBlocked()) {
                    failures.add(state);
                }
            }
            if (slotStates.size() != types.length) {
                throw invalid("/states", "槽位 " + slot.token() + " 存在额外的节点状态");
            }
        }
        if (states.size() != slots.size()) {
            throw invalid("/states", "聚合包含未声明的槽位");
        }
        failures.sort(FAILURE_ORDER);
        return List.copyOf(failures);
    }

    private static FixtureNodeState complete(Binding binding, Map<String, String> orderedDigests, boolean fixtureFailure) {
        if (fixtureFailure) {
            return new FixtureNodeState(binding, Status.FAILED, List.of(), null);
        }
        return new FixtureNodeState(binding, Status.SUCCEEDED, List.of(), FixtureIdentities.resultDigest(binding.nodeId(), orderedDigests));
    }

    private static Binding workerBinding(String planId, String planSha256, FixtureTargetSlot slot, BuildNodeType type,
            String nodeId, String targetJson) {
        if (slot == null) {
            throw invalid("/slotToken", "Worker 缺少节点槽位");
        }
        if (type == null) {
            throw invalid("/type", "Worker 缺少节点类型");
        }
        var binding = new Binding(planId, planSha256, slot, type, FixtureIdentities.isNodeId(nodeId) ? nodeId : null, null);
        if (binding.nodeId() == null) {
            throw binding.invalid("/nodeId", "Worker 须接收 v1 节点标识");
        }
        if (!BuildPlanBuilder.isPlanId(planId)) {
            throw binding.invalid("/planId", "Worker 调用标识格式无效");
        }
        if (!Sha256.isLowerHex(planSha256)) {
            throw binding.invalid("/planSha256", "Worker 计划摘要须为小写 SHA-256");
        }
        var target = readWorkerTarget(targetJson, binding);
        if (!slot.minecraftVersion().equals(target.minecraftVersion()) || slot.loaderId() != target.loaderId()) {
            throw binding.invalid("/target", "Worker 目标元组与已绑定槽位不一致");
        }
        return new Binding(planId, planSha256, slot, type, nodeId, target);
    }

    private static BuildNode.Target readWorkerTarget(String targetJson, Binding binding) {
        if (targetJson == null) {
            throw binding.invalid("/target", "缺少 Worker 的完整目标元组");
        }
        try {
            var target = FixtureNodeWire.readTarget(targetJson);
            if (target != null) {
                return target;
            }
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw binding.invalid("/target", "Worker 目标元组不符合计划 v1 的形状");
        }
        throw binding.invalid("/target", "Worker 目标元组须为单个 JSON 对象");
    }

    private static Map<String, String> readWorkerDigests(Map<String, String> digests, Binding binding) {
        if (digests == null) {
            throw binding.invalid("/predecessors", "缺少 Worker 的前置摘要映射");
        }
        var ordered = new TreeMap<String, String>();
        for (var entry : digests.entrySet()) {
            var id = entry.getKey();
            var digest = entry.getValue();
            if (!FixtureIdentities.isNodeId(id) || binding.nodeId().equals(id)) {
                throw binding.invalid("/predecessors", "前置标识须为另一个 v1 节点的 ID");
            }
            if (!Sha256.isLowerHex(digest)) {
                throw binding.invalid("/predecessors/" + id, "前置结果摘要须为小写 SHA-256");
            }
            ordered.put(id, digest);
        }
        return ordered;
    }

    private static FixtureExecutionPlan.Node declaredNode(FixtureExecutionPlan plan, FixtureTargetSlot slot, BuildNodeType type) {
        if (plan == null) {
            throw invalid("/planId", "缺少受检计划");
        }
        if (slot == null || !plan.slots().contains(slot)) {
            throw invalid("/slotToken", "状态不属于已声明槽位");
        }
        if (type == null) {
            throw invalid("/type", "状态缺少节点类型");
        }
        return plan.node(slot, type).orElse(null);
    }

    private static FixtureNodeState requireState(FixtureNodeState state, Binding expected, String fieldPath) {
        if (state == null) {
            throw expected.invalid(fieldPath, "缺少节点状态");
        }
        if (!expected.equals(state.binding)) {
            throw expected.invalid(fieldPath, "节点状态不属于预期调用、计划或节点");
        }
        return state;
    }

    private static List<FixtureNodeState> directInputs(FixtureExecutionPlan plan, FixtureExecutionPlan.Node node,
            Map<BuildNodeType, FixtureNodeState> states) {
        var predecessors = plan.predecessors(node);
        var inputs = new ArrayList<FixtureNodeState>(predecessors.size());
        for (var predecessor : predecessors) {
            var expected = Binding.of(plan, predecessor.slot(), predecessor.type(), predecessor);
            var state = states == null ? null : states.get(predecessor.type());
            inputs.add(requireState(state, expected, "/predecessors/" + predecessor.type().name()));
        }
        inputs.sort(Comparator.comparing(FixtureNodeState::nodeId));
        return inputs;
    }

    private boolean isFailedOrBlocked() {
        return status == Status.FAILED || status == Status.BLOCKED;
    }

    private static List<String> blockerIds(List<FixtureNodeState> inputs) {
        return inputs.stream().filter(FixtureNodeState::isFailedOrBlocked).map(FixtureNodeState::nodeId).toList();
    }

    private void validateDependencies(FixtureExecutionPlan.Node node, List<FixtureNodeState> inputs) {
        if (!blockedBy.equals(blockerIds(inputs))) {
            throw binding.invalid("/blockedBy", "阻断列表与实际直接前置状态不一致");
        }
        if (status == Status.SUCCEEDED && !fixtureResultSha256.equals(FixtureIdentities.resultDigest(node.id(), resultDigests(inputs)))) {
            throw binding.invalid("/fixtureResultSha256", "结果摘要与实际直接前置输出不一致");
        }
    }

    private static Map<String, String> resultDigests(List<FixtureNodeState> inputs) {
        var digests = new TreeMap<String, String>();
        for (var state : inputs) {
            digests.put(state.nodeId(), state.fixtureResultSha256());
        }
        return digests;
    }

    private static ObjectNode readObject(byte[] bytes, Binding binding) {
        if (bytes == null) {
            throw binding.invalid("/", "缺少节点状态字节");
        }
        try {
            var root = FixtureNodeWire.readObject(bytes);
            if (root != null) {
                return root;
            }
        } catch (IOException exception) {
            throw binding.invalid("/", "节点状态须为无字节顺序标记的单个 UTF-8 JSON 对象，且不能有重复字段");
        }
        throw binding.invalid("/", "节点状态须为无字节顺序标记的单个 UTF-8 JSON 对象");
    }

    private static Status readStatus(JsonNode field, Binding binding) {
        if (!field.isTextual()) {
            throw binding.invalid("/status", "节点状态必须是字符串");
        }
        try {
            return Status.valueOf(field.textValue());
        } catch (IllegalArgumentException exception) {
            throw binding.invalid("/status", "节点状态不在允许范围内");
        }
    }

    private static List<String> readBlockers(JsonNode field, Binding binding, Status status,
            FixtureExecutionPlan plan, FixtureExecutionPlan.Node node) {
        boolean blocked = status == Status.BLOCKED;
        if (!field.isArray() || (field.size() > 0) != blocked) {
            throw binding.invalid("/blockedBy", "必须提供阻断数组，且只有已阻断状态的数组非空");
        }
        if (!blocked) {
            return List.of();
        }
        var predecessors = plan.predecessors(node);
        var result = new ArrayList<String>();
        String previous = null;
        for (var element : field) {
            String id = element.textValue();
            if (id == null || (previous != null && previous.compareTo(id) >= 0)
                    || predecessors.stream().noneMatch(predecessor -> predecessor.id().equals(id))) {
                throw binding.invalid("/blockedBy", "阻断列表必须由实际直接前置标识组成，并严格升序排列");
            }
            result.add(id);
            previous = id;
        }
        return result;
    }

    private static String readDigest(JsonNode field, Binding binding, Status status) {
        if (status == Status.SUCCEEDED) {
            var digest = field.textValue();
            if (!Sha256.isLowerHex(digest)) {
                throw binding.invalid("/fixtureResultSha256", "成功状态的结果摘要须为小写 SHA-256");
            }
            return digest;
        }
        if (!field.isNull()) {
            throw binding.invalid("/fixtureResultSha256", "非成功状态的结果摘要须显式为空");
        }
        return null;
    }

    private static FixtureExecutionException invalid(String fieldPath, String message) {
        return new FixtureExecutionException("AICL-EXECUTION-STATE-INVALID", fieldPath, message);
    }

    private record Binding(String planId, String planSha256, FixtureTargetSlot slot, BuildNodeType type,
            String nodeId, BuildNode.Target target) {
        static Binding of(FixtureExecutionPlan plan, FixtureTargetSlot slot, BuildNodeType type, FixtureExecutionPlan.Node node) {
            return new Binding(plan.planId(), plan.planSha256(), slot, type,
                    node == null ? null : node.id(), node == null ? null : node.target());
        }

        ObjectNode jsonFields() {
            return FixtureNodeWire.identity(planId, planSha256, slot, type, nodeId, target);
        }

        FixtureExecutionException invalid(String fieldPath, String message) {
            return FixtureNodeState.invalid(fieldPath, "槽位 " + slot.token() + "，类型 " + type.name()
                    + (nodeId == null ? "" : "，节点 " + nodeId) + "：" + message);
        }
    }
}
