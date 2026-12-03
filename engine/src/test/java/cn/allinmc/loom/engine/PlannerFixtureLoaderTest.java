package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.BuildPlanResult;
import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.PlannerRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("Planner fixture 输入加载与边界校验")
class PlannerFixtureLoaderTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String VALID_RESOURCE = "/fixtures/planner-input-valid.json";
    private static final String INVALID_RESOURCE = "/fixtures/planner-input-invalid.json";
    private static final String UUID_VALUE = "550e8400-e29b-41d4-a716-446655440000";

    @Test
    @DisplayName("合法 fixture 应加载为两个未验证目标并可交给 BuildPlanBuilder")
    void validFixtureLoadsRequestForBuildPlan() throws Exception {
        PlannerRequest request = PlannerFixtureLoader.load(resourcePath(VALID_RESOURCE));

        assertEquals(2, request.targetInputs().size(), "合法 fixture 应包含两个目标输入");
        assertEquals(2, request.database().records().stream()
                .filter(record -> record.status() == DatabaseStatus.UNVERIFIED)
                .count(), "合法 fixture 的数据库记录应全部标记为 unverified");
        assertTrue(request.policy().allowUnverified(), "合法 fixture 的策略应显式允许 unverified");
        var result = assertInstanceOf(
                BuildPlanResult.Success.class,
                BuildPlanBuilder.build(request, "fixture-plan"),
                "合法 fixture 应能构建成功计划");
        assertEquals(
                2, JSON.readTree(result.plan().contentBytes()).path("resolvedTargets").size(),
                "合法 fixture 的两个目标都应进入解析结果");
    }

    @Test
    @DisplayName("fixture 映射候选可供规划，但不得声称已校验映射文件")
    void mappingEvaluationDoesNotClaimChecksumVerification() throws Exception {
        PlannerRequest request = PlannerFixtureLoader.load(resourcePath(VALID_RESOURCE));

        for (var input : request.targetInputs()) {
            assertEquals(1, input.mapping().evaluations().size(), "每个目标应有一项 fixture 映射评估");
            var evaluation = input.mapping().evaluations().get(0);
            assertTrue(evaluation.eligible(), "声明的映射候选应可供 fixture 规划");
            assertFalse(evaluation.checksumVerified(), "未读取映射文件，不得报告摘要已校验");
            assertEquals("仅有 fixture 声明，未校验映射文件", evaluation.reason(), "评估理由应说明校验边界");
        }
    }

    @Test
    @DisplayName("合法 fixture 加载结果的集合应保持不可变")
    void loadedRequestCollectionsAreImmutable() throws Exception {
        PlannerRequest request = PlannerFixtureLoader.load(resourcePath(VALID_RESOURCE));

        assertThrows(
                UnsupportedOperationException.class,
                () -> request.targetInputs().clear(),
                "目标输入列表不应允许外部修改");
        assertThrows(
                UnsupportedOperationException.class,
                () -> request.javaAvailability().compilerJavas().clear(),
                "编译器 Java 集合不应允许外部修改");
        assertEquals(
                "fixture-fabric-1.20.1",
                request.targetInputs().get(0).recordId(),
                "加载后的目标输入应按 recordId 稳定排序");
    }

    @Test
    @DisplayName("无序输入集合换序后应得到相等的 Planner 请求")
    void unorderedInputCollectionsProduceEqualRequests(@TempDir Path directory) throws Exception {
        PlannerRequest original = PlannerFixtureLoader.load(mutateValidFixture(directory, root ->
                ((ArrayNode) root.at("/snapshot/loaders")).add("forge")));
        PlannerRequest reversed = PlannerFixtureLoader.load(mutateValidFixture(directory, root -> {
            ((ArrayNode) root.at("/snapshot/loaders")).add("forge");
            for (String path : List.of(
                    "/snapshot/loaders", "/snapshot/targets", "/database/records", "/targetInputs",
                    "/javaAvailability/compilerJavas", "/javaAvailability/runtimeJavas", "/javaAvailability/workerJavas")) {
                reverseArray((ArrayNode) root.at(path));
            }
        }));

        assertEquals(original, reversed, "目标、数据库记录、目标输入和 Java 候选的顺序不应影响请求");
    }

    @Test
    @DisplayName("未知顶层字段应以中文诊断拒绝")
    void unknownTopLevelFieldIsRejected(@TempDir Path directory) throws Exception {
        IllegalArgumentException exception = assertRejected(
                copyResource(INVALID_RESOURCE, directory),
                "未知字段输入必须失败");

        assertTrue(exception.getMessage().contains("未知"), "未知字段诊断应明确指出字段未知");
    }

    @Test
    @DisplayName("缺少必填 policy 字段应以中文诊断拒绝")
    void missingRequiredFieldIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> root.remove("policy"));

        IllegalArgumentException exception = assertRejected(fixture, "缺少 policy 必须失败");

        assertTrue(exception.getMessage().contains("policy"), "缺字段诊断应包含 policy 路径");
    }

    @Test
    @DisplayName("不支持的 Loader 值应被拒绝")
    void invalidLoaderIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> {
            ObjectNode snapshot = (ObjectNode) root.get("snapshot");
            ArrayNode targets = (ArrayNode) snapshot.get("targets");
            ((ObjectNode) targets.get(0)).put("loader", "quilt");
        });

        assertRejected(fixture, "错误 loader 必须失败");
    }

    @Test
    @DisplayName("Loader 大小写错误应被拒绝")
    void loaderCaseMismatchIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> {
            ObjectNode snapshot = (ObjectNode) root.get("snapshot");
            ArrayNode targets = (ArrayNode) snapshot.get("targets");
            ((ObjectNode) targets.get(0)).put("loader", "FABRIC");
        });

        assertRejected(fixture, "Loader 大小写错误必须失败");
    }

    @Test
    @DisplayName("快照中的重复 Loader 应在第二项的字段路径被拒绝")
    void duplicateSnapshotLoaderIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root ->
                ((ArrayNode) root.at("/snapshot/loaders")).add("fabric"));

        IllegalArgumentException exception = assertRejected(fixture, "重复 Loader 必须失败");
        assertTrue(exception.getMessage().contains("/snapshot/loaders/1"), "诊断应包含重复 Loader 的路径");
    }

    @Test
    @DisplayName("MappingSelection 非法命名空间应以完整字段路径拒绝")
    void invalidMappingNamespaceIsRejectedWithFieldPath(@TempDir Path directory) throws Exception {
        Path sourceFixture = mutateValidFixture(directory, root -> {
            ObjectNode targetInput = (ObjectNode) ((ArrayNode) root.get("targetInputs")).get(0);
            ObjectNode mapping = (ObjectNode) targetInput.get("mapping");
            ((ObjectNode) mapping.get("selection")).put("sourceNamespace", "official/name");
        });
        IllegalArgumentException sourceException = assertRejected(sourceFixture, "非法源命名空间必须失败");
        assertTrue(
                sourceException.getMessage().contains("/targetInputs/0/mapping/selection/sourceNamespace"),
                "源命名空间诊断应包含完整字段路径");

        Path targetFixture = mutateValidFixture(directory, root -> {
            ObjectNode targetInput = (ObjectNode) ((ArrayNode) root.get("targetInputs")).get(0);
            ObjectNode mapping = (ObjectNode) targetInput.get("mapping");
            ((ObjectNode) mapping.get("selection")).put("targetNamespace", "named namespace");
        });
        IllegalArgumentException targetException = assertRejected(targetFixture, "非法目标命名空间必须失败");
        assertTrue(
                targetException.getMessage().contains("/targetInputs/0/mapping/selection/targetNamespace"),
                "目标命名空间诊断应包含完整字段路径");
    }

    @Test
    @DisplayName("大写 SHA-256 摘要应被拒绝")
    void uppercaseShaIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> {
            ObjectNode database = (ObjectNode) root.get("database");
            database.put("contentSha256", database.get("contentSha256").asText().toUpperCase(Locale.ROOT));
        });

        assertRejected(fixture, "大写 SHA-256 必须失败");
    }

    @Test
    @DisplayName("非法 SHA-256 摘要应被拒绝")
    void malformedShaIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> {
            ObjectNode targetInput = (ObjectNode) ((ArrayNode) root.get("targetInputs")).get(0);
            ObjectNode mapping = (ObjectNode) targetInput.get("mapping");
            ((ObjectNode) mapping.get("selection")).put("contentSha256", "not-a-sha256");
        });

        assertRejected(fixture, "非法 SHA-256 必须失败");
    }

    @Test
    @DisplayName("稳定标识必须使用 logicalId")
    void stableIdentifiersMustUseLogicalId(@TempDir Path directory) throws Exception {
        Path snapshotIdFixture = mutateValidFixture(directory, root ->
                ((ObjectNode) root.get("database")).put("snapshotId", "fixture/snapshot"));
        IllegalArgumentException snapshotIdException = assertRejected(snapshotIdFixture, "非法 snapshotId 必须失败");
        assertTrue(snapshotIdException.getMessage().contains("/database/snapshotId"), "snapshotId 诊断应包含字段路径");

        Path providerFixture = mutateValidFixture(directory, root -> {
            ObjectNode targetInput = (ObjectNode) ((ArrayNode) root.get("targetInputs")).get(0);
            ObjectNode selection = (ObjectNode) ((ObjectNode) targetInput.get("mapping")).get("selection");
            selection.put("providerId", "fixture/provider");
        });
        IllegalArgumentException providerException = assertRejected(providerFixture, "非法 providerId 必须失败");
        assertTrue(
                providerException.getMessage().contains("/targetInputs/0/mapping/selection/providerId"),
                "providerId 诊断应包含字段路径");

        Path mappingVersionFixture = mutateValidFixture(directory, root -> {
            ObjectNode targetInput = (ObjectNode) ((ArrayNode) root.get("targetInputs")).get(0);
            ObjectNode selection = (ObjectNode) ((ObjectNode) targetInput.get("mapping")).get("selection");
            selection.put("mappingVersion", "mapping/version");
        });
        IllegalArgumentException mappingVersionException = assertRejected(
                mappingVersionFixture, "非法 mappingVersion 必须失败");
        assertTrue(
                mappingVersionException.getMessage().contains("/targetInputs/0/mapping/selection/mappingVersion"),
                "mappingVersion 诊断应包含字段路径");
    }

    @Test
    @DisplayName("重复 recordId 的目标输入应被拒绝")
    void duplicateTargetInputIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> {
            ArrayNode targetInputs = (ArrayNode) root.get("targetInputs");
            String firstRecordId = targetInputs.get(0).get("recordId").asText();
            ((ObjectNode) targetInputs.get(1)).put("recordId", firstRecordId);
        });

        assertRejected(fixture, "重复目标输入必须失败");
    }

    @Test
    @DisplayName("非法 Java 可用版本应被拒绝")
    void invalidJavaAvailabilityIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> {
            ObjectNode javaAvailability = (ObjectNode) root.get("javaAvailability");
            javaAvailability.put("hostJava", 0);
        });

        assertRejected(fixture, "非法 Java 版本必须失败");
    }

    @Test
    @DisplayName("数据库和记录 schema 必须固定为 1")
    void databaseAndRecordSchemaMustBeOne(@TempDir Path directory) throws Exception {
        Path databaseFixture = mutateValidFixture(directory, root ->
                ((ObjectNode) root.get("database")).put("schema", 2));
        IllegalArgumentException databaseException = assertRejected(databaseFixture, "数据库 schema 非 1 必须失败");
        assertTrue(databaseException.getMessage().contains("/database/schema"), "数据库 schema 诊断应包含字段路径");

        Path recordFixture = mutateValidFixture(directory, root -> {
            ArrayNode records = (ArrayNode) ((ObjectNode) root.get("database")).get("records");
            ((ObjectNode) records.get(0)).put("schema", 2);
        });
        IllegalArgumentException recordException = assertRejected(recordFixture, "记录 schema 非 1 必须失败");
        assertTrue(
                recordException.getMessage().contains("/database/records/0/schema"),
                "记录 schema 诊断应包含字段路径");
    }

    @Test
    @DisplayName("fixture 不得声明未真实验证的稳定记录，但策略仍可选择稳定状态")
    void fixtureStatusMustBeUnverifiedButPolicyCanSelectStable(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root ->
                ((ObjectNode) root.at("/database/records/1")).put("status", "stable"));
        IllegalArgumentException exception = assertRejected(fixture, "fixture 记录不得声明 stable");
        assertTrue(exception.getMessage().contains("/database/records/1/status"), "状态诊断应包含记录字段路径");

        Path policyFixture = mutateValidFixture(directory, root ->
                ((ArrayNode) root.at("/policy/allowedStatuses")).add("stable"));
        PlannerRequest request = PlannerFixtureLoader.load(policyFixture);
        assertTrue(request.policy().allowedStatuses().contains(DatabaseStatus.STABLE), "策略仍应接受已有状态");
    }

    @Test
    @DisplayName("绝对路径应被拒绝")
    void absolutePathIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> {
            ObjectNode sources = (ObjectNode) ((ObjectNode) root.get("snapshot")).get("sources");
            ((ArrayNode) sources.get("roots")).set(0, JSON.getNodeFactory().textNode("/tmp/allinmc-loom"));
        });

        assertRejected(fixture, "绝对路径必须失败");
    }

    @Test
    @DisplayName("自由文本只在去掉首部 Java 空白后拒绝绝对路径前缀")
    void freeTextAbsolutePathBoundariesArePreserved(@TempDir Path directory) throws Exception {
        String options = "/snapshot/mappings/options";
        for (String value : List.of("\u2003/host", "\u2003\\host", "\u2003Z:\\host", "A:/host")) {
            Path fixture = mutateValidFixture(directory, root -> ((ObjectNode) root.at(options)).put("evidence", value));
            IllegalArgumentException error = assertRejected(fixture, value);
            assertTrue(error.getMessage().contains(options + "/evidence：不得使用绝对路径"));
        }
        for (String value : List.of("说明 /host", "说明 C:\\host", "Z:relative", "fixture://fixture_provider~/name",
                "\u00a0/host", "Ｚ:/host")) {
            Path fixture = mutateValidFixture(directory, root -> ((ObjectNode) root.at(options)).put("evidence", value));
            assertEquals(value, PlannerFixtureLoader.load(fixture).snapshot().mappings().options().get("evidence"));
        }
    }

    @Test
    @DisplayName("UUID 字段应被拒绝")
    void uuidFieldIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root ->
                root.put("workspaceId", "550e8400-e29b-41d4-a716-446655440000"));

        assertRejected(fixture, "UUID 字段必须失败");
    }

    @Test
    @DisplayName("时间字段应被拒绝")
    void timeFieldIsRejected(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> {
            ObjectNode database = (ObjectNode) root.get("database");
            database.put("generatedAt", "2026-11-18T00:00:00Z");
        });

        assertRejected(fixture, "时间字段必须失败");
    }

    @Test
    @DisplayName("调用和时间字段名的明显变体即使藏在映射键或文本中也应被拒绝")
    void invocationMetadataVariantsAreRejected(@TempDir Path directory) throws Exception {
        String optionsPath = "/snapshot/mappings/options";
        for (String field : List.of("buildWorkspaceId", "invocation_id", "build.run-id", "createdAt", "GENERATED_TIME")) {
            Path fixture = mutateValidFixture(directory, root ->
                    ((ObjectNode) root.at(optionsPath)).put(field, "fixture-token"));
            IllegalArgumentException exception = assertRejected(fixture, "映射键 " + field + " 必须失败");
            assertTrue(exception.getMessage().contains(optionsPath + "/" + field), "诊断应指出禁止字段 " + field);
        }

        for (String text : List.of("本次运行的 runId=fixture-token", "生成于 2026-11-18T00:00:00Z 的证据")) {
            Path fixture = mutateValidFixture(directory, root ->
                    ((ObjectNode) root.at(optionsPath)).put("evidence", text));
            IllegalArgumentException exception = assertRejected(fixture, "文本中的调用或时间信息必须失败");
            assertTrue(exception.getMessage().contains(optionsPath + "/evidence"), "诊断应指出文本的字段路径");
        }
    }

    @Test
    @DisplayName("UUID 子串在自由文本和映射键中均应被拒绝")
    void uuidSubstringIsRejectedInFreeTextAndMapKey(@TempDir Path directory) throws Exception {
        String evidencePath = "/database/records/0/evidence";
        Path textFixture = mutateValidFixture(directory, root ->
                ((ArrayNode) root.at(evidencePath)).set(0, "证据 " + UUID_VALUE + " 的说明"));
        IllegalArgumentException textException = assertRejected(textFixture, "自由文本中的 UUID 子串必须失败");
        assertTrue(textException.getMessage().contains(evidencePath + "/0"), "自由文本诊断应包含字段路径");

        String strategiesPath = "/targetInputs/0/overlay/resourceStrategies";
        String key = "option-" + UUID_VALUE;
        Path mapFixture = mutateValidFixture(directory, root ->
                ((ObjectNode) root.at(strategiesPath)).put(key, "SELECT_HIGHEST"));
        IllegalArgumentException mapException = assertRejected(mapFixture, "映射键中的 UUID 子串必须失败");
        assertTrue(mapException.getMessage().contains(strategiesPath + "/" + key), "映射键诊断应包含字段路径");
    }

    @Test
    @DisplayName("fixture:// 来源 URI 应保持允许")
    void fixtureUriRemainsAllowed(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> {
            ArrayNode records = (ArrayNode) ((ObjectNode) root.get("database")).get("records");
            ObjectNode provenance = JSON.createObjectNode();
            provenance.put("sourceName", "workspace-tool");
            provenance.put("sourceUri", "fixture://fixture-provider/workspace-tool");
            provenance.put("upstreamRevision", "rev-a");
            provenance.put("contentSha256", "a".repeat(64));
            provenance.put("parserVersion", "fixture-parser");
            provenance.put("schemaVersion", 1);
            provenance.set("evidence", JSON.createArrayNode().add("fixture-evidence"));
            ((ObjectNode) records.get(0)).set("provenance", JSON.createArrayNode().add(provenance));
            ((ObjectNode) root.at("/snapshot/mappings/options")).put("runtime", "workspace-tool");
        });

        PlannerRequest request = PlannerFixtureLoader.load(fixture);
        assertEquals(
                "fixture://fixture-provider/workspace-tool",
                request.database().records().get(0).provenance().get(0).sourceUri(),
                "fixture:// URI 不应因稳定单词 workspace 被误拒绝");
    }

    @Test
    @DisplayName("重复键和尾随 JSON 值均应被拒绝")
    void duplicateKeysAndTrailingValuesAreRejected(@TempDir Path directory) throws Exception {
        String valid = resourceText(VALID_RESOURCE);
        Path duplicate = writeBytes(
                directory,
                "planner-input-duplicate.json",
                valid.replace("\"schemaVersion\": 1,", "\"schemaVersion\": 1,\n  \"schemaVersion\": 1,")
                        .getBytes(StandardCharsets.UTF_8));
        assertRejected(duplicate, "重复 JSON 键必须失败");

        Path trailing = writeBytes(
                directory,
                "planner-input-trailing.json",
                (valid + "\n{}\n").getBytes(StandardCharsets.UTF_8));
        assertRejected(trailing, "尾随 JSON 值必须失败");
    }

    @Test
    @DisplayName("UTF-8 BOM 和非法 UTF-8 字节均应被拒绝")
    void bomAndInvalidUtf8AreRejected(@TempDir Path directory) throws Exception {
        byte[] valid = resourceText(VALID_RESOURCE).getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[valid.length + 3];
        withBom[0] = (byte) 0xef;
        withBom[1] = (byte) 0xbb;
        withBom[2] = (byte) 0xbf;
        System.arraycopy(valid, 0, withBom, 3, valid.length);
        assertRejected(
                writeBytes(directory, "planner-input-bom.json", withBom),
                "UTF-8 BOM 必须失败");

        byte[] invalidUtf8 = new byte[valid.length + 1];
        System.arraycopy(valid, 0, invalidUtf8, 0, valid.length);
        invalidUtf8[valid.length] = (byte) 0xc3;
        assertRejected(
                writeBytes(directory, "planner-input-invalid-utf8.json", invalidUtf8),
                "非法 UTF-8 必须失败");
    }

    @Test
    @DisplayName("加载器应执行包内 Schema，而不是把重复的策略状态静默去重")
    void packagedSchemaRejectsDuplicatePolicyStatuses(@TempDir Path directory) throws Exception {
        Path fixture = mutateValidFixture(directory, root -> ((ArrayNode) root.at("/policy/allowedStatuses")).add("unverified"));
        IllegalArgumentException exception = assertRejected(fixture, "重复的策略状态必须经过包内 Schema 拒绝");
        assertTrue(exception.getMessage().contains("/policy/allowedStatuses"), "Schema 诊断应提供 JSON 指针");
        assertTrue(exception.getMessage().contains("uniqueItems"), "应实际触发 Schema 的唯一集合约束");
    }
    private static IllegalArgumentException assertRejected(Path fixture, String assertionMessage) {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> PlannerFixtureLoader.load(fixture),
                assertionMessage);
        assertNotNull(exception.getMessage(), assertionMessage + "；失败必须带诊断消息");
        assertTrue(
                exception.getMessage().matches(".*[\\u4e00-\\u9fff].*"),
                assertionMessage + "；诊断消息必须包含中文说明");
        return exception;
    }

    private static Path resourcePath(String resource) throws Exception {
        Path path = Files.createTempFile("planner-input-", ".json");
        Files.writeString(path, resourceText(resource), StandardCharsets.UTF_8);
        return path;
    }

    private static Path copyResource(String resource, Path directory) throws IOException {
        Path path = directory.resolve(Path.of(resource).getFileName().toString());
        Files.writeString(path, resourceText(resource), StandardCharsets.UTF_8);
        return path;
    }

    private static Path writeBytes(Path directory, String fileName, byte[] bytes) throws IOException {
        Path path = directory.resolve(fileName);
        Files.write(path, bytes);
        return path;
    }

    private static Path mutateValidFixture(Path directory, Consumer<ObjectNode> mutation) throws IOException {
        ObjectNode root = (ObjectNode) JSON.readTree(resourceText(VALID_RESOURCE));
        mutation.accept(root);
        Path path = directory.resolve("planner-input-mutated.json");
        Files.writeString(
                path,
                JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root),
                StandardCharsets.UTF_8);
        return path;
    }

    private static void reverseArray(ArrayNode array) {
        for (int left = 0, right = array.size() - 1; left < right; left++, right--) {
            var first = array.get(left);
            array.set(left, array.get(right));
            array.set(right, first);
        }
    }

    private static String resourceText(String resource) throws IOException {
        try (var stream = PlannerFixtureLoaderTest.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IOException("找不到测试 fixture：" + resource);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

}
