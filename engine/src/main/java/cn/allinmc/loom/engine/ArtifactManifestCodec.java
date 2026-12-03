package cn.allinmc.loom.engine;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 清单 v1 的严格规范 JSON 编解码器。 */
public final class ArtifactManifestCodec {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .disable(SerializationFeature.INDENT_OUTPUT)
            .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES)
            .build();
    private static final Set<String> ROOT_FIELDS = Set.of(
            "schema", "invocationId", "target", "status", "artifact", "inputs", "diagnostic");
    private static final Set<String> ARTIFACT_FIELDS = Set.of("storageKind", "relativePath", "sha256", "size");
    private static final Set<String> INPUT_FIELDS = Set.of("inputKey", "planSha256", "targetIdentity");
    private static final Set<String> DIAGNOSTIC_FIELDS = Set.of("code", "fieldPath", "message");

    private ArtifactManifestCodec() {
    }

    public static ArtifactInvocationManifest read(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw error(ArtifactManifestException.FORMAT_CODE, "$", "清单字节不能为空");
        }
        if (hasUtf8Bom(bytes)) {
            throw error(ArtifactManifestException.FORMAT_CODE, "$", "清单不得包含 BOM");
        }
        JsonNode root = parse(bytes);
        requireObjectFields(root, ROOT_FIELDS, "$" );
        int schema = requiredInt(root, "schema", "schema");
        if (schema != 1) {
            throw error(ArtifactManifestException.VERSION_CODE, "schema", "只支持清单版本 1");
        }
        ArtifactInvocationManifest value = fromTree(root);
        return value;
    }

    public static byte[] write(ArtifactInvocationManifest value) {
        return canonicalJson(value).getBytes(StandardCharsets.UTF_8);
    }

    public static String canonicalJson(ArtifactInvocationManifest value) {
        if (value == null) {
            throw error(ArtifactManifestException.FORMAT_CODE, "$", "清单模型不能为空");
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", value.schema());
        root.put("invocationId", value.invocationId());
        root.put("target", value.targetToken());
        root.put("status", value.status().name());
        if (value.artifact() != null) {
            root.put("artifact", artifact(value.artifact()));
        }
        if (value.inputs() != null) {
            Map<String, Object> inputs = inputs(value.inputs());
            if (!inputs.isEmpty()) {
                root.put("inputs", inputs);
            }
        }
        if (value.diagnostic() != null) {
            root.put("diagnostic", diagnostic(value.diagnostic()));
        }
        try {
            return MAPPER.writeValueAsString(root);
        } catch (IOException exception) {
            throw error(ArtifactManifestException.FORMAT_CODE, "$", "无法编码清单", exception);
        }
    }

    private static JsonNode parse(byte[] bytes) {
        String text = decodeUtf8(bytes);
        try (JsonParser parser = MAPPER.getFactory().createParser(text)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw error(ArtifactManifestException.FORMAT_CODE, "$", "清单根值必须是对象");
            }
            JsonNode root = MAPPER.readTree(parser);
            if (parser.nextToken() != null) {
                throw error(ArtifactManifestException.FORMAT_CODE, "$", "清单不得包含尾随 JSON 值");
            }
            rejectUnpairedSurrogates(root, "$" );
            return root;
        } catch (ArtifactManifestException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw error(ArtifactManifestException.FORMAT_CODE, "$", "清单不是合法 JSON", exception);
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
            throw error(ArtifactManifestException.FORMAT_CODE, "$", "清单必须是严格 UTF-8", exception);
        }
    }

    private static ArtifactInvocationManifest fromTree(JsonNode root) {
        String invocationId = requiredText(root, "invocationId", "invocationId");
        String targetToken = requiredText(root, "target", "target");
        String statusText = requiredText(root, "status", "status");
        ArtifactInvocationManifest.Status status;
        try {
            status = ArtifactInvocationManifest.Status.valueOf(statusText);
        } catch (IllegalArgumentException exception) {
            throw error(ArtifactManifestException.FORMAT_CODE, "status", "状态值不受支持");
        }
        ArtifactInvocationManifest.Artifact artifact = null;
        JsonNode artifactNode = optionalNode(root, "artifact");
        if (artifactNode != null && !artifactNode.isNull()) {
            requireObjectFields(artifactNode, ARTIFACT_FIELDS, "artifact");
            artifact = new ArtifactInvocationManifest.Artifact(
                    enumValue(artifactNode, "storageKind", ArtifactPublicationResult.StorageKind.class, "artifact.storageKind"),
                    requiredText(artifactNode, "relativePath", "artifact.relativePath"),
                    requiredText(artifactNode, "sha256", "artifact.sha256"),
                    requiredLong(artifactNode, "size", "artifact.size"));
        }
        ArtifactInvocationManifest.Inputs inputs = null;
        JsonNode inputsNode = optionalNode(root, "inputs");
        if (inputsNode != null && !inputsNode.isNull()) {
            requireObjectFields(inputsNode, INPUT_FIELDS, "inputs");
            inputs = new ArtifactInvocationManifest.Inputs(
                    nullableText(inputsNode, "inputKey", "inputs.inputKey"),
                    nullableText(inputsNode, "planSha256", "inputs.planSha256"),
                    nullableText(inputsNode, "targetIdentity", "inputs.targetIdentity"));
        }
        ArtifactInvocationManifest.Diagnostic diagnostic = null;
        JsonNode diagnosticNode = optionalNode(root, "diagnostic");
        if (diagnosticNode != null && !diagnosticNode.isNull()) {
            requireObjectFields(diagnosticNode, DIAGNOSTIC_FIELDS, "diagnostic");
            diagnostic = new ArtifactInvocationManifest.Diagnostic(
                    requiredText(diagnosticNode, "code", "diagnostic.code"),
                    requiredText(diagnosticNode, "fieldPath", "diagnostic.fieldPath"),
                    requiredText(diagnosticNode, "message", "diagnostic.message"));
        }
        return new ArtifactInvocationManifest(1, invocationId, targetToken, status, artifact, inputs, diagnostic);
    }

    private static Map<String, Object> artifact(ArtifactInvocationManifest.Artifact value) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("storageKind", value.storageKind().name());
        fields.put("relativePath", value.relativePath());
        fields.put("sha256", value.sha256());
        fields.put("size", value.size());
        return fields;
    }

    private static Map<String, Object> inputs(ArtifactInvocationManifest.Inputs value) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (value.inputKey() != null) {
            fields.put("inputKey", value.inputKey());
        }
        if (value.planSha256() != null) {
            fields.put("planSha256", value.planSha256());
        }
        if (value.targetIdentity() != null) {
            fields.put("targetIdentity", value.targetIdentity());
        }
        return fields;
    }

    private static Map<String, Object> diagnostic(ArtifactInvocationManifest.Diagnostic value) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("code", value.code());
        fields.put("fieldPath", value.fieldPath());
        fields.put("message", value.message());
        return fields;
    }

    private static void requireObjectFields(JsonNode node, Set<String> allowed, String fieldPath) {
        if (node == null || !node.isObject()) {
            throw error(ArtifactManifestException.FORMAT_CODE, fieldPath, "字段必须是对象");
        }
        Iterator<String> names = node.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (!allowed.contains(name)) {
                throw error(ArtifactManifestException.FORMAT_CODE, fieldPath + "." + name, "包含未知字段");
            }
        }
    }

    private static JsonNode optionalNode(JsonNode parent, String name) {
        return parent.get(name);
    }

    private static String requiredText(JsonNode node, String name, String fieldPath) {
        JsonNode value = node.get(name);
        if (value == null || !value.isTextual() || value.textValue().isEmpty()) {
            throw error(ArtifactManifestException.FORMAT_CODE, fieldPath, "字段必须是非空字符串");
        }
        return value.textValue();
    }

    private static String nullableText(JsonNode node, String name, String fieldPath) {
        JsonNode value = node.get(name);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual() || value.textValue().isEmpty()) {
            throw error(ArtifactManifestException.FORMAT_CODE, fieldPath, "字段必须是非空字符串或 null");
        }
        return value.textValue();
    }

    private static int requiredInt(JsonNode node, String name, String fieldPath) {
        JsonNode value = node.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw error(ArtifactManifestException.FORMAT_CODE, fieldPath, "字段必须是整数");
        }
        return value.intValue();
    }

    private static long requiredLong(JsonNode node, String name, String fieldPath) {
        JsonNode value = node.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw error(ArtifactManifestException.FORMAT_CODE, fieldPath, "字段必须是 64 位整数");
        }
        return value.longValue();
    }

    private static <T extends Enum<T>> T enumValue(JsonNode node, String name, Class<T> type, String fieldPath) {
        String value = requiredText(node, name, fieldPath);
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException exception) {
            throw error(ArtifactManifestException.FORMAT_CODE, fieldPath, "枚举值不受支持");
        }
    }

    private static void rejectUnpairedSurrogates(JsonNode node, String fieldPath) {
        if (node.isTextual()) {
            String value = node.textValue();
            for (int index = 0; index < value.length(); index++) {
                char character = value.charAt(index);
                if (Character.isHighSurrogate(character)) {
                    if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(index + 1))) {
                        throw error(ArtifactManifestException.FORMAT_CODE, fieldPath, "文本包含非法 Unicode");
                    }
                    index++;
                } else if (Character.isLowSurrogate(character)) {
                    throw error(ArtifactManifestException.FORMAT_CODE, fieldPath, "文本包含非法 Unicode");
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
        return bytes.length >= 3 && (bytes[0] & 0xff) == 0xef && (bytes[1] & 0xff) == 0xbb
                && (bytes[2] & 0xff) == 0xbf;
    }

    private static ArtifactManifestException error(String code, String fieldPath, String message) {
        return ArtifactManifestException.of(code, fieldPath, message);
    }

    private static ArtifactManifestException error(String code, String fieldPath, String message, Throwable cause) {
        return ArtifactManifestException.of(code, fieldPath, message, cause);
    }
}
