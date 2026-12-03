package cn.allinmc.loom.engine.internal.database;

import cn.allinmc.loom.engine.internal.digest.Sha256;
import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.ProvenanceRecord;
import cn.allinmc.loom.model.VersionDatabaseErrorCode;
import cn.allinmc.loom.model.VersionDatabaseException;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import cn.allinmc.loom.model.VersionRecord;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** 从本地 UTF-8 JSON 和摘要文件加载不可变版本数据库。 */
public final class DatabaseSnapshotReader {
    private static final Set<String> SNAPSHOT_FIELDS = Set.of(
            "schema", "snapshotId", "generatedAt", "parserVersion", "contentSha256", "records");
    private static final Set<String> PROVENANCE_FIELDS = Set.of(
            "sourceName", "sourceUri", "generatedAt", "upstreamRevision", "contentSha256",
            "parserVersion", "schemaVersion", "evidence");
    private final ObjectMapper mapper;
    private final VersionRecordSchema schemaValidator;
    private final boolean includeRecordId;

    public DatabaseSnapshotReader(Path schemaPath) {
        this(new VersionRecordSchema(schemaPath), false);
    }

    public static DatabaseSnapshotReader forLocalSchema(JsonNode localSchema) {
        return new DatabaseSnapshotReader(VersionRecordSchema.forLocalSchema(localSchema), true);
    }

    private DatabaseSnapshotReader(VersionRecordSchema schemaValidator, boolean includeRecordId) {
        mapper = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        this.schemaValidator = schemaValidator;
        this.includeRecordId = includeRecordId;
    }

    public VersionDatabaseSnapshot load(Path snapshotPath, Path digestPath) {
        try {
            byte[] bytes = Files.readAllBytes(snapshotPath);
            DatabaseFileDigest.verify(snapshotPath, digestPath, bytes);
            JsonNode root = mapper.readTree(bytes);
            requireObject(root, snapshotPath.toString());
            rejectUnknownFields(root, SNAPSHOT_FIELDS, snapshotPath.toString());
            int schema = requiredInt(root, "schema", "/schema");
            String snapshotId = requiredText(root, "snapshotId", "/snapshotId");
            String generatedAt = requiredText(root, "generatedAt", "/generatedAt");
            String parserVersion = requiredText(root, "parserVersion", "/parserVersion");
            String contentSha256 = requiredText(root, "contentSha256", "/contentSha256");
            JsonNode recordsNode = root.get("records");
            if (recordsNode == null || !recordsNode.isArray()) {
                throw invalid("/records", "records 必须是数组");
            }
            List<VersionRecord> records = new ArrayList<>();
            List<JsonNode> recordNodes = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (int index = 0; index < recordsNode.size(); index++) {
                JsonNode record = recordsNode.get(index);
                String fieldPath = "/records/" + index;
                try {
                    validateStatusValue(record, fieldPath);
                    schemaValidator.validate(record, fieldPath);
                    VersionRecord parsed = parseRecord(record, fieldPath);
                    recordNodes.add(record);
                    if (!ids.add(parsed.id())) {
                        throw invalid(fieldPath + "/id", "记录 ID 重复");
                    }
                    records.add(parsed);
                } catch (VersionDatabaseException e) {
                    if (!includeRecordId || !record.path("id").isTextual()) {
                        throw e;
                    }
                    throw new VersionDatabaseException(e.errorCode(), e.fieldPath(), e.keyword(),
                            "recordId=" + record.get("id").textValue() + "：" + e.getMessage());
                }
            }
            ArrayNode canonicalRecords = mapper.createArrayNode();
            recordNodes.stream()
                    .sorted(Comparator.comparing(node -> requiredText(node, "id", "/records/id")))
                    .forEach(canonicalRecords::add);
            String calculatedContentDigest = Sha256.hex(
                    mapper.writeValueAsBytes(canonicalRecords));
            if (!calculatedContentDigest.equalsIgnoreCase(contentSha256)) {
                throw invalid(
                        "/contentSha256",
                        "快照内容摘要不匹配，期望 " + contentSha256 + "，实际 " + calculatedContentDigest,
                        VersionDatabaseErrorCode.CONTENT_DIGEST_MISMATCH);
            }
            return new VersionDatabaseSnapshot(
                    schema, snapshotId, generatedAt, parserVersion, contentSha256, records);
        } catch (VersionDatabaseException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw new VersionDatabaseException(
                    VersionDatabaseErrorCode.JSON_INVALID,
                    snapshotPath.toString(),
                    "无法解析版本数据库：" + exception.getMessage());
        }
    }

    private static void validateStatusValue(JsonNode record, String fieldPath) {
        JsonNode statusNode = record.get("status");
        if (statusNode != null && statusNode.isTextual()) {
            for (DatabaseStatus status : DatabaseStatus.values()) {
                if (status.value().equals(statusNode.textValue())) {
                    return;
                }
            }
            throw invalid(
                    fieldPath + "/status",
                    "状态不在允许枚举中",
                    VersionDatabaseErrorCode.STATUS_INVALID);
        }
    }

    private VersionRecord parseRecord(JsonNode record, String fieldPath) {
        String id = requiredText(record, "id", fieldPath + "/id");
        String minecraft = requiredText(record, "minecraft", fieldPath + "/minecraft");
        LoaderId loader = LoaderId.tryParse(requiredText(record, "loader", fieldPath + "/loader"))
                .orElseThrow(() -> invalid(fieldPath + "/loader", "Loader 标识不在白名单中"));
        String loaderVersion = nullableText(record, "loaderVersion");
        String toolchainProfile = requiredText(record, "toolchainProfile", fieldPath + "/toolchainProfile");
        JsonNode javaNode = record.get("java");
        if (javaNode == null || !javaNode.isObject()) {
            throw invalid(fieldPath + "/java", "Java 角色对象缺失");
        }
        JavaRoleRequirements java = new JavaRoleRequirements(
                requiredInt(javaNode, "hostMin", fieldPath + "/java/hostMin"),
                nullableInt(javaNode, "compiler"),
                nullableInt(javaNode, "runtime"),
                nullableInt(javaNode, "worker"));
        String mappingPolicy = nullableText(record, "mappingPolicy");
        String backend = nullableText(record, "backend");
        DatabaseStatus status = parseStatus(requiredText(record, "status", fieldPath + "/status"), fieldPath + "/status");
        List<String> evidence = textList(record.get("evidence"), fieldPath + "/evidence");
        JsonNode provenanceNode = record.get("provenance");
        if (provenanceNode == null || !provenanceNode.isArray() || provenanceNode.isEmpty()) {
            throw invalid(
                    fieldPath + "/provenance",
                    "必须提供 provenance",
                    VersionDatabaseErrorCode.PROVENANCE_INVALID);
        }
        List<ProvenanceRecord> provenance = new ArrayList<>();
        for (int index = 0; index < provenanceNode.size(); index++) {
            JsonNode item = provenanceNode.get(index);
            String provenancePath = fieldPath + "/provenance/" + index;
            requireObject(item, provenancePath);
            rejectUnknownFields(item, PROVENANCE_FIELDS, provenancePath);
            provenance.add(new ProvenanceRecord(
                    requiredText(item, "sourceName", provenancePath + "/sourceName"),
                    requiredText(item, "sourceUri", provenancePath + "/sourceUri"),
                    requiredText(item, "generatedAt", provenancePath + "/generatedAt"),
                    requiredText(item, "upstreamRevision", provenancePath + "/upstreamRevision"),
                    requiredText(item, "contentSha256", provenancePath + "/contentSha256"),
                    requiredText(item, "parserVersion", provenancePath + "/parserVersion"),
                    requiredInt(item, "schemaVersion", provenancePath + "/schemaVersion"),
                    textList(item.get("evidence"), provenancePath + "/evidence")));
        }
        return new VersionRecord(
                requiredInt(record, "schema", fieldPath + "/schema"), id, minecraft, loader, loaderVersion,
                toolchainProfile, java, mappingPolicy == null ? "" : mappingPolicy, backend, status,
                evidence, provenance);
    }

    private static DatabaseStatus parseStatus(String value, String fieldPath) {
        for (DatabaseStatus status : DatabaseStatus.values()) {
            if (status.value().equals(value)) {
                return status;
            }
        }
        throw invalid(fieldPath, "状态不在允许枚举中", VersionDatabaseErrorCode.STATUS_INVALID);
    }

    private static List<String> textList(JsonNode node, String fieldPath) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isTextual()) {
                throw invalid(fieldPath, "数组元素必须是字符串");
            }
            values.add(item.textValue());
        }
        return List.copyOf(values);
    }

    private static String requiredText(JsonNode node, String field, String path) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw invalid(path, "字段必须是非空字符串");
        }
        return value.textValue();
    }

    private static String nullableText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.textValue();
    }

    private static int requiredInt(JsonNode node, String field, String path) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber()) {
            throw invalid(path, "字段必须是整数");
        }
        return value.intValue();
    }

    private static Integer nullableInt(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.intValue();
    }

    private static void requireObject(JsonNode node, String path) {
        if (node == null || !node.isObject()) {
            throw invalid(path, "必须是 JSON 对象");
        }
    }

    private static void rejectUnknownFields(JsonNode node, Set<String> allowed, String path) {
        Iterator<String> names = node.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (!allowed.contains(name)) {
                throw invalid(path + "/" + name, "包含未知字段");
            }
        }
    }

    private static VersionDatabaseException invalid(String path, String message) {
        return invalid(path, message, VersionDatabaseErrorCode.JSON_INVALID);
    }

    private static VersionDatabaseException invalid(
            String path, String message, VersionDatabaseErrorCode code) {
        return new VersionDatabaseException(code, path, message);
    }
}
