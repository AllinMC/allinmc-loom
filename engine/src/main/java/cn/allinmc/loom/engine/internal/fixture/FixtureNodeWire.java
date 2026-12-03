package cn.allinmc.loom.engine.internal.fixture;

import cn.allinmc.loom.engine.FixtureTargetSlot;
import cn.allinmc.loom.engine.internal.planner.PlanFields;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildNodeType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 演练节点状态与 Worker 标量目标的 JSON 编解码。 */
public final class FixtureNodeWire {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(JsonWriteFeature.ESCAPE_NON_ASCII)
            .build();

    private FixtureNodeWire() {
    }

    public static String encodeTarget(BuildNode.Target target) throws JsonProcessingException {
        JsonNode row = JSON.valueToTree(PlanFields.target(target));
        PlanFields.readTarget(row);
        return JSON.writeValueAsString(row);
    }

    public static BuildNode.Target readTarget(String targetJson) throws JsonProcessingException {
        var row = JSON.readTree(targetJson);
        return row != null && row.isObject() ? PlanFields.readTarget(row) : null;
    }

    public static ObjectNode readObject(byte[] bytes) throws IOException {
        // 先严格解码，以免字节解析器自动接受其他编码或跳过字节顺序标记。
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        return !text.startsWith("\uFEFF") && JSON.readTree(text) instanceof ObjectNode root ? root : null;
    }

    public static ObjectNode identity(String planId, String planSha256, FixtureTargetSlot slot, BuildNodeType type,
            String nodeId, BuildNode.Target target) {
        var root = JSON.createObjectNode()
                .put("planId", planId)
                .put("planSha256", planSha256)
                .put("slotToken", slot.token())
                .put("minecraftVersion", slot.minecraftVersion())
                .put("loaderId", slot.loaderId().value())
                .put("type", type.name())
                .put("nodeId", nodeId);
        root.set("target", target == null ? JSON.nullNode() : JSON.valueToTree(PlanFields.target(target)));
        return root;
    }

    public static byte[] writeState(ObjectNode identity, String status, List<String> blockedBy, String digest)
            throws JsonProcessingException {
        identity.put("status", status);
        var blockers = identity.putArray("blockedBy");
        blockedBy.forEach(blockers::add);
        identity.put("fixtureResultSha256", digest);
        return JSON.writeValueAsBytes(identity);
    }
}
