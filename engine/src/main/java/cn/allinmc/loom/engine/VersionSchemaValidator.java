package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.database.VersionRecordSchema;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;

/** 使用现成 JSON Schema 库校验单条版本记录。 */
public final class VersionSchemaValidator {
    private final VersionRecordSchema schema;

    public VersionSchemaValidator(Path schemaPath) {
        this(new VersionRecordSchema(schemaPath));
    }

    static VersionSchemaValidator forLocalSchema(JsonNode localSchema) {
        return new VersionSchemaValidator(VersionRecordSchema.forLocalSchema(localSchema));
    }

    private VersionSchemaValidator(VersionRecordSchema schema) {
        this.schema = schema;
    }

    public void validate(JsonNode record, String fieldPath) {
        schema.validate(record, fieldPath);
    }
}
