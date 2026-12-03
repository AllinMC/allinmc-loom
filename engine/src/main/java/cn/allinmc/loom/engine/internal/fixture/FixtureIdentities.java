package cn.allinmc.loom.engine.internal.fixture;

import cn.allinmc.loom.engine.internal.digest.Sha256;
import cn.allinmc.loom.model.LoaderId;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;

/** 槽位与节点演练结果各自的域分隔身份编码。 */
public final class FixtureIdentities {
    private static final Pattern NODE_ID = Pattern.compile("v1:[0-9a-f]{64}");

    private FixtureIdentities() {
    }

    public static String slotToken(String minecraftVersion, LoaderId loaderId) {
        byte[] prefix = "AICL-FIXTURE-SLOT-v1".getBytes(StandardCharsets.US_ASCII);
        byte[] version = minecraftVersion.getBytes(StandardCharsets.UTF_8);
        byte[] loader = loaderId.value().getBytes(StandardCharsets.UTF_8);
        var bytes = ByteBuffer.allocate(prefix.length + 2 * Integer.BYTES + version.length + loader.length);
        bytes.put(prefix).putInt(version.length).put(version).putInt(loader.length).put(loader);
        return "slot-v1-" + Sha256.hex(bytes.array());
    }

    public static boolean isNodeId(String id) {
        return id != null && NODE_ID.matcher(id).matches();
    }

    public static String resultDigest(String nodeId, Map<String, String> orderedDigests) {
        var input = new StringBuilder("AICL-FIXTURE-NODE-v1\n").append(nodeId).append('\n');
        orderedDigests.forEach((id, digest) -> input.append(id).append('=').append(digest).append('\n'));
        return Sha256.hex(input.toString().getBytes(StandardCharsets.UTF_8));
    }
}
