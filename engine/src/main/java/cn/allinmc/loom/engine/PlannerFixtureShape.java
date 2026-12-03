package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.schema.PathSchemas;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.PathType;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.ValidationMessage;
import java.io.IOException;
import java.io.InputStream;
import java.util.Comparator;
import java.util.Set;

/** 使用引擎包内的 Schema 校验已经解析的 Planner fixture。 */
final class PlannerFixtureShape {
    private static final String SCHEMA_ERROR = "包内 planner-input v1 Schema 缺失、损坏或无法读取";
    private static final Comparator<ValidationMessage> ERROR_ORDER = Comparator
            .comparing((ValidationMessage error) -> error.getInstanceLocation().toString())
            .thenComparing(ValidationMessage::getType);

    private PlannerFixtureShape() {
    }

    static void validate(JsonNode root) {
        JsonSchema schema = SchemaHolder.SCHEMA;
        if (schema == null) {
            throw new IllegalStateException(SCHEMA_ERROR);
        }
        Set<ValidationMessage> errors;
        try {
            errors = schema.validate(root);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("无法使用包内 planner-input v1 Schema 校验 fixture");
        }
        ValidationMessage first = errors.stream().min(ERROR_ORDER).orElse(null);
        if (first != null) {
            throw new IllegalArgumentException("fixture 字段 " + first.getInstanceLocation()
                    + "：不符合 planner-input v1 形状（" + first.getType() + "）");
        }
    }

    private static JsonSchema loadSchema() {
        try (InputStream input = PlannerFixtureShape.class.getResourceAsStream("/planner-input.schema.json")) {
            if (input == null) {
                return null;
            }
            JsonNode document = new ObjectMapper()
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .readTree(input);
            var config = SchemaValidatorsConfig.builder()
                    .pathType(PathType.JSON_POINTER)
                    .failFast(false)
                    .executionContextCustomizer((execution, context) -> execution.getExecutionConfig().setDebugEnabled(false))
                    .preloadJsonSchema(false)
                    .build();
            return PathSchemas.compile(document, config);
        } catch (IOException | RuntimeException exception) {
            // 不传播底层消息，也不让静态初始化把部署错误包装成 Error。
            return null;
        }
    }

    private static final class SchemaHolder {
        private static final JsonSchema SCHEMA = loadSchema();
    }
}
