package cn.allinmc.loom.engine.internal.mapping;

import cn.allinmc.loom.model.MappingLockException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 限额读取本地 fixture 目录表，在校验通过后按记录 ID 索引。 */
public final class FixtureCatalogEntries {
    public static final String FIELD = "loom.mappings.fixtureCatalog";
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final Map<String, List<JsonNode>> targets = new HashMap<>();

    private FixtureCatalogEntries(JsonNode root) {
        root.get("targets").forEach(target -> targets.computeIfAbsent(target.get("recordId").textValue(),
                key -> new ArrayList<>()).add(target));
    }

    public static FixtureCatalogEntries read(Path path, Consumer<JsonNode> validate) {
        try (var stream = Files.newInputStream(path)) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw new MappingLockException("AICL-LOCK-INPUT", FIELD, "目录表不能超过 4 MiB");
            }
            // 不让解析器从字节自动探测 UTF-16，也不替换非法 UTF-8 字节。
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            JsonNode root = JSON.readTree(json);
            validate.accept(root);
            return new FixtureCatalogEntries(root);
        } catch (IOException e) {
            throw new MappingLockException("AICL-LOCK-INPUT", FIELD, "无法读取严格 UTF-8 JSON 目录表", e);
        }
    }

    public List<String> recordIds() {
        return targets.keySet().stream().sorted().toList();
    }

    public JsonNode target(String recordId) {
        var entries = targets.getOrDefault(recordId, List.of());
        if (entries.size() != 1) {
            throw new MappingLockException("AICL-LOCK-TARGET", FIELD + ".targets", "记录 " + recordId + " 必须恰好对应一项目录");
        }
        return entries.get(0);
    }
}
