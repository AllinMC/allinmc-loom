package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.diagnostics.DiagnosticPaths;
import cn.allinmc.loom.engine.internal.schema.PathSchemas;
import cn.allinmc.loom.model.MappingLock;
import cn.allinmc.loom.model.MappingLock.Database;
import cn.allinmc.loom.model.MappingLock.Mapping;
import cn.allinmc.loom.model.MappingLock.Proof;
import cn.allinmc.loom.model.MappingLock.Target;
import cn.allinmc.loom.model.MappingLockException;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingTransformationStep;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.ValidationMessage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 严格实现映射锁 v1 的规范 JSON 编解码。 */
public final class MappingLockCodec {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final JsonSchema SCHEMA = loadSchema();
    private static final Set<String> ROOT_FIELDS = Set.of("schemaVersion", "database", "targets", "lockSha256");
    private static final Set<String> DATABASE_FIELDS = Set.of("schema", "snapshotId", "contentSha256");
    private static final Set<String> TARGET_FIELDS = Set.of(
            "recordId", "minecraftVersion", "loader", "loaderVersion", "backend", "toolchainProfile", "status", "mapping");
    private static final Set<String> MAPPING_FIELDS = Set.of(
            "providerId", "mappingVersion", "sourceNamespace", "targetNamespace", "contentSha256", "sourceUri",
            "provenance", "capabilities", "transformationPath");
    private static final Set<String> PROOF_FIELDS = Set.of(
            "sourceName", "sourceUri", "upstreamRevision", "contentSha256", "parserVersion", "schemaVersion", "evidence");
    private static final Set<String> STEP_FIELDS = Set.of(
            "stepId", "fromNamespace", "toNamespace", "toolId", "toolVersion");
    private static final String SOURCE_URI_PREFIX = "fixture://";
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(?![A-Za-z0-9])");

    private MappingLockCodec() {
    }

    public static MappingLock read(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw error("AICL-LOCK-INPUT", null, "锁文件字节不能为空");
        }
        if (hasUtf8Bom(bytes)) {
            throw error("AICL-LOCK-FORMAT", null, "锁文件不得包含 BOM");
        }
        JsonNode root = parse(bytes);
        requireObjectFields(root, ROOT_FIELDS, "$");
        int schemaVersion = requiredInt(root, "schemaVersion", "$.schemaVersion");
        if (schemaVersion != 1) {
            throw error("AICL-LOCK-VERSION", "$.schemaVersion", "只支持锁文件版本 1");
        }
        validateKnownFields(root);
        validateSchema(root);
        String lockSha256 = requiredText(root, "lockSha256", "$.lockSha256");
        MappingLock value = fromTree(root);
        rejectDuplicateTargets(value.targets());
        String expected = digest(writeJson(canonicalRootWithoutDigest(value)));
        if (!expected.equals(lockSha256)) {
            throw error("AICL-LOCK-DIGEST", "$.lockSha256", "锁文件自摘要不匹配");
        }
        validateSemantics(value);
        return value;
    }

    public static byte[] write(MappingLock value) {
        if (value == null) {
            throw error("AICL-LOCK-INPUT", null, "锁模型不能为空");
        }
        rejectDuplicateTargets(value.targets());
        validateSemantics(value);
        Map<String, Object> withoutDigest = canonicalRootWithoutDigest(value);
        String lockSha256 = digest(writeJson(withoutDigest));
        Map<String, Object> root = new LinkedHashMap<>(withoutDigest);
        root.put("lockSha256", lockSha256);
        validateSchemaNode(root, "$");
        byte[] compact = writeJson(root);
        byte[] result = new byte[compact.length + 1];
        System.arraycopy(compact, 0, result, 0, compact.length);
        result[result.length - 1] = '\n';
        read(result);
        return result;
    }

    private static JsonNode parse(byte[] bytes) {
        String text = decodeUtf8(bytes);
        try (JsonParser parser = MAPPER.getFactory().createParser(text)) {
            if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                throw error("AICL-LOCK-FORMAT", "$", "锁文件根值必须是对象");
            }
            JsonNode root = MAPPER.readTree(parser);
            if (parser.nextToken() != null) {
                throw error("AICL-LOCK-FORMAT", "$", "锁文件不得包含尾随 JSON 值");
            }
            return root;
        } catch (MappingLockException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw error("AICL-LOCK-FORMAT", "$", "锁文件不是合法 JSON", exception);
        }
    }

    private static String decodeUtf8(byte[] bytes) {
        try {
            CharBuffer text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes));
            return text.toString();
        } catch (CharacterCodingException exception) {
            throw error("AICL-LOCK-FORMAT", "$", "锁文件必须是严格 UTF-8", exception);
        }
    }

    private static void validateKnownFields(JsonNode root) {
        requireObjectFields(root, ROOT_FIELDS, "$");
        JsonNode database = requiredObject(root, "database", "$.database");
        requireObjectFields(database, DATABASE_FIELDS, "$.database");
        JsonNode targets = requiredArray(root, "targets", "$.targets");
        for (int index = 0; index < targets.size(); index++) {
            String path = "$.targets[" + index + "]";
            JsonNode target = targets.get(index);
            requireObjectFields(target, TARGET_FIELDS, path);
            JsonNode mapping = requiredObject(target, "mapping", path + ".mapping");
            requireObjectFields(mapping, MAPPING_FIELDS, path + ".mapping");
            JsonNode proof = requiredObject(mapping, "provenance", path + ".mapping.provenance");
            requireObjectFields(proof, PROOF_FIELDS, path + ".mapping.provenance");
            JsonNode steps = requiredArray(mapping, "transformationPath", path + ".mapping.transformationPath");
            for (int stepIndex = 0; stepIndex < steps.size(); stepIndex++) {
                String stepPath = path + ".mapping.transformationPath[" + stepIndex + "]";
                requireObjectFields(steps.get(stepIndex), STEP_FIELDS, stepPath);
            }
        }
    }

    private static MappingLock fromTree(JsonNode root) {
        JsonNode database = requiredObject(root, "database", "$.database");
        requireObjectFields(database, DATABASE_FIELDS, "$.database");
        Database databaseValue = new Database(
                requiredInt(database, "schema", "$.database.schema"),
                requiredText(database, "snapshotId", "$.database.snapshotId"),
                requiredText(database, "contentSha256", "$.database.contentSha256"));

        JsonNode targets = requiredArray(root, "targets", "$.targets");
        List<Target> targetValues = new ArrayList<>();
        for (int index = 0; index < targets.size(); index++) {
            String path = "$.targets[" + index + "]";
            JsonNode target = targets.get(index);
            requireObjectFields(target, TARGET_FIELDS, path);
            JsonNode mapping = requiredObject(target, "mapping", path + ".mapping");
            requireObjectFields(mapping, MAPPING_FIELDS, path + ".mapping");
            JsonNode proof = requiredObject(mapping, "provenance", path + ".mapping.provenance");
            requireObjectFields(proof, PROOF_FIELDS, path + ".mapping.provenance");
            JsonNode transformationPath = requiredArray(mapping, "transformationPath", path + ".mapping.transformationPath");
            List<MappingTransformationStep> steps = new ArrayList<>();
            for (int stepIndex = 0; stepIndex < transformationPath.size(); stepIndex++) {
                String stepPath = path + ".mapping.transformationPath[" + stepIndex + "]";
                JsonNode step = transformationPath.get(stepIndex);
                requireObjectFields(step, STEP_FIELDS, stepPath);
                steps.add(new MappingTransformationStep(
                        requiredText(step, "stepId", stepPath + ".stepId"),
                        requiredText(step, "fromNamespace", stepPath + ".fromNamespace"),
                        requiredText(step, "toNamespace", stepPath + ".toNamespace"),
                        requiredText(step, "toolId", stepPath + ".toolId"),
                        requiredText(step, "toolVersion", stepPath + ".toolVersion")));
            }
            List<String> capabilities = strings(mapping, "capabilities", path + ".mapping.capabilities");
            List<String> evidence = strings(proof, "evidence", path + ".mapping.provenance.evidence");
            Proof proofValue = new Proof(
                    requiredText(proof, "sourceName", path + ".mapping.provenance.sourceName"),
                    requiredText(proof, "sourceUri", path + ".mapping.provenance.sourceUri"),
                    requiredText(proof, "upstreamRevision", path + ".mapping.provenance.upstreamRevision"),
                    requiredText(proof, "contentSha256", path + ".mapping.provenance.contentSha256"),
                    requiredText(proof, "parserVersion", path + ".mapping.provenance.parserVersion"),
                    requiredInt(proof, "schemaVersion", path + ".mapping.provenance.schemaVersion"),
                    evidence);
            Mapping mappingValue = new Mapping(
                    new MappingSelection(
                            requiredText(mapping, "providerId", path + ".mapping.providerId"),
                            requiredText(mapping, "mappingVersion", path + ".mapping.mappingVersion"),
                            requiredText(mapping, "sourceNamespace", path + ".mapping.sourceNamespace"),
                            requiredText(mapping, "targetNamespace", path + ".mapping.targetNamespace"),
                            requiredText(mapping, "contentSha256", path + ".mapping.contentSha256")),
                    requiredText(mapping, "sourceUri", path + ".mapping.sourceUri"),
                    proofValue,
                    capabilities,
                    steps);
            targetValues.add(new Target(
                    requiredText(target, "recordId", path + ".recordId"),
                    requiredText(target, "minecraftVersion", path + ".minecraftVersion"),
                    requiredText(target, "loader", path + ".loader"),
                    nullableText(target, "loaderVersion", path + ".loaderVersion"),
                    nullableText(target, "backend", path + ".backend"),
                    requiredText(target, "toolchainProfile", path + ".toolchainProfile"),
                    requiredText(target, "status", path + ".status"),
                    mappingValue));
        }
        return new MappingLock(databaseValue, targetValues);
    }

    private static Map<String, Object> canonicalRootWithoutDigest(MappingLock value) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaVersion", 1);
        root.put("database", database(value.database()));
        root.put("targets", value.targets().stream().map(MappingLockCodec::target).toList());
        return root;
    }

    private static Map<String, Object> database(Database value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", value.schema());
        result.put("snapshotId", value.snapshotId());
        result.put("contentSha256", value.contentSha256());
        return result;
    }

    private static Map<String, Object> target(Target value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("recordId", value.recordId());
        result.put("minecraftVersion", value.minecraftVersion());
        result.put("loader", value.loader());
        result.put("loaderVersion", value.loaderVersion());
        result.put("backend", value.backend());
        result.put("toolchainProfile", value.toolchainProfile());
        result.put("status", value.status());
        result.put("mapping", mapping(value.mapping()));
        return result;
    }

    private static Map<String, Object> mapping(Mapping value) {
        Map<String, Object> result = new LinkedHashMap<>();
        MappingSelection selection = value.selection();
        result.put("providerId", selection.providerId());
        result.put("mappingVersion", selection.mappingVersion());
        result.put("sourceNamespace", selection.sourceNamespace());
        result.put("targetNamespace", selection.targetNamespace());
        result.put("contentSha256", selection.contentSha256());
        result.put("sourceUri", value.sourceUri());
        result.put("provenance", proof(value.provenance()));
        result.put("capabilities", value.capabilities());
        result.put("transformationPath", value.transformationPath().stream().map(MappingLockCodec::step).toList());
        return result;
    }

    private static Map<String, Object> proof(Proof value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sourceName", value.sourceName());
        result.put("sourceUri", value.sourceUri());
        result.put("upstreamRevision", value.upstreamRevision());
        result.put("contentSha256", value.contentSha256());
        result.put("parserVersion", value.parserVersion());
        result.put("schemaVersion", value.schemaVersion());
        result.put("evidence", value.evidence());
        return result;
    }

    private static Map<String, Object> step(MappingTransformationStep value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("stepId", value.stepId());
        result.put("fromNamespace", value.fromNamespace());
        result.put("toNamespace", value.toNamespace());
        result.put("toolId", value.toolId());
        result.put("toolVersion", value.toolVersion());
        return result;
    }

    private static void validateSemantics(MappingLock value) {
        rejectUnsafeText(value.database().snapshotId(), "$.database.snapshotId");
        for (Target target : value.targets()) {
            String path = "$.targets[" + target.recordId() + "]";
            Mapping mapping = target.mapping();
            MappingSelection selection = mapping.selection();
            Proof proof = mapping.provenance();
            String expectedSourceUri = SOURCE_URI_PREFIX + selection.providerId() + "/" + proof.sourceName();
            if (!MappingDecisionKeys.logicalId(selection.providerId()) || !MappingDecisionKeys.logicalId(proof.sourceName())
                    || !mapping.sourceUri().equals(expectedSourceUri)
                    || !mapping.sourceUri().equals(proof.sourceUri())) {
                throw error("AICL-LOCK-FORMAT", path + ".mapping.sourceUri", "来源地址必须匹配 provider 与来源证明的稳定逻辑 URI");
            }
            if (!selection.contentSha256().equalsIgnoreCase(proof.contentSha256())) {
                throw error("AICL-LOCK-FORMAT", path + ".mapping.provenance.contentSha256", "来源证明摘要必须与选中摘要一致");
            }
            validateTransformationPath(selection, mapping.transformationPath(), path + ".mapping.transformationPath");
            rejectUnsafeText(target.recordId(), path + ".recordId");
            rejectUnsafeText(target.minecraftVersion(), path + ".minecraftVersion");
            rejectUnsafeText(target.loader(), path + ".loader");
            rejectUnsafeText(target.loaderVersion(), path + ".loaderVersion");
            rejectUnsafeText(target.backend(), path + ".backend");
            rejectUnsafeText(target.toolchainProfile(), path + ".toolchainProfile");
            rejectUnsafeText(target.status(), path + ".status");
            rejectUnsafeText(selection.providerId(), path + ".mapping.providerId");
            rejectUnsafeText(selection.mappingVersion(), path + ".mapping.mappingVersion");
            rejectUnsafeText(selection.sourceNamespace(), path + ".mapping.sourceNamespace");
            rejectUnsafeText(selection.targetNamespace(), path + ".mapping.targetNamespace");
            for (String capability : mapping.capabilities()) {
                rejectUnsafeText(capability, path + ".mapping.capabilities");
            }
            rejectUnsafeText(mapping.provenance().sourceName(), path + ".mapping.provenance.sourceName");
            rejectUnsafeText(mapping.provenance().upstreamRevision(), path + ".mapping.provenance.upstreamRevision");
            rejectUnsafeText(mapping.provenance().parserVersion(), path + ".mapping.provenance.parserVersion");
            for (String evidence : mapping.provenance().evidence()) {
                rejectUnsafeText(evidence, path + ".mapping.provenance.evidence");
            }
            for (int stepIndex = 0; stepIndex < mapping.transformationPath().size(); stepIndex++) {
                MappingTransformationStep step = mapping.transformationPath().get(stepIndex);
                String stepPath = path + ".mapping.transformationPath[" + stepIndex + "]";
                rejectUnsafeText(step.stepId(), stepPath + ".stepId");
                rejectUnsafeText(step.fromNamespace(), stepPath + ".fromNamespace");
                rejectUnsafeText(step.toNamespace(), stepPath + ".toNamespace");
                rejectUnsafeText(step.toolId(), stepPath + ".toolId");
                rejectUnsafeText(step.toolVersion(), stepPath + ".toolVersion");
            }
        }
    }

    private static void validateTransformationPath(
            MappingSelection selection, List<MappingTransformationStep> path, String fieldPath) {
        String source = selection.sourceNamespace();
        String target = selection.targetNamespace();
        if (path.isEmpty()) {
            if (!source.equals(target)) {
                throw error("AICL-LOCK-FORMAT", fieldPath, "源与目标命名空间不同的时候转换路径不能为空");
            }
            return;
        }
        String current = source;
        for (int index = 0; index < path.size(); index++) {
            MappingTransformationStep step = path.get(index);
            if (!current.equals(step.fromNamespace())) {
                throw error("AICL-LOCK-FORMAT", fieldPath + "[" + index + "].fromNamespace", "转换路径必须连续");
            }
            current = step.toNamespace();
        }
        if (!target.equals(current)) {
            throw error("AICL-LOCK-FORMAT", fieldPath, "转换路径终点必须是目标命名空间");
        }
    }

    private static void rejectDuplicateTargets(List<Target> targets) {
        Set<String> identities = new HashSet<>();
        for (Target target : targets) {
            String identity = target.minecraftVersion() + "\u0000" + target.loader() + "\u0000" + target.recordId();
            if (!identities.add(identity)) {
                throw error("AICL-LOCK-TARGET", "$.targets", "目标组合不得重复");
            }
        }
    }

    private static void validateSchema(JsonNode root) {
        Set<ValidationMessage> errors = SCHEMA.validate(root);
        if (!errors.isEmpty()) {
            ValidationMessage first = errors.iterator().next();
            String path = first.getInstanceLocation().toString();
            String key = first.getMessageKey();
            String code = path.startsWith("/targets")
                    && !Set.of("type", "required", "additionalProperties", "minItems").contains(key)
                    ? "AICL-LOCK-TARGET"
                    : "AICL-LOCK-FORMAT";
            throw error(code, path, "锁文件不符合 v1 Schema：" + first.getMessage());
        }
    }

    private static void validateSchemaNode(Object value, String path) {
        JsonNode node = MAPPER.valueToTree(value);
        try {
            validateSchema(node);
        } catch (IllegalArgumentException exception) {
            throw error("AICL-LOCK-FORMAT", path, "锁模型不符合 v1 Schema", exception);
        }
    }

    private static void requireObjectFields(JsonNode node, Set<String> allowed, String path) {
        if (node == null || !node.isObject()) {
            throw error("AICL-LOCK-FORMAT", path, "值必须是对象");
        }
        Iterator<String> names = node.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (!allowed.contains(name)) {
                throw error("AICL-LOCK-FORMAT", path + "." + name, "未知字段");
            }
        }
    }

    private static JsonNode requiredObject(JsonNode parent, String field, String path) {
        JsonNode node = parent.get(field);
        if (node == null || !node.isObject()) {
            throw error("AICL-LOCK-FORMAT", path, "字段必须是对象");
        }
        return node;
    }

    private static JsonNode requiredArray(JsonNode parent, String field, String path) {
        JsonNode node = parent.get(field);
        if (node == null || !node.isArray()) {
            throw error("AICL-LOCK-FORMAT", path, "字段必须是数组");
        }
        return node;
    }

    private static List<String> strings(JsonNode parent, String field, String path) {
        JsonNode node = requiredArray(parent, field, path);
        List<String> values = new ArrayList<>(node.size());
        for (int index = 0; index < node.size(); index++) {
            JsonNode value = node.get(index);
            if (!value.isTextual() || value.textValue().isBlank()) {
                throw error("AICL-LOCK-FORMAT", path + "[" + index + "]", "数组元素必须是非空字符串");
            }
            values.add(value.textValue());
        }
        return values;
    }

    private static String requiredText(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw error("AICL-LOCK-FORMAT", path, "字段必须是非空字符串");
        }
        return value.textValue();
    }

    private static String nullableText(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw error("AICL-LOCK-FORMAT", path, "字段必须是非空字符串或 null");
        }
        return value.textValue();
    }

    private static int requiredInt(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw error("AICL-LOCK-FORMAT", path, "字段必须是整数");
        }
        return value.intValue();
    }

    private static byte[] writeJson(Object value) {
        try {
            return MAPPER.writeValueAsBytes(value);
        } catch (JsonProcessingException exception) {
            throw error("AICL-LOCK-FORMAT", "$", "锁模型无法序列化", exception);
        }
    }

    private static String digest(byte[] bytes) {
        try {
            byte[] result = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder text = new StringBuilder(64);
            for (byte value : result) {
                text.append(String.format("%02x", value & 0xff));
            }
            return text.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw error("AICL-LOCK-DIGEST", null, "运行时缺少 SHA-256", exception);
        }
    }

    private static void rejectUnsafeText(String value, String path) {
        if (value == null) {
            return;
        }
        String folded = value.toLowerCase(Locale.ROOT);
        if (folded.contains("file:") || UUID_PATTERN.matcher(value).find()
                || DiagnosticPaths.containsManifestOrLockPath(value)) {
            throw error("AICL-LOCK-FORMAT", path, "字段不得包含本机路径或调用级 UUID");
        }
    }

    private static boolean hasUtf8Bom(byte[] bytes) {
        return bytes.length >= 3 && bytes[0] == (byte) 0xef && bytes[1] == (byte) 0xbb && bytes[2] == (byte) 0xbf;
    }

    private static JsonSchema loadSchema() {
        try (InputStream stream = MappingLockCodec.class.getResourceAsStream("/mapping-lock.schema.json")) {
            if (stream == null) {
                throw new IllegalStateException("引擎未提供 mapping-lock.schema.json");
            }
            JsonNode schema = MAPPER.readTree(stream);
            return PathSchemas.compile(schema);
        } catch (IOException exception) {
            throw new IllegalStateException("无法加载映射锁 Schema", exception);
        }
    }

    private static MappingLockException error(String code, String fieldPath, String message) {
        return new MappingLockException(code, fieldPath, message);
    }

    private static MappingLockException error(String code, String fieldPath, String message, Throwable cause) {
        return new MappingLockException(code, fieldPath, message, cause);
    }
}
