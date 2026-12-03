package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.engine.internal.schema.PathSchemas;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.networknt.schema.InvalidSchemaException;
import com.networknt.schema.JsonSchemaException;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.PathType;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class PathSchemasTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DIALECT = "urn:allinmc:loom:schema:path:v1";
    private static final String VOCABULARY = "urn:allinmc:loom:vocab:path:v1";

    @ParameterizedTest(name = "{0} 无必需词汇时必须拒绝")
    @ValueSource(strings = {"artifact-manifest", "build-plan", "mapping-lock", "planner-input"})
    @DisplayName("即使从类路径提供元 Schema，未注册的 NetworkNT 也必须拒绝必需词汇")
    void rejectsDialectWithoutVocabulary(String name) throws IOException {
        var document = readSchema(name);
        assertEquals(DIALECT, document.path("$schema").textValue(), "四份 Schema 必须显式声明方言");
        assertEquals("https://allinmc.cn/schemas/" + name + ".schema.json", document.path("$id").textValue(),
                "Schema 的既有身份不应随方言变化");
        var meta = readSchema("allinmc-path");
        assertEquals(DIALECT, meta.path("$id").textValue(), "包内元 Schema 必须声明相同身份");
        assertEquals(Boolean.TRUE, meta.path("$vocabulary").path(VOCABULARY).booleanValue(), "路径词汇必须标为必需");
        String localMeta = JSON.writeValueAsString(meta);
        var factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012, builder -> builder
                .schemaLoaders(loaders -> loaders.schemas(iri -> DIALECT.equals(iri) ? localMeta : null).add(iri -> {
                    throw new AssertionError("测试不允许访问其他 Schema：" + iri);
                })));
        var config = SchemaValidatorsConfig.builder().preloadJsonSchema(false).build();
        var failure = assertThrows(InvalidSchemaException.class, () -> factory.getSchema(document, config),
                "未实现路径词汇的通用校验器不能静默放行");
        assertTrue(failure.getMessage().contains("unknown required vocabulary '" + VOCABULARY + "'"),
                "应明确因不支持必需词汇而失败，而不是找不到元 Schema");
    }

    @Test
    @DisplayName("引擎在初始化时本地阻断外部引用")
    void rejectsExternalReference() {
        var document = JSON.createObjectNode().put("$schema", DIALECT)
                .put("$ref", "https://offline.invalid/external.schema.json");
        var failure = assertThrows(JsonSchemaException.class, () -> PathSchemas.compile(document),
                "引擎不得尝试解析包外文档");
        assertTrue(failure.getCause() instanceof IllegalStateException,
                "应由引擎离线阻断器抛出，而不是由网络或通用加载器报错");
        assertEquals("路径 Schema 不允许加载外部文档", failure.getCause().getMessage(),
                "应明确拒绝加载引用");
    }

    @Test
    @DisplayName("路径规则不是可忽略的 format，实例定位仍使用配置的 JSON Pointer")
    void assertsPathWithFormatsDisabled() throws IOException {
        var config = SchemaValidatorsConfig.builder().pathType(PathType.JSON_POINTER)
                .formatAssertionsEnabled(false).preloadJsonSchema(false).build();
        var schema = PathSchemas.compile(readSchema("artifact-manifest"), config);
        var input = JSON.readTree("""
                {"schema":1,"invocationId":"ok","target":"ok","status":"VERIFIED",
                 "artifact":{"storageKind":"SHARED","relativePath":"/tmp/a","sha256":"%s","size":1}}
                """.formatted("f".repeat(64)));
        var errors = schema.validate(input);
        assertTrue(errors.stream().anyMatch(error -> "allinmcPath".equals(error.getType())
                        && "/artifact/relativePath".equals(error.getInstanceLocation().toString())),
                "禁用 format 也应在构件路径字段返回路径断言错误");
    }

    @ParameterizedTest(name = "{0} 的 {1} 保留旧形状边界")
    @MethodSource("pathShapes")
    @DisplayName("路径词汇保留冻结的 Schema 接受与拒绝语义")
    void preservesFrozenShape(String name, String definition, List<String> accepted, List<String> rejected)
            throws IOException {
        var document = readSchema(name);
        var isolated = JSON.createObjectNode().put("$schema", DIALECT).put("$ref", "#/$defs/" + definition)
                .set("$defs", document.path("$defs"));
        var schema = PathSchemas.compile(isolated);
        for (String value : accepted) {
            assertTrue(schema.validate(TextNode.valueOf(value)).isEmpty(), () -> "此值原应接受：" + TextNode.valueOf(value));
        }
        for (String value : rejected) {
            assertTrue(!schema.validate(TextNode.valueOf(value)).isEmpty(), () -> "此值原应拒绝：" + TextNode.valueOf(value));
        }
    }

    private static Stream<Arguments> pathShapes() {
        return Stream.of(
                Arguments.of("artifact-manifest", "relativePath",
                        List.of("obj/", "FILE:x", "C:relative", "a\r\n", "\u0085", "a\u2028\\../x", "a/..\u0085b"),
                        List.of("", "file:x", "C:/x", "d:\\x", "/x", "a\\b", "a//b", "a/../", "a/.\u2028", "a\0b")),
                Arguments.of("artifact-manifest", "token", List.of("..", "_id", "x\r\n", "a".repeat(128)),
                        List.of("", "id~", "id/id", "a".repeat(129), "x\nmore")),
                Arguments.of("build-plan", "planId", List.of("a-._", "a".repeat(128)),
                        List.of("", "_a", "a~", "a\u2029", "a\r\n", "a".repeat(129))),
                Arguments.of("mapping-lock", "sourceUri", List.of("fixture://a~/b_", "fixture://A/a\r\n", "fixture://A/a\u2028"),
                        List.of("FIXTURE://A/a", "fixture://~a/b", "fixture://a/_b", "fixture://a/b/", "fixture://a/b\u0085c")),
                Arguments.of("planner-input", "portablePath", List.of("a/../", "a\\b", "C:drive-relative", "file:/x", "a\0", "x\u2028"),
                        List.of("", "/x", "\\x", "C:/x", "z:\\x", "a\r", "x\ny")),
                Arguments.of("planner-input", "uriComponentId", List.of("~", "_a", ".\u2028", "x\u0085"),
                        List.of("", ".", "..", "a\r\n", "a/b", "pre00000000-0000-0000-0000-000000000001post")));
    }

    private static JsonNode readSchema(String name) throws IOException {
        try (var input = PathSchemasTest.class.getResourceAsStream("/" + name + ".schema.json")) {
            assertNotNull(input, "必须从类路径根读取随包 Schema：" + name);
            return JSON.readTree(input);
        }
    }
}
