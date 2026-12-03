package cn.allinmc.loom.engine.internal.schema;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonMetaSchema;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.Vocabulary;
import java.io.IOException;
import java.util.HashMap;

/** 只为随包路径方言注册必需词汇；所有实例 Schema 引用必须可在同一文档内解析。 */
public final class PathSchemas {
    private static final String DIALECT = "urn:allinmc:loom:schema:path:v1";
    private static final String VOCABULARY = "urn:allinmc:loom:vocab:path:v1";
    private static final SpecVersion.VersionFlag DRAFT = SpecVersion.VersionFlag.V202012;

    private PathSchemas() {
    }

    public static JsonSchema compile(JsonNode document) {
        return compile(document, SchemaValidatorsConfig.builder().preloadJsonSchema(false).build());
    }

    public static JsonSchema compile(JsonNode document, SchemaValidatorsConfig config) {
        if (document == null || !DIALECT.equals(document.path("$schema").textValue())) {
            throw new IllegalArgumentException("路径 Schema 必须声明包内路径方言");
        }
        var factory = JsonSchemaFactory.getInstance(DRAFT, builder -> builder.metaSchema(pathDialect())
                .schemaLoaders(loaders -> loaders.add(iri -> {
                    throw new IllegalStateException("路径 Schema 不允许加载外部文档");
                })));
        var schema = factory.getSchema(document, config);
        // 库自动预加载可以吞掉坏引用异常；显式初始化将其作为部署错误报告。
        schema.initializeValidators();
        return schema;
    }

    private static JsonMetaSchema pathDialect() {
        var standard = JsonMetaSchema.getV202012();
        var expected = new HashMap<>(standard.getVocabularies());
        expected.put(VOCABULARY, true);
        var meta = readDialect();
        var vocabulary = meta.path("$vocabulary");
        if (!DIALECT.equals(meta.path("$id").textValue()) || !DRAFT.getId().equals(meta.path("$schema").textValue())
                || !vocabulary.isObject() || vocabulary.size() != expected.size()
                || expected.entrySet().stream().anyMatch(entry -> {
                    var required = vocabulary.path(entry.getKey());
                    return !required.isBoolean() || required.booleanValue() != entry.getValue();
                })) {
            throw new IllegalStateException("包内路径方言的元 Schema 无效");
        }
        var paths = new Vocabulary(VOCABULARY, new PathKeyword());
        return JsonMetaSchema.builder(DIALECT, standard).vocabularies(expected)
                .vocabularyFactory(iri -> VOCABULARY.equals(iri) ? paths : null).build();
    }

    private static JsonNode readDialect() {
        try (var input = PathSchemas.class.getResourceAsStream("/allinmc-path.schema.json")) {
            if (input != null) {
                var meta = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(input);
                if (meta != null && meta.isObject()) {
                    return meta;
                }
            }
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取包内路径方言的元 Schema", exception);
        }
        throw new IllegalStateException("包内路径方言的元 Schema 缺失或无效");
    }
}
