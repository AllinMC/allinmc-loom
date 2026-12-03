package cn.allinmc.loom.engine.internal.planner;

import cn.allinmc.loom.engine.internal.digest.Sha256;
import cn.allinmc.loom.model.BuildPlan;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.util.RawValue;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;

/** 以固定编码生成计划正文、其摘要和信封。 */
public final class PlanJsonEncoding {
    private static final ObjectWriter JSON = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .disable(SerializationFeature.INDENT_OUTPUT)
            .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES)
            .build().writer();
    private static final Pattern UNPAIRED_SURROGATE = Pattern.compile("\\p{Cs}");
    private static final HexFormat HEX = HexFormat.of().withUpperCase();

    private PlanJsonEncoding() {
    }

    public static BuildPlan write(String planId, Map<String, Object> fields) {
        try {
            // 先按字符生成 JSON，再编码合法码点，保留全角标点和补充平面原文。
            // 孤立代理项没有 UTF-8 表示，必须用 JSON 转义，不能让编码器把它默默换成问号。
            String text = UNPAIRED_SURROGATE.matcher(JSON.writeValueAsString(fields))
                    .replaceAll(match -> "\\\\u" + HEX.toHexDigits(match.group().charAt(0)));
            byte[] contentBytes = text.getBytes(StandardCharsets.UTF_8);
            String digest = Sha256.hex(contentBytes);
            // 只嵌入上一步生成并散列的规范正文，不将任何输入字符串当作原始 JSON。
            var envelope = Map.of("content", new RawValue(text), "planId", planId, "planSha256", digest);
            return new Snapshot(planId, digest, contentBytes, JSON.writeValueAsString(envelope).getBytes(StandardCharsets.UTF_8));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法序列化构建计划", exception);
        }
    }

    private record Snapshot(String planId, String planSha256, byte[] contentBytes, byte[] jsonBytes) implements BuildPlan {
        private Snapshot {
            contentBytes = contentBytes.clone();
            jsonBytes = jsonBytes.clone();
        }

        @Override
        public byte[] contentBytes() {
            return contentBytes.clone();
        }

        @Override
        public byte[] jsonBytes() {
            return jsonBytes.clone();
        }
    }
}
