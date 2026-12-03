package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.LoomSnapshot;
import cn.allinmc.loom.model.MappingLock;
import cn.allinmc.loom.model.MappingLockException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("离线映射锁工作流")
class MappingLockWorkflowTest {
    private static final String RECORD = "test-unverified-fabric";
    private static final String HASH = "74582379d74948c556503b6ab749a4c04bad25bc73ac7c7cedc02683c0aa59a4";
    private static final String CONTENT = "bWFwcGluZy1h";
    private static final String OTHER_CONTENT = "bWFwcGluZy1i";
    private static final String CANDIDATE = """
            {"selection":{"providerId":"test","mappingVersion":"1","sourceNamespace":"official",
            "targetNamespace":"named","contentSha256":"%1$s"},"sourceUri":"fixture://test/a",
            "provenance":{"sourceName":"a","sourceUri":"fixture://test/a","upstreamRevision":"rev-a",
            "contentSha256":"%1$s","parserVersion":"fixture","schemaVersion":1,"evidence":["b","a"]},
            "capabilities":["tiny"],"transformationPath":[{"stepId":"step","fromNamespace":"official",
            "toNamespace":"named","toolId":"fixture","toolVersion":"1"}],"declaredPriority":1,"contentBase64":"%2$s"}
            """.formatted(HASH, CONTENT);
    private static final String CATALOG = """
            {"schemaVersion":1,"targets":[{"recordId":"test-unverified-fabric","sourceNamespace":"official",
            "targetNamespace":"named","allowedProviderIds":["test"],"requiredCapabilities":[],"candidates":[%s]}]}
            """;

    @TempDir Path project;
    private Path catalog;
    private Path database;
    private Path digest;
    private Path schema;
    private Path lock;
    private LoomSnapshot dsl;

    @BeforeEach
    void prepareInputs() throws Exception {
        catalog = project.resolve("fixture.json");
        database = project.resolve("db.json");
        digest = project.resolve("db.sha256");
        schema = project.resolve("schema.json");
        lock = project.resolve("gradle/allinmc-loom.lock");
        Files.copy(Path.of(getClass().getResource("/fixtures/version-database.json").toURI()), database);
        Files.copy(Path.of(getClass().getResource("/fixtures/version-database.json.sha256").toURI()), digest);
        Files.copy(Path.of(getClass().getResource("/fixtures/target.schema.json").toURI()), schema);
        dsl = snapshot(List.of("fabric"), "auto", Map.of());
        candidates(CANDIDATE);
    }

    @Test
    @DisplayName("未启用时跳过数据库，已声明时缺锁先于缺输入，损坏旧锁先于两者")
    void enforcesReadPrecedence() throws IOException {
        Files.delete(database);
        Files.delete(catalog);
        assertDoesNotThrow(() -> MappingLockWorkflow.validate(project, dsl, null, database, digest, schema));
        assertEquals("AICL-LOCK-MISSING", assertThrows(MappingLockException.class, this::validate).code());
        Files.createDirectories(lock.getParent());
        Files.writeString(lock, "not-json");
        assertEquals("AICL-LOCK-FORMAT", assertThrows(MappingLockException.class, this::update).code());
        assertEquals("not-json", Files.readString(lock), "旧锁不得被覆盖");
    }

    @Test
    @DisplayName("旧项目无锁且无目录表时不检查项目外数据库、链接输入或发布保护路径")
    void legacyModeDoesNotInspectUnrelatedInputsOrGuard(@TempDir Path outside) throws IOException {
        Path linked = Files.createSymbolicLink(project.resolve("linked-inputs"), outside);
        Path guard = Files.createDirectories(project.resolve(".gradle/allinmc-loom/lock-publish.guard"));
        MappingLockWorkflow.validate(project, dsl, null, outside.resolve("snapshot"), linked.resolve("digest"), schema);
        assertFalse(Files.exists(lock));
        assertTrue(Files.isDirectory(guard));
    }

    @Test
    @DisplayName("即使未声明目录表也不能把悬空的锁文件链接误判为旧项目无锁")
    void danglingLockWithoutCatalogStillRejectsUnsafePath() throws IOException {
        Files.createDirectories(lock.getParent());
        Files.createSymbolicLink(lock, project.resolve("missing"));
        var error = assertThrows(MappingLockException.class,
                () -> MappingLockWorkflow.validate(project, dsl, null, database, digest, schema));
        assertEquals("AICL-LOCK-UNSAFE-PATH", error.code());
    }

    @Test
    @DisplayName("锁定重放忽略未选项的更高优先级和坏字节，显式更新才改选")
    void replayReadsOnlyExactCandidate() throws IOException {
        update();
        var before = Files.readAllBytes(lock);
        var target = MappingLockCodec.read(before).targets().get(0);
        assertEquals(RECORD, target.recordId());
        assertEquals("unverified", target.status());
        assertNull(target.backend());
        assertNull(target.loaderVersion());
        String other = CANDIDATE.replace("\"mappingVersion\":\"1\"", "\"mappingVersion\":\"2\"")
                .replace("\"declaredPriority\":1", "\"declaredPriority\":10");
        candidates(other.replace(CONTENT, "!"), CANDIDATE);
        validate();
        candidates(other, CANDIDATE);
        validate();
        assertArrayEquals(before, Files.readAllBytes(lock));
        update();
        assertEquals("2", MappingLockCodec.read(Files.readAllBytes(lock)).targets().get(0).mapping().selection().mappingVersion());
    }

    @Test
    @DisplayName("自动模式由解析器淘汰无法验证内容的候选，不遮蔽其他可用项")
    void autoRejectsUnverifiableCandidateWithoutDiscardingValidCandidate() throws IOException {
        String invalid = CANDIDATE.replace("\"mappingVersion\":\"1\"", "\"mappingVersion\":\"bad\"")
                .replace(CONTENT, "!");
        candidates(invalid, CANDIDATE);
        update();
        validate();
        assertEquals("1", MappingLockCodec.read(Files.readAllBytes(lock)).targets().get(0).mapping().selection().mappingVersion());
        candidates(invalid);
        assertEquals("AICL-MAPPING-CHECKSUM-UNVERIFIED", assertThrows(MappingLockException.class, this::update).code());
    }

    @Test
    @DisplayName("相同摘要和逻辑来源不能将另一个候选的实际字节借给锁定项")
    void contentIsBoundToIndividualEntry() throws IOException {
        update();
        var before = Files.readAllBytes(lock);
        candidates(CANDIDATE.replace(CONTENT, OTHER_CONTENT), CANDIDATE);
        var error = assertThrows(MappingLockException.class, this::validate);
        assertEquals("AICL-MAPPING-CHECKSUM-MISMATCH", error.code());
        assertEquals("candidate.content", error.fieldPath());
        assertTrue(error.getMessage().contains(RECORD));
        assertArrayEquals(before, Files.readAllBytes(lock));
    }

    @Test
    @DisplayName("仅上游修订或转换工具版本漂移也应拒绝，且旧锁保持原样")
    void verifiesProofAndOrderedSteps() throws IOException {
        update();
        var before = Files.readAllBytes(lock);
        for (String candidate : List.of(CANDIDATE.replace("rev-a", "rev-b"),
                CANDIDATE.replace("\"toolVersion\":\"1\"", "\"toolVersion\":\"2\""))) {
            candidates(candidate);
            assertEquals("AICL-LOCK-DRIFT", assertThrows(MappingLockException.class, this::validate).code());
            assertArrayEquals(before, Files.readAllBytes(lock));
        }
    }

    @Test
    @DisplayName("请求未绑定目标或目标缺少目录项时返回目标错误，不写部分锁")
    void rejectsMissingTarget() throws IOException {
        dsl = snapshot(List.of("fabric", "forge"), "auto", Map.of());
        assertEquals("AICL-LOCK-TARGET", assertThrows(MappingLockException.class, this::update).code());
        assertFalse(Files.exists(lock));
        dsl = snapshot(List.of("fabric"), "auto", Map.of());
        update();
        Files.writeString(catalog, Files.readString(catalog).replace(RECORD, "other"));
        assertEquals("AICL-LOCK-TARGET", assertThrows(MappingLockException.class, this::validate).code());
    }

    @Test
    @DisplayName("即使锁摘要有效，也拒绝锁中多余目标或替换过的记录身份")
    void rejectsDifferentLockedTargetSet() throws IOException {
        update();
        var valid = MappingLockCodec.read(Files.readAllBytes(lock));
        var fabric = valid.targets().get(0);
        var other = new MappingLock.Target("other", fabric.minecraftVersion(), "forge", null, null,
                fabric.toolchainProfile(), fabric.status(), fabric.mapping());
        for (var targets : List.of(List.of(fabric, other), List.of(other))) {
            byte[] bytes = MappingLockCodec.write(new MappingLock(valid.database(), targets));
            Files.write(lock, bytes);
            assertEquals("AICL-LOCK-TARGET", assertThrows(MappingLockException.class, this::validate).code());
            assertArrayEquals(bytes, Files.readAllBytes(lock));
        }
    }

    @Test
    @DisplayName("数据库校验失败保留数据库原码、原字段并指出失败记录")
    void databaseErrorKeepsCodeFieldAndRecordId() throws IOException {
        String invalid = Files.readString(database).replace("\"status\": \"unverified\"", "\"status\": \"invalid\"");
        Files.writeString(database, invalid);
        Files.writeString(digest, ChecksumVerifier.sha256(Files.readAllBytes(database)));
        var error = assertThrows(MappingLockException.class, this::update);
        assertEquals("AICL-VERSION-DATABASE-STATUS-INVALID", error.code());
        assertEquals("/records/0/status", error.fieldPath());
        assertTrue(error.getMessage().contains(RECORD));
        assertFalse(Files.exists(lock));
    }

    @Test
    @DisplayName("锁流程拒绝未知策略和选项，并精确指出 DSL 字段")
    void rejectsUnknownMappingOptions() {
        dsl = snapshot(List.of("fabric"), "manual", Map.of());
        assertEquals("loom.mappings.policy", assertThrows(MappingLockException.class, this::update).fieldPath());
        dsl = snapshot(List.of("fabric"), "auto", Map.of("unimplemented", "x"));
        assertEquals("loom.mappings.options.unimplemented", assertThrows(MappingLockException.class, this::update).fieldPath());
    }

    @Test
    @DisplayName("目录表拒绝嵌套未知字段、重复键、尾随值和溢出或非整数优先级")
    void rejectsMalformedCatalogs() throws IOException {
        String good = CATALOG.formatted(CANDIDATE);
        for (String bad : List.of(good.replace("\"toolId\":", "\"note\":0,\"toolId\":"),
                good.replace("\"sourceName\":", "\"sourceName\":\"z\",\"sourceName\":"), good + "[]",
                good.replace("\"declaredPriority\":1", "\"declaredPriority\":4294967297"),
                good.replace("\"declaredPriority\":1", "\"declaredPriority\":1.0"),
                good.replace("\"upstreamRevision\":\"rev-a\"", "\"upstreamRevision\":\" \""))) {
            Files.writeString(catalog, bad);
            assertEquals("AICL-LOCK-INPUT", assertThrows(MappingLockException.class, this::update).code());
        }
    }

    @Test
    @DisplayName("目录表要求严格 UTF-8，先限制文件字节数再解析")
    void rejectsNonUtf8AndOversizedCatalogs() throws IOException {
        Files.write(catalog, CATALOG.formatted(CANDIDATE).getBytes(StandardCharsets.UTF_16LE));
        assertEquals("AICL-LOCK-INPUT", assertThrows(MappingLockException.class, this::update).code());
        Files.writeString(catalog, CATALOG.formatted(CANDIDATE) + " ".repeat(4 * 1024 * 1024));
        assertEquals("AICL-LOCK-INPUT", assertThrows(MappingLockException.class, this::update).code());
    }

    @Test
    @DisplayName("数据库 Schema 不允许通过引用或方言从外部获取文档")
    void rejectsExternalSchemaDependencies() throws IOException {
        for (String bad : List.of("{\"items\":{\"$ref\":\"urn:external\"}}", "{\"$schema\":\"urn:external\"}",
                "{\"$defs\":{\"child\":{\"$dynamicRef\":\"urn:external\"}}}", "{\"$vocabulary\":{\"urn:extra\":true}}")) {
            Files.writeString(schema, bad);
            assertEquals("AICL-LOCK-INPUT", assertThrows(MappingLockException.class, this::update).code());
        }
    }

    @Test
    @DisplayName("数据库 Schema 可重用同一文档内的片段，不需外部文档")
    void allowsLocalSchemaFragment() throws IOException {
        Files.writeString(schema, "{\"$defs\":{\"record\":{\"type\":\"object\"}},\"$ref\":\"#/$defs/record\"}");
        update();
        validate();
        assertTrue(Files.isRegularFile(lock));
    }

    private void candidates(String... items) throws IOException {
        Files.writeString(catalog, CATALOG.formatted(String.join(",", items)));
    }

    private static LoomSnapshot snapshot(List<String> loaders, String policy, Map<String, String> options) {
        return LoomSnapshotBuilder.build("test-minecraft", loaders, false, 1, 1, 1, true, policy, options, List.of(), false);
    }

    private void update() {
        MappingLockWorkflow.update(project, dsl, catalog, database, digest, schema);
    }

    private void validate() {
        MappingLockWorkflow.validate(project, dsl, catalog, database, digest, schema);
    }
}
