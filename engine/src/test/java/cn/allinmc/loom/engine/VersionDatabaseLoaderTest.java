package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.TargetQuery;
import cn.allinmc.loom.model.TargetSelection;
import cn.allinmc.loom.model.TargetSkipReasonCode;
import cn.allinmc.loom.model.VersionDatabaseErrorCode;
import cn.allinmc.loom.model.VersionDatabaseException;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VersionDatabaseLoaderTest {
    private static final String FIXTURE_RESOURCE = "/fixtures/version-database.json";

    @Test
    @DisplayName("合法 unverified fixture 应通过 Schema、摘要和 provenance 校验")
    void validFixtureLoadsAsUnverifiedSnapshot(@TempDir Path directory) throws IOException {
        Path snapshotPath = copyFixture(directory);
        VersionDatabaseSnapshot snapshot = loader(directory).load(snapshotPath, digestPath(snapshotPath));

        assertEquals("phase-2-test-fixture", snapshot.snapshotId(), "快照身份应保持稳定");
        assertEquals(1, snapshot.records().size(), "fixture 应包含一条记录");
        assertEquals(DatabaseStatus.UNVERIFIED, snapshot.records().get(0).status(), "fixture 必须是 unverified");
        assertEquals(null, snapshot.records().get(0).loaderVersion(), "fixture 不应虚构 Loader 发行版本");
    }

    @Test
    @DisplayName("records 输入顺序变化时内容摘要语义应保持稳定")
    void recordsOrderDoesNotChangeContentDigest(@TempDir Path directory) throws IOException {
        Path ordered = writeOrderedFixture(directory.resolve("ordered"), false);
        Path reversed = writeOrderedFixture(directory.resolve("reversed"), true);

        VersionDatabaseSnapshot orderedSnapshot = loader(ordered.getParent()).load(ordered, digestPath(ordered));
        VersionDatabaseSnapshot reversedSnapshot = loader(reversed.getParent()).load(reversed, digestPath(reversed));

        assertEquals(
                orderedSnapshot.contentSha256(),
                reversedSnapshot.contentSha256(),
                "records 输入顺序变化不应改变规范化内容摘要");
        assertEquals(
                List.of("test-unverified-fabric", "test-unverified-second"),
                orderedSnapshot.records().stream().map(record -> record.id()).toList(),
                "加载后的记录应按 id 稳定排序");
    }

    @Test
    @DisplayName("摘要不匹配应返回稳定错误码")
    void digestMismatchIsRejected(@TempDir Path directory) throws IOException {
        Path snapshotPath = copyFixture(directory);
        Path digest = digestPath(snapshotPath);
        Files.writeString(digest, "0000000000000000000000000000000000000000000000000000000000000000\n");

        VersionDatabaseException exception =
                assertThrows(VersionDatabaseException.class, () -> loader(directory).load(snapshotPath, digest));

        assertEquals(VersionDatabaseErrorCode.DIGEST_MISMATCH, exception.errorCode(), "应报告摘要不匹配");
    }

    @Test
    @DisplayName("输入字节改变但保留旧摘要应失败")
    void changedBytesWithOldDigestAreRejected(@TempDir Path directory) throws IOException {
        Path snapshotPath = copyFixture(directory);
        Files.writeString(
                snapshotPath,
                Files.readString(snapshotPath).replace("test-minecraft", "changed-minecraft"));

        VersionDatabaseException exception =
                assertThrows(VersionDatabaseException.class, () -> loader(directory).load(snapshotPath, digestPath(snapshotPath)));

        assertEquals(VersionDatabaseErrorCode.DIGEST_MISMATCH, exception.errorCode(), "输入字节变化应被摘要校验拒绝");
    }

    @Test
    @DisplayName("未知字段应被 JSON Schema 拒绝")
    void unknownRecordFieldIsRejected(@TempDir Path directory) throws IOException {
        Path snapshotPath = writeFixture(directory, text -> text.replace(
                "\"status\": \"unverified\",",
                "\"status\": \"unverified\", \"unknownField\": true,"));

        VersionDatabaseException exception =
                assertThrows(VersionDatabaseException.class, () -> loader(directory).load(snapshotPath, digestPath(snapshotPath)));

        assertEquals(VersionDatabaseErrorCode.SCHEMA_INVALID, exception.errorCode(), "未知字段应触发 Schema 错误");
        assertEquals("additionalProperties", exception.keyword(), "Schema 诊断应保留关键字");
    }

    @Test
    @DisplayName("非法 Schema 文件应返回稳定错误码")
    void invalidSchemaFileIsRejected(@TempDir Path directory) throws IOException {
        Path schema = directory.resolve("target.schema.json");
        Files.writeString(schema, "{ invalid schema");

        VersionDatabaseException exception =
                assertThrows(VersionDatabaseException.class, () -> new VersionDatabaseLoader(schema));

        assertEquals(VersionDatabaseErrorCode.IO_FAILURE, exception.errorCode(), "非法 Schema 文件应稳定失败");
        assertEquals(schema.toString(), exception.fieldPath(), "诊断应包含 Schema 路径");
    }

    @Test
    @DisplayName("缺失 provenance 应被拒绝")
    void missingProvenanceIsRejected(@TempDir Path directory) throws IOException {
        Path snapshotPath = directory.resolve("version-database.json");
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = (ObjectNode) mapper.readTree(fixtureText());
        ((ObjectNode) root.get("records").get(0)).putArray("provenance");
        Files.writeString(snapshotPath, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root));
        rewriteContentDigestAndDigest(snapshotPath);

        VersionDatabaseException exception =
                assertThrows(VersionDatabaseException.class, () -> loader(directory).load(snapshotPath, digestPath(snapshotPath)));

        assertEquals(VersionDatabaseErrorCode.PROVENANCE_INVALID, exception.errorCode(), "缺失 provenance 应被拒绝");
    }

    @Test
    @DisplayName("缺失 Java 必填字段应返回 Schema 错误")
    void missingJavaFieldIsRejected(@TempDir Path directory) throws IOException {
        Path snapshotPath = directory.resolve("version-database.json");
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = (ObjectNode) mapper.readTree(fixtureText());
        ((ObjectNode) root.get("records").get(0)).remove("java");
        Files.writeString(snapshotPath, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root));
        rewriteContentDigestAndDigest(snapshotPath);

        VersionDatabaseException exception =
                assertThrows(VersionDatabaseException.class, () -> loader(directory).load(snapshotPath, digestPath(snapshotPath)));

        assertEquals(VersionDatabaseErrorCode.SCHEMA_INVALID, exception.errorCode(), "缺失 Java 字段应被 Schema 拒绝");
        assertTrue(exception.fieldPath().contains("java"), "诊断应包含 java 字段路径");
    }

    @Test
    @DisplayName("非法状态应返回稳定错误码")
    void invalidStatusIsRejected(@TempDir Path directory) throws IOException {
        Path snapshotPath = writeFixture(directory, text -> text.replace(
                "\"status\": \"unverified\"", "\"status\": \"unknown-status\""));

        VersionDatabaseException exception =
                assertThrows(VersionDatabaseException.class, () -> loader(directory).load(snapshotPath, digestPath(snapshotPath)));

        assertEquals(VersionDatabaseErrorCode.STATUS_INVALID, exception.errorCode(), "非法状态应被拒绝");
    }

    @Test
    @DisplayName("目标过滤应返回匹配记录和结构化跳过原因")
    void targetFilteringReturnsMatchesAndSkipReasons(@TempDir Path directory) throws IOException {
        Path snapshotPath = copyFixture(directory);
        VersionDatabaseSnapshot snapshot = loader(directory).load(snapshotPath, digestPath(snapshotPath));
        VersionDatabaseFilter filter = new VersionDatabaseFilter();

        TargetSelection unverified = filter.select(
                snapshot,
                new TargetQuery("test-minecraft", LoaderId.FABRIC, Set.of(DatabaseStatus.UNVERIFIED), false, null));
        TargetSelection matched = filter.select(
                snapshot,
                new TargetQuery("test-minecraft", LoaderId.FABRIC, Set.of(DatabaseStatus.UNVERIFIED), true, 17));
        TargetSelection loaderMismatch = filter.select(
                snapshot,
                new TargetQuery("test-minecraft", LoaderId.FORGE, Set.of(), true, null));
        TargetSelection statusMismatch = filter.select(
                snapshot,
                new TargetQuery("test-minecraft", LoaderId.FABRIC, Set.of(DatabaseStatus.STABLE), true, null));
        TargetSelection javaMismatch = filter.select(
                snapshot,
                new TargetQuery("test-minecraft", LoaderId.FABRIC, Set.of(), true, 16));
        TargetSelection missing = filter.select(
                snapshot,
                new TargetQuery("missing-minecraft", null, Set.of(), true, null));

        assertEquals(TargetSkipReasonCode.UNVERIFIED_TARGET, unverified.skipped().get(0).code(), "unverified 应被跳过");
        assertEquals(1, matched.matches().size(), "允许 unverified 时应匹配记录");
        assertEquals(TargetSkipReasonCode.LOADER_MISMATCH, loaderMismatch.skipped().get(0).code(), "Loader 不匹配应结构化跳过");
        assertEquals(TargetSkipReasonCode.STATUS_NOT_ALLOWED, statusMismatch.skipped().get(0).code(), "状态不允许应结构化跳过");
        assertEquals(TargetSkipReasonCode.JAVA_REQUIREMENT_UNMET, javaMismatch.skipped().get(0).code(), "Java 要求不满足应结构化跳过");
        assertEquals(TargetSkipReasonCode.TARGET_NOT_FOUND, missing.skipped().get(0).code(), "无记录应结构化跳过");
        assertTrue(matched.skipped().isEmpty(), "有效查询不应产生跳过项");
    }

    private static VersionDatabaseLoader loader(Path directory) throws IOException {
        Path schema = directory.resolve("target.schema.json");
        try (var stream = VersionDatabaseLoaderTest.class.getResourceAsStream("/fixtures/target.schema.json")) {
            if (stream == null) {
                throw new IOException("找不到目标 Schema 测试 fixture");
            }
            Files.copy(stream, schema);
        }
        return new VersionDatabaseLoader(schema);
    }

    private static Path writeOrderedFixture(Path directory, boolean reversed) throws IOException {
        Files.createDirectories(directory);
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = (ObjectNode) mapper.readTree(fixtureText());
        ArrayNode records = mapper.createArrayNode();
        ObjectNode first = (ObjectNode) root.get("records").get(0);
        ObjectNode second = first.deepCopy();
        second.put("id", "test-unverified-second");
        second.put("minecraft", "test-minecraft-second");
        if (reversed) {
            records.add(second);
            records.add(first);
        } else {
            records.add(first);
            records.add(second);
        }
        root.set("records", records);
        Path snapshotPath = directory.resolve("version-database.json");
        Files.writeString(snapshotPath, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root));
        rewriteContentDigestAndDigest(snapshotPath);
        return snapshotPath;
    }

    private static String fixtureText() throws IOException {
        try (var stream = VersionDatabaseLoaderTest.class.getResourceAsStream(FIXTURE_RESOURCE)) {
            if (stream == null) {
                throw new IOException("找不到版本数据库测试 fixture");
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Path copyFixture(Path directory) throws IOException {
        Path snapshotPath = directory.resolve("version-database.json");
        Files.copy(
                VersionDatabaseLoaderTest.class.getResourceAsStream(FIXTURE_RESOURCE), snapshotPath);
        rewriteDigest(snapshotPath);
        return snapshotPath;
    }

    private static Path writeFixture(Path directory, UnaryOperator<String> transform) throws IOException {
        Path snapshotPath = directory.resolve("version-database.json");
        Files.writeString(snapshotPath, transform.apply(fixtureText()), StandardCharsets.UTF_8);
        rewriteContentDigestAndDigest(snapshotPath);
        return snapshotPath;
    }

    private static Path digestPath(Path snapshotPath) {
        return snapshotPath.resolveSibling(snapshotPath.getFileName() + ".sha256");
    }

    private static void rewriteContentDigestAndDigest(Path snapshotPath) throws IOException {
        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        ObjectNode root = (ObjectNode) mapper.readTree(Files.readAllBytes(snapshotPath));
        List<JsonNode> recordNodes = new ArrayList<>();
        root.get("records").forEach(recordNodes::add);
        recordNodes.sort(Comparator.comparing(node -> node.get("id").textValue()));
        ArrayNode canonicalRecords = mapper.createArrayNode();
        recordNodes.forEach(canonicalRecords::add);
        root.put("contentSha256", ChecksumVerifier.sha256(mapper.writeValueAsBytes(canonicalRecords)));
        Files.writeString(snapshotPath, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root), StandardCharsets.UTF_8);
        rewriteDigest(snapshotPath);
    }

    private static void rewriteDigest(Path snapshotPath) throws IOException {
        byte[] bytes = Files.readAllBytes(snapshotPath);
        Files.writeString(
                digestPath(snapshotPath),
                ChecksumVerifier.sha256(bytes) + "  " + snapshotPath.getFileName() + "\n",
                StandardCharsets.UTF_8);
    }
}
