package cn.allinmc.loom.engine.internal.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.AbstractKeyword;
import com.networknt.schema.BaseJsonValidator;
import com.networknt.schema.ExecutionContext;
import com.networknt.schema.JsonNodePath;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonValidator;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.ValidationContext;
import com.networknt.schema.ValidationMessage;
import java.util.Set;

/** NetworkNT 对路径形状的断言；类型及最大长度仍由原有 Schema 关键字负责。 */
final class PathKeyword extends AbstractKeyword {
    private static final String NAME = "allinmcPath";

    PathKeyword() {
        super(NAME);
    }

    @Override
    public JsonValidator newValidator(SchemaLocation location, JsonNodePath evaluationPath, JsonNode rule,
                                      JsonSchema parent, ValidationContext context) {
        var shape = PathShape.parse(rule.textValue());
        return new BaseJsonValidator(location, evaluationPath, rule, parent, () -> NAME, this, context, false) {
            @Override
            public Set<ValidationMessage> validate(ExecutionContext execution, JsonNode node, JsonNode root,
                                                   JsonNodePath instanceLocation) {
                if (!node.isTextual() || shape.accepts(node.textValue())) {
                    return Set.of();
                }
                return Set.of(message().instanceLocation(instanceLocation).instanceNode(node)
                        .message("{0}：不符合路径形状（{1}）").arguments(rule.textValue()).build());
            }
        };
    }
}
