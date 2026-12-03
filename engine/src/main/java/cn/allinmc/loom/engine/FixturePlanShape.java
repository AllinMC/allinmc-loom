package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.schema.PathSchemas;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.PathType;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.ValidationMessage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

/** 对计划信封做严格的本地形状校验，并从原始正文区段验证摘要。 */
final class FixturePlanShape {
    private static final String CONTENT = "/content";
    private static final String PLAN_ID = "/planId";
    private static final String PLAN_SHA256 = "/planSha256";
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .disable(JsonFactory.Feature.CHARSET_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build());

    private FixturePlanShape() {
    }

    static JsonNode read(byte[] bytes, String expectedPlanId) {
        var parsed = parse(bytes);
        var document = parsed.document();
        var content = document.get("content");
        if (content != null && content.isObject()) {
            var version = content.path("schemaVersion");
            if (!version.isInt() || version.intValue() != 1) {
                throw invalid("/content/schemaVersion", "计划正文必须声明整数版本 1");
            }
        }
        validateSchema(document);
        if (!document.get("planId").textValue().equals(expectedPlanId)) {
            throw invalid(PLAN_ID, "计划不属于预期调用");
        }
        // 只散列正文对象首尾花括号之间的原始字节，保留原来的转义、空白和键序。
        if (parsed.start() < 0 || parsed.end() > bytes.length || parsed.end() <= parsed.start()) {
            throw invalid(CONTENT, "无法定位计划的原始正文区段");
        }
        var body = Arrays.copyOfRange(bytes, parsed.start(), parsed.end());
        if (!ChecksumVerifier.sha256(body).equals(document.get("planSha256").textValue())) {
            throw invalid(PLAN_SHA256, "计划摘要不匹配原始正文字节");
        }
        return document;
    }

    static FixtureExecutionException invalid(String fieldPath, String message) {
        return new FixtureExecutionException("AICL-EXECUTION-PLAN-INVALID", fieldPath, message);
    }

    private static Parsed parse(byte[] bytes) {
        if (bytes == null) {
            throw invalid(CONTENT, "缺少计划字节");
        }
        try {
            // 解码器拒绝无效编码；解析器只读同一份字节，不探测其他编码。
            var decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
            if (decoded.hasRemaining() && decoded.get(0) == '\ufeff') {
                throw invalid(CONTENT, "计划不得包含字节顺序标记");
            }
            try (var parser = JSON.getFactory().createParser(bytes)) {
                if (parser.nextToken() != JsonToken.START_OBJECT) {
                    throw invalid(CONTENT, "计划必须是单个 JSON 对象");
                }
                var document = JSON.createObjectNode();
                int start = -1;
                int end = -1;
                while (parser.nextToken() == JsonToken.FIELD_NAME) {
                    String name = parser.currentName();
                    boolean body = parser.nextToken() == JsonToken.START_OBJECT && name.equals("content");
                    if (body) {
                        start = Math.toIntExact(parser.currentTokenLocation().getByteOffset());
                    }
                    document.set(name, JSON.readTree(parser));
                    if (body) {
                        end = Math.toIntExact(parser.currentLocation().getByteOffset());
                    }
                }
                if (!parser.hasToken(JsonToken.END_OBJECT) || parser.nextToken() != null) {
                    throw invalid(CONTENT, "计划必须是单个 JSON 对象");
                }
                return new Parsed(document, start, end);
            }
        } catch (IOException exception) {
            throw invalid(CONTENT, "计划不是严格 UTF-8 编码的单根 JSON");
        }
    }

    private static void validateSchema(JsonNode document) {
        var schema = SchemaHolder.SCHEMA;
        if (schema == null) {
            throw invalid(CONTENT, "包内计划 v1 Schema 缺失或无法加载");
        }
        Set<ValidationMessage> errors;
        try {
            errors = schema.validate(document);
        } catch (RuntimeException exception) {
            throw invalid(CONTENT, "无法使用包内计划 v1 Schema 校验计划");
        }
        if (!errors.isEmpty()) {
            String field = errors.stream().map(error -> error.getInstanceLocation().toString())
                    .filter(path -> path.equals(PLAN_ID) || path.equals(PLAN_SHA256))
                    .sorted().findFirst().orElse(CONTENT);
            throw invalid(field, "计划不符合包内 v1 Schema 的形状");
        }
    }

    private static JsonSchema loadSchema() {
        try (var input = FixturePlanShape.class.getResourceAsStream("/build-plan.schema.json")) {
            if (input == null) {
                return null;
            }
            JsonNode document = JSON.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(input);
            var config = SchemaValidatorsConfig.builder().pathType(PathType.JSON_POINTER)
                    .executionContextCustomizer((execution, context) -> execution.getExecutionConfig().setDebugEnabled(false))
                    .preloadJsonSchema(false).build();
            return PathSchemas.compile(document, config);
        } catch (IOException | RuntimeException exception) {
            return null;
        }
    }

    private static final class SchemaHolder {
        private static final JsonSchema SCHEMA = loadSchema();
    }

    private record Parsed(JsonNode document, int start, int end) {
    }
}
