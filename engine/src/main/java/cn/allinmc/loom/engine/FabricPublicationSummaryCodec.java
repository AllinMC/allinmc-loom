package cn.allinmc.loom.engine;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Fabric 发布摘要的严格规范 JSON 编解码器。 */
public final class FabricPublicationSummaryCodec {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .disable(SerializationFeature.INDENT_OUTPUT)
            .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES)
            .build();
    private static final Set<String> ROOT_FIELDS = Set.of(
            "schema",
            "targetIdentity",
            "toolchainIdentity",
            "mappingIdentity",
            "provenanceIdentity",
            "inputKey",
            "planSha256",
            "compileIdentity",
            "remapIdentity",
            "overlayIdentity",
            "result");
    private static final Set<String> RESULT_FIELDS = Set.of("storageKind", "relativePath", "sha256", "size");

    private FabricPublicationSummaryCodec() {
    }

    public static byte[] write(FabricPublicationSummary value) {
        return canonicalJson(value).getBytes(StandardCharsets.UTF_8);
    }

    public static String canonicalJson(FabricPublicationSummary value) {
        if (value == null) {
            throw error("$", "摘要模型不能为空");
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", value.schema());
        root.put("targetIdentity", value.targetIdentity());
        root.put("toolchainIdentity", value.toolchainIdentity());
        root.put("mappingIdentity", value.mappingIdentity());
        root.put("provenanceIdentity", value.provenanceIdentity());
        root.put("inputKey", value.inputKey());
        root.put("planSha256", value.planSha256());
        root.put("compileIdentity", value.compileIdentity());
        root.put("remapIdentity", value.remapIdentity());
        root.put("overlayIdentity", value.overlayIdentity());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("storageKind", value.result().storageKind().name());
        result.put("relativePath", value.result().relativePath());
        result.put("sha256", value.result().sha256());
        result.put("size", value.result().size());
        root.put("result", result);
        try {
            return MAPPER.writeValueAsString(root);
        } catch (java.io.IOException exception) {
            throw error("$", "无法编码 Fabric 发布摘要", exception);
        }
    }

    public static FabricPublicationSummary read(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw error("$", "摘要字节不能为空");
        }
        if (hasUtf8Bom(bytes)) {
            throw error("$", "摘要不得包含 BOM");
        }
        JsonNode root = parse(bytes);
        requireObjectFields(root, ROOT_FIELDS, "$" );
        JsonNode result = root.get("result");
        requireObjectFields(result, RESULT_FIELDS, "result");
        return new FabricPublicationSummary(
                requiredInt(root, "schema", "schema"),
                requiredText(root, "targetIdentity", "targetIdentity"),
                requiredText(root, "toolchainIdentity", "toolchainIdentity"),
                requiredText(root, "mappingIdentity", "mappingIdentity"),
                requiredText(root, "provenanceIdentity", "provenanceIdentity"),
                requiredText(root, "inputKey", "inputKey"),
                requiredText(root, "planSha256", "planSha256"),
                requiredText(root, "compileIdentity", "compileIdentity"),
                requiredText(root, "remapIdentity", "remapIdentity"),
                requiredText(root, "overlayIdentity", "overlayIdentity"),
                new FabricPublicationSummary.Result(
                        enumValue(result, "storageKind", ArtifactPublicationResult.StorageKind.class, "result.storageKind"),
                        requiredText(result, "relativePath", "result.relativePath"),
                        requiredText(result, "sha256", "result.sha256"),
                        requiredLong(result, "size", "result.size")));
    }

    private static JsonNode parse(byte[] bytes) {
        String text = decodeUtf8(bytes);
        try (JsonParser parser = MAPPER.getFactory().createParser(text)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw error("$", "摘要根值必须是对象");
            }
            JsonNode root = MAPPER.readTree(parser);
            if (parser.nextToken() != null) {
                throw error("$", "摘要不得包含尾随 JSON 值");
            }
            rejectUnpairedSurrogates(root, "$" );
            return root;
        } catch (FabricPublicationException exception) {
            throw exception;
        } catch (java.io.IOException | RuntimeException exception) {
            throw error("$", "摘要不是合法 JSON", exception);
        }
    }

    private static String decodeUtf8(byte[] bytes) {
        try {
            CharBuffer text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes));
            return text.toString();
        } catch (CharacterCodingException exception) {
            throw error("$", "摘要不是合法 UTF-8", exception);
        }
    }

    private static void requireObjectFields(JsonNode node, Set<String> allowed, String fieldPath) {
        if (node == null || !node.isObject()) {
            throw error(fieldPath, "字段必须是对象");
        }
        Iterator<String> names = node.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (!allowed.contains(name)) {
                throw error(fieldPath + "." + name, "包含未知字段");
            }
        }
    }

    private static String requiredText(JsonNode node, String name, String fieldPath) {
        JsonNode value = node.get(name);
        if (value == null || !value.isTextual() || value.textValue().isEmpty()) {
            throw error(fieldPath, "字段必须是非空字符串");
        }
        return value.textValue();
    }

    private static int requiredInt(JsonNode node, String name, String fieldPath) {
        JsonNode value = node.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw error(fieldPath, "字段必须是整数");
        }
        return value.intValue();
    }

    private static long requiredLong(JsonNode node, String name, String fieldPath) {
        JsonNode value = node.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw error(fieldPath, "字段必须是 64 位整数");
        }
        return value.longValue();
    }

    private static <T extends Enum<T>> T enumValue(JsonNode node, String name, Class<T> type, String fieldPath) {
        String value = requiredText(node, name, fieldPath);
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException exception) {
            throw error(fieldPath, "枚举值不受支持", exception);
        }
    }

    private static void rejectUnpairedSurrogates(JsonNode node, String fieldPath) {
        if (node.isTextual()) {
            String value = node.textValue();
            for (int index = 0; index < value.length(); index++) {
                char character = value.charAt(index);
                if (Character.isHighSurrogate(character)) {
                    if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(index + 1))) {
                        throw error(fieldPath, "文本包含非法 Unicode");
                    }
                    index++;
                } else if (Character.isLowSurrogate(character)) {
                    throw error(fieldPath, "文本包含非法 Unicode");
                }
            }
        } else if (node.isContainerNode()) {
            Iterator<JsonNode> values = node.elements();
            while (values.hasNext()) {
                rejectUnpairedSurrogates(values.next(), fieldPath);
            }
        }
    }

    private static boolean hasUtf8Bom(byte[] bytes) {
        return bytes.length >= 3 && (bytes[0] & 0xff) == 0xef
                && (bytes[1] & 0xff) == 0xbb && (bytes[2] & 0xff) == 0xbf;
    }

    private static FabricPublicationException error(String fieldPath, String message) {
        return new FabricPublicationException(FabricPublicationException.SUMMARY_CODE, fieldPath, message);
    }

    private static FabricPublicationException error(String fieldPath, String message, Throwable cause) {
        return new FabricPublicationException(FabricPublicationException.SUMMARY_CODE, fieldPath, message, cause);
    }
}
