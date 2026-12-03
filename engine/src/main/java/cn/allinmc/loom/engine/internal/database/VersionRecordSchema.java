package cn.allinmc.loom.engine.internal.database;

import cn.allinmc.loom.model.VersionDatabaseErrorCode;
import cn.allinmc.loom.model.VersionDatabaseException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** 使用现成 JSON Schema 库校验单条版本记录。 */
public final class VersionRecordSchema {
    private final JsonSchema schema;

    public VersionRecordSchema(Path schemaPath) {
        try {
            JsonNode schemaNode = new ObjectMapper().readTree(Files.readString(schemaPath));
            schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(schemaNode);
        } catch (IOException exception) {
            throw new VersionDatabaseException(
                    VersionDatabaseErrorCode.IO_FAILURE,
                    schemaPath.toString(),
                    "无法读取 JSON Schema：" + exception.getMessage());
        }
    }

    public static VersionRecordSchema forLocalSchema(JsonNode localSchema) {
        // 拦截一切额外文档加载，不让未解析的引用回落到库的文件、网络或类路径加载器。
        var factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012, builder ->
                builder.schemaLoaders(loaders -> loaders.add(iri -> {
                    throw new IllegalArgumentException("锁流程不允许加载外部 Schema 文档");
                })));
        return new VersionRecordSchema(localSchema, factory);
    }

    private VersionRecordSchema(JsonNode localSchema, JsonSchemaFactory factory) {
        schema = factory.getSchema(localSchema);
    }

    public void validate(JsonNode record, String fieldPath) {
        Set<ValidationMessage> errors = schema.validate(record);
        if (!errors.isEmpty()) {
            ValidationMessage first = errors.stream().findFirst().orElseThrow();
            String message = first.getMessage();
            String diagnosticPath = fieldPath + first.getInstanceLocation();
            if (message.contains("java")) {
                diagnosticPath += "/java";
            }
            throw new VersionDatabaseException(
                    VersionDatabaseErrorCode.SCHEMA_INVALID,
                    diagnosticPath,
                    first.getMessageKey(),
                    message);
        }
    }
}
