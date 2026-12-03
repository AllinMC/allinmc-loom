package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.engine.internal.schema.PathSchemas;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

@DisplayName("构件调用清单 Schema 契约")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ArtifactManifestSchemaTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private JsonSchema schema;
    private JsonNode committed;

    @BeforeAll
    void loadPackagedSchema() throws IOException {
        try (InputStream input = ArtifactManifestSchemaTest.class.getResourceAsStream("/artifact-manifest.schema.json")) {
            assertNotNull(input, "引擎类路径根应包含构件清单 Schema");
            schema = PathSchemas.compile(JSON.readTree(input));
        }
        committed = JSON.readTree(ArtifactManifestCodec.canonicalJson(new ArtifactInvocationManifest(
                1,
                "invocation-1",
                "target-1",
                ArtifactInvocationManifest.Status.COMMITTED,
                new ArtifactInvocationManifest.Artifact(
                        ArtifactPublicationResult.StorageKind.SHARED,
                        "objects/sha256/aa/" + "a".repeat(64) + ".jar",
                        "a".repeat(64),
                        42),
                null,
                null)));
    }

    @Test
    @DisplayName("规范提交清单应通过打包后的 Schema")
    void acceptsCanonicalCommittedManifest() {
        assertTrue(schema.validate(committed).isEmpty(), "规范提交清单必须通过 Schema");
    }

    @Test
    @DisplayName("Schema 应拒绝未知字段、错误摘要和非法状态字段")
    void rejectsMalformedManifestShape() throws IOException {
        JsonNode unknown = JSON.readTree(new String(
                ArtifactManifestCodec.write(ArtifactManifestCodec.read(committed.toString().getBytes(StandardCharsets.UTF_8))),
                StandardCharsets.UTF_8));
        ((com.fasterxml.jackson.databind.node.ObjectNode) unknown).put("unknown", true);
        assertFalse(schema.validate(unknown).isEmpty(), "未知字段必须被 Schema 拒绝");

        var invalidDigest = committed.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) invalidDigest.at("/artifact")).put("sha256", "A".repeat(64));
        assertFalse(schema.validate(invalidDigest).isEmpty(), "大写摘要必须被 Schema 拒绝");

        var invalidStatus = committed.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) invalidStatus).put("status", "UNKNOWN");
        assertFalse(schema.validate(invalidStatus).isEmpty(), "未知状态必须被 Schema 拒绝");
    }
}
