package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.path.PathSyntax;
import cn.allinmc.loom.model.BackendCapabilitySnapshot;
import cn.allinmc.loom.model.CacheModel;
import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.ExecutionModel;
import cn.allinmc.loom.model.JavaAvailability;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomSnapshot;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingCandidateEvaluation;
import cn.allinmc.loom.model.MappingException;
import cn.allinmc.loom.model.MappingModel;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingResolutionDecision;
import cn.allinmc.loom.model.MappingScore;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingSelectionMode;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.OverlayManifest;
import cn.allinmc.loom.model.OverlayManifestEntry;
import cn.allinmc.loom.model.PlannerPolicy;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.PlannerTargetInput;
import cn.allinmc.loom.model.ProvenanceRecord;
import cn.allinmc.loom.model.ResourceStrategy;
import cn.allinmc.loom.model.SourceLayer;
import cn.allinmc.loom.model.SourceModel;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import cn.allinmc.loom.model.VersionRecord;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** 将严格的本地 Planner fixture 转换为不可变的纯值请求。 */
public final class PlannerFixtureLoader {
    private static final ObjectReader JSON = new ObjectMapper().readerFor(JsonNode.class)
            .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final String FIXTURE_TIME = "1970-01-01T00:00:00Z";
    private static final String FIXTURE_EVIDENCE = "fixture";
    private static final String FIXTURE_SOURCE_SCHEME = "fixture://";
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern DATE_TIME = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}[Tt ][0-9]{2}:[0-9]{2}:[0-9]{2}");
    private static final Pattern CAMEL_CASE_BREAK = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])");
    // 识别字段名及其常见写法，不把 workspace-tool 或 runtime 当作调用信息。
    private static final Pattern INVOCATION_METADATA = Pattern.compile(
            "(?i)(?<![a-z0-9])(?:(?:workspace|invocation|run)[\\s._-]*(?:id|uuid|token|path|dir(?:ectory)?|root|timestamp)"
                    + "|(?:run|invocation)[\\s._-]+time"
                    + "|(?:created|generated)[\\s._-]*(?:at|on|by|date|time(?:stamp)?)"
                    + "|(?:plan|request|execution|build)[\\s._-]*id|timestamp)(?![a-z0-9])"
                    + "|(?<![a-z0-9])(?:workspace|invocation|run|created|generated|time)\\s*[:=]");
    private static final Set<String> METADATA_KEYS = Set.of("workspace", "invocation", "run", "created", "generated", "time");
    private static final Set<String> ROOT_FIELDS = Set.of(
            "schemaVersion", "snapshot", "database", "targetInputs", "javaAvailability", "policy");
    private static final Set<String> SNAPSHOT_FIELDS = Set.of(
            "minecraftVersion", "loaders", "targets", "execution", "mappings", "sources", "cache");
    private static final Set<String> TARGET_FIELDS = Set.of("minecraftVersion", "loader");
    private static final Set<String> EXECUTION_FIELDS = Set.of(
            "parallel", "maxWorkers", "maxProcesses", "maxLegacyProcesses", "failFast");
    private static final Set<String> MAPPINGS_FIELDS = Set.of("policy", "options");
    private static final Set<String> SOURCES_FIELDS = Set.of("roots");
    private static final Set<String> CACHE_FIELDS = Set.of("enabled");
    private static final Set<String> DATABASE_FIELDS = Set.of(
            "schema", "snapshotId", "parserVersion", "contentSha256", "records");
    private static final Set<String> RECORD_FIELDS = Set.of(
            "schema", "id", "minecraft", "loader", "loaderVersion", "toolchainProfile", "java",
            "mappingPolicy", "backend", "status", "evidence", "provenance");
    private static final Set<String> JAVA_REQUIREMENT_FIELDS = Set.of("hostMin", "compiler", "runtime", "worker");
    private static final Set<String> PROVENANCE_FIELDS = Set.of(
            "sourceName", "sourceUri", "upstreamRevision", "contentSha256", "parserVersion", "schemaVersion",
            "evidence");
    private static final Set<String> TARGET_INPUT_FIELDS = Set.of("recordId", "mapping", "overlay", "backend");
    private static final Set<String> MAPPING_FIELDS = Set.of(
            "resolverVersion", "selectionMode", "scorePolicyId", "selectedScore", "selection", "capabilities",
            "transformationPath");
    private static final Set<String> SELECTION_FIELDS = Set.of(
            "providerId", "mappingVersion", "sourceNamespace", "targetNamespace", "contentSha256");
    private static final Set<String> STEP_FIELDS = Set.of(
            "stepId", "fromNamespace", "toNamespace", "toolId", "toolVersion");
    private static final Set<String> OVERLAY_FIELDS = Set.of(
            "resolverVersion", "targetId", "minecraftVersion", "versionFamily", "loader", "layerOrder", "selected",
            "shadowed", "resourceStrategies", "contentSha256");
    private static final Set<String> OVERLAY_ENTRY_FIELDS = Set.of(
            "logicalPath", "layer", "rootIdentity", "sha256", "fileType", "fqcn");
    private static final Set<String> BACKEND_FIELDS = Set.of(
            "backendId", "profileVersion", "capabilities", "plannedNodeTypes", "remapRequired");
    private static final Set<String> JAVA_AVAILABILITY_FIELDS = Set.of(
            "hostJava", "compilerJavas", "runtimeJavas", "workerJavas");
    private static final Set<String> POLICY_FIELDS = Set.of(
            "allowedStatuses", "allowUnverified", "requireBackend", "requiredBackendCapabilities");

    private PlannerFixtureLoader() {
    }

    /** 读取并校验一个 UTF-8 Planner fixture。 */
    public static PlannerRequest load(Path path) {
        if (path == null) {
            throw invalid("/", "fixture 路径不能为空");
        }
        try {
            byte[] bytes = Files.readAllBytes(path);
            String json = decodeUtf8(bytes);
            return parseJson(json);
        } catch (CharacterCodingException exception) {
            throw invalid("/", "必须使用严格 UTF-8 编码");
        } catch (IOException exception) {
            throw invalid("/", "无法读取严格 UTF-8 JSON");
        } catch (IllegalArgumentException exception) {
            if (exception.getMessage() != null && exception.getMessage().startsWith("fixture ")) {
                throw exception;
            }
            throw invalid("/", "fixture 数据不符合 Planner 模型约束");
        }
    }

    private static String decodeUtf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
    }

    private static PlannerRequest parseJson(String json) throws IOException {
        if (json.startsWith("\uFEFF")) {
            throw invalid("/", "不得包含 UTF-8 BOM");
        }
        try (JsonParser parser = JSON.createParser(json)) {
            if (parser.nextToken() == null) {
                throw invalid("/", "JSON 根值不能为空");
            }
            JsonNode root = JSON.readValue(parser);
            if (parser.nextToken() != null) {
                throw invalid("/", "根 JSON 值后不得存在尾随值");
            }
            return parseRoot(root);
        }
    }

    private static PlannerRequest parseRoot(JsonNode root) {
        requireObject(root, "/", ROOT_FIELDS);
        requiredV1Schema(root, "schemaVersion", "/");
        LoomSnapshot snapshot = parseSnapshot(required(root, "snapshot", "/"), "/snapshot");
        VersionDatabaseSnapshot database = parseDatabase(required(root, "database", "/"), "/database");
        List<PlannerTargetInput> targetInputs = parseTargetInputs(
                required(root, "targetInputs", "/"), "/targetInputs");
        JavaAvailability javaAvailability = parseJavaAvailability(
                required(root, "javaAvailability", "/"), "/javaAvailability");
        PlannerPolicy policy = parsePolicy(required(root, "policy", "/"), "/policy");
        // 保留字段投影的精确诊断；通过后，同一棵 JSON 树还必须符合随包发布的形状契约。
        PlannerFixtureShape.validate(root);
        return new PlannerRequest(snapshot, database, targetInputs, javaAvailability, policy);
    }

    private static LoomSnapshot parseSnapshot(JsonNode node, String path) {
        requireObject(node, path, SNAPSHOT_FIELDS);
        String minecraftVersion = requiredText(node, "minecraftVersion", path);
        List<LoaderId> loaders = parseLoaders(required(node, "loaders", path), child(path, "loaders"));
        List<LoomTarget> targets = parseTargets(required(node, "targets", path), child(path, "targets"));

        JsonNode executionNode = required(node, "execution", path);
        requireObject(executionNode, child(path, "execution"), EXECUTION_FIELDS);
        int maxWorkers = positiveInt(executionNode, "maxWorkers", child(path, "execution"));
        int maxProcesses = positiveInt(executionNode, "maxProcesses", child(path, "execution"));
        int maxLegacyProcesses = positiveInt(executionNode, "maxLegacyProcesses", child(path, "execution"));
        ExecutionModel execution = new ExecutionModel(
                requiredBoolean(executionNode, "parallel", child(path, "execution")),
                maxWorkers,
                maxProcesses,
                maxLegacyProcesses,
                requiredBoolean(executionNode, "failFast", child(path, "execution")));

        JsonNode mappingsNode = required(node, "mappings", path);
        String mappingsPath = child(path, "mappings");
        requireObject(mappingsNode, mappingsPath, MAPPINGS_FIELDS);
        MappingModel mappings = new MappingModel(
                requiredText(mappingsNode, "policy", mappingsPath),
                parseStringMap(required(mappingsNode, "options", mappingsPath), child(mappingsPath, "options")));

        JsonNode sourcesNode = required(node, "sources", path);
        String sourcesPath = child(path, "sources");
        requireObject(sourcesNode, sourcesPath, SOURCES_FIELDS);
        SourceModel sources = new SourceModel(
                parseRelativePaths(required(sourcesNode, "roots", sourcesPath), child(sourcesPath, "roots")));

        JsonNode cacheNode = required(node, "cache", path);
        String cachePath = child(path, "cache");
        requireObject(cacheNode, cachePath, CACHE_FIELDS);
        CacheModel cache = new CacheModel(requiredBoolean(cacheNode, "enabled", cachePath));
        return new LoomSnapshot(minecraftVersion, loaders, targets, execution, mappings, sources, cache);
    }

    private static List<LoaderId> parseLoaders(JsonNode node, String path) {
        requireArray(node, path);
        Set<LoaderId> loaders = EnumSet.noneOf(LoaderId.class);
        for (int index = 0; index < node.size(); index++) {
            String itemPath = path + "/" + index;
            LoaderId loader = parseLoader(requiredTextValue(node.get(index), itemPath), itemPath);
            if (!loaders.add(loader)) {
                throw invalid(itemPath, "Loader 不能重复");
            }
        }
        return loaders.stream().sorted(Comparator.comparing(LoaderId::value)).toList();
    }

    private static List<LoomTarget> parseTargets(JsonNode node, String path) {
        requireArray(node, path);
        Set<LoomTarget> targets = new HashSet<>();
        for (int index = 0; index < node.size(); index++) {
            String itemPath = path + "/" + index;
            JsonNode item = node.get(index);
            requireObject(item, itemPath, TARGET_FIELDS);
            String minecraftVersion = requiredText(item, "minecraftVersion", itemPath);
            LoaderId loader = parseLoader(requiredText(item, "loader", itemPath), child(itemPath, "loader"));
            if (!targets.add(new LoomTarget(minecraftVersion, loader))) {
                throw invalid(itemPath, "Minecraft 与 Loader 目标不能重复");
            }
        }
        return targets.stream()
                .sorted(Comparator.comparing(LoomTarget::minecraftVersion).thenComparing(target -> target.loader().value()))
                .toList();
    }

    private static VersionDatabaseSnapshot parseDatabase(JsonNode node, String path) {
        requireObject(node, path, DATABASE_FIELDS);
        int schema = requiredV1Schema(node, "schema", path);
        String snapshotId = requiredLogicalId(node, "snapshotId", path);
        String parserVersion = requiredText(node, "parserVersion", path);
        String contentSha256 = requiredSha256(node, "contentSha256", path);
        JsonNode recordsNode = required(node, "records", path);
        String recordsPath = child(path, "records");
        requireArray(recordsNode, recordsPath);

        List<VersionRecord> records = new ArrayList<>(recordsNode.size());
        Set<String> recordIds = new HashSet<>();
        for (int index = 0; index < recordsNode.size(); index++) {
            VersionRecord record = parseRecord(recordsNode.get(index), recordsPath + "/" + index);
            if (!recordIds.add(record.id())) {
                throw invalid(recordsPath + "/" + index + "/id", "数据库记录 ID 重复");
            }
            records.add(record);
        }
        return new VersionDatabaseSnapshot(schema, snapshotId, FIXTURE_TIME, parserVersion, contentSha256, records);
    }

    private static VersionRecord parseRecord(JsonNode node, String path) {
        requireObject(node, path, RECORD_FIELDS);
        int schema = requiredV1Schema(node, "schema", path);
        String id = requiredLogicalId(node, "id", path);
        String minecraft = requiredText(node, "minecraft", path);
        LoaderId loader = parseLoader(requiredText(node, "loader", path), child(path, "loader"));
        String loaderVersion = nullableText(node, "loaderVersion", path);
        String toolchainProfile = requiredText(node, "toolchainProfile", path);

        JsonNode javaNode = required(node, "java", path);
        String javaPath = child(path, "java");
        requireObject(javaNode, javaPath, JAVA_REQUIREMENT_FIELDS);
        JavaRoleRequirements java = new JavaRoleRequirements(
                positiveInt(javaNode, "hostMin", javaPath),
                nullablePositiveInt(javaNode, "compiler", javaPath),
                nullablePositiveInt(javaNode, "runtime", javaPath),
                nullablePositiveInt(javaNode, "worker", javaPath));

        String mappingPolicy = nullableText(node, "mappingPolicy", path);
        String backend = nullableText(node, "backend", path);
        String statusPath = child(path, "status");
        DatabaseStatus status = parseStatus(requiredText(node, "status", path), statusPath);
        if (status != DatabaseStatus.UNVERIFIED) {
            throw invalid(statusPath, "fixture 记录只允许 unverified 状态");
        }
        List<String> evidence = parseStrings(required(node, "evidence", path), child(path, "evidence"));
        List<ProvenanceRecord> provenance = parseProvenance(required(node, "provenance", path), child(path, "provenance"));
        return new VersionRecord(
                schema, id, minecraft, loader, loaderVersion, toolchainProfile, java,
                mappingPolicy == null ? "" : mappingPolicy, backend, status, evidence, provenance);
    }

    private static List<ProvenanceRecord> parseProvenance(JsonNode node, String path) {
        requireArray(node, path);
        List<ProvenanceRecord> result = new ArrayList<>(node.size());
        for (int index = 0; index < node.size(); index++) {
            String itemPath = path + "/" + index;
            JsonNode item = node.get(index);
            requireObject(item, itemPath, PROVENANCE_FIELDS);
            String sourceName = requiredLogicalId(item, "sourceName", itemPath);
            String sourceUri = requiredText(item, "sourceUri", itemPath);
            String upstreamRevision = requiredText(item, "upstreamRevision", itemPath);
            String contentSha256 = requiredSha256(item, "contentSha256", itemPath);
            String parserVersion = requiredText(item, "parserVersion", itemPath);
            int schemaVersion = requiredInt(item, "schemaVersion", itemPath);
            List<String> evidence = parseStrings(required(item, "evidence", itemPath), child(itemPath, "evidence"));
            result.add(new ProvenanceRecord(
                    sourceName, sourceUri, FIXTURE_TIME, upstreamRevision, contentSha256,
                    parserVersion, schemaVersion, evidence));
        }
        return List.copyOf(result);
    }

    private static List<PlannerTargetInput> parseTargetInputs(JsonNode node, String path) {
        requireArray(node, path);
        List<PlannerTargetInput> result = new ArrayList<>(node.size());
        Set<String> recordIds = new HashSet<>();
        for (int index = 0; index < node.size(); index++) {
            String itemPath = path + "/" + index;
            JsonNode item = node.get(index);
            requireObject(item, itemPath, TARGET_INPUT_FIELDS);
            String recordId = requiredLogicalId(item, "recordId", itemPath);
            if (!recordIds.add(recordId)) {
                throw invalid(child(itemPath, "recordId"), "目标输入 recordId 重复");
            }
            MappingResolutionDecision mapping = parseMapping(required(item, "mapping", itemPath), child(itemPath, "mapping"));
            OverlayManifest overlay = parseOverlay(required(item, "overlay", itemPath), child(itemPath, "overlay"));
            BackendCapabilitySnapshot backend = parseBackend(required(item, "backend", itemPath), child(itemPath, "backend"));
            result.add(new PlannerTargetInput(recordId, mapping, overlay, backend));
        }
        return List.copyOf(result);
    }

    private static MappingResolutionDecision parseMapping(JsonNode node, String path) {
        requireObject(node, path, MAPPING_FIELDS);
        String resolverVersion = requiredText(node, "resolverVersion", path);
        MappingSelectionMode selectionMode = parseSelectionMode(
                requiredText(node, "selectionMode", path), child(path, "selectionMode"));
        String scorePolicyId = requiredText(node, "scorePolicyId", path);
        int selectedScore = requiredInt(node, "selectedScore", path);
        if (selectedScore < 0) {
            throw invalid(child(path, "selectedScore"), "评分必须是非负整数");
        }
        if (selectionMode == MappingSelectionMode.AUTO
                && !MappingScore.DECLARED_PRIORITY_V1.equals(scorePolicyId)) {
            throw invalid(child(path, "scorePolicyId"), "AUTO 模式必须使用 declared-priority-v1");
        }
        if (selectionMode == MappingSelectionMode.LOCKED && !"locked-exact-v1".equals(scorePolicyId)) {
            throw invalid(child(path, "scorePolicyId"), "LOCKED 模式必须使用 locked-exact-v1");
        }
        MappingSelection selection = parseSelection(required(node, "selection", path), child(path, "selection"));
        List<String> capabilities = parseStrings(
                required(node, "capabilities", path), child(path, "capabilities"));
        List<MappingTransformationStep> transformationPath = parseTransformationPath(
                required(node, "transformationPath", path), child(path, "transformationPath"));
        validateTransformationPath(selection, transformationPath, child(path, "transformationPath"));

        String sourceUri = FIXTURE_SOURCE_SCHEME + selection.providerId() + "/" + selection.mappingVersion();
        ProvenanceRecord provenance = new ProvenanceRecord(
                selection.mappingVersion(),
                sourceUri,
                FIXTURE_TIME,
                selection.mappingVersion(),
                selection.contentSha256(),
                resolverVersion,
                1,
                List.of(FIXTURE_EVIDENCE));
        MappingCandidate candidate = new MappingCandidate(
                selection, sourceUri, provenance, capabilities, transformationPath, selectedScore);
        MappingCandidateEvaluation evaluation = new MappingCandidateEvaluation(
                candidate,
                true,
                new MappingScore(MappingScore.DECLARED_PRIORITY_V1, selectedScore),
                null,
                null,
                "仅有 fixture 声明，未校验映射文件",
                false);
        return new MappingResolutionDecision(
                resolverVersion,
                selectionMode,
                scorePolicyId,
                new MappingResolution(candidate, transformationPath),
                selectedScore,
                List.of(evaluation));
    }

    private static MappingSelection parseSelection(JsonNode node, String path) {
        requireObject(node, path, SELECTION_FIELDS);
        String providerId = requiredLogicalId(node, "providerId", path);
        String mappingVersion = requiredLogicalId(node, "mappingVersion", path);
        String sourceNamespace = requiredText(node, "sourceNamespace", path);
        String targetNamespace = requiredText(node, "targetNamespace", path);
        String contentSha256 = requiredSha256(node, "contentSha256", path);
        try {
            return new MappingSelection(
                    providerId, mappingVersion, sourceNamespace, targetNamespace, contentSha256);
        } catch (MappingException exception) {
            throw invalid(mappingFieldPath(path, exception.fieldPath()), exception.getMessage());
        }
    }

    private static List<MappingTransformationStep> parseTransformationPath(JsonNode node, String path) {
        requireArray(node, path);
        List<MappingTransformationStep> result = new ArrayList<>(node.size());
        for (int index = 0; index < node.size(); index++) {
            String itemPath = path + "/" + index;
            JsonNode item = node.get(index);
            requireObject(item, itemPath, STEP_FIELDS);
            String stepId = requiredText(item, "stepId", itemPath);
            String fromNamespace = requiredText(item, "fromNamespace", itemPath);
            String toNamespace = requiredText(item, "toNamespace", itemPath);
            String toolId = requiredText(item, "toolId", itemPath);
            String toolVersion = requiredText(item, "toolVersion", itemPath);
            try {
                result.add(new MappingTransformationStep(
                        stepId, fromNamespace, toNamespace, toolId, toolVersion));
            } catch (MappingException exception) {
                throw invalid(mappingFieldPath(itemPath, exception.fieldPath()), exception.getMessage());
            }
        }
        return List.copyOf(result);
    }

    private static void validateTransformationPath(
            MappingSelection selection, List<MappingTransformationStep> path, String fieldPath) {
        if (selection.sourceNamespace().equals(selection.targetNamespace())) {
            if (!path.isEmpty()) {
                throw invalid(fieldPath, "源命名空间与目标命名空间相同时转换路径必须为空");
            }
            return;
        }
        if (path.isEmpty()) {
            throw invalid(fieldPath, "不同命名空间必须提供转换路径");
        }
        String current = selection.sourceNamespace();
        for (int index = 0; index < path.size(); index++) {
            MappingTransformationStep step = path.get(index);
            if (!current.equals(step.fromNamespace())) {
                throw invalid(fieldPath + "/" + index + "/fromNamespace", "转换路径不连续");
            }
            current = step.toNamespace();
        }
        if (!selection.targetNamespace().equals(current)) {
            throw invalid(fieldPath, "转换路径终点与目标命名空间不一致");
        }
    }

    private static OverlayManifest parseOverlay(JsonNode node, String path) {
        requireObject(node, path, OVERLAY_FIELDS);
        String resolverVersion = requiredText(node, "resolverVersion", path);
        String targetId = requiredLogicalId(node, "targetId", path);
        String minecraftVersion = requiredText(node, "minecraftVersion", path);
        String versionFamily = requiredText(node, "versionFamily", path);
        LoaderId loader = parseLoader(requiredText(node, "loader", path), child(path, "loader"));
        List<SourceLayer> layerOrder = parseLayerOrder(required(node, "layerOrder", path), child(path, "layerOrder"));
        List<OverlayManifestEntry> selected = parseOverlayEntries(
                required(node, "selected", path), child(path, "selected"));
        List<OverlayManifestEntry> shadowed = parseOverlayEntries(
                required(node, "shadowed", path), child(path, "shadowed"));
        Map<String, ResourceStrategy> resourceStrategies = parseResourceStrategies(
                required(node, "resourceStrategies", path), child(path, "resourceStrategies"));
        String contentSha256 = requiredSha256(node, "contentSha256", path);
        String expectedTargetId = loader.value() + "-" + minecraftVersion;
        if (!expectedTargetId.equals(targetId)) {
            throw invalid(child(path, "targetId"), "Overlay targetId 必须等于 loader-minecraftVersion");
        }
        return new OverlayManifest(
                resolverVersion,
                targetId,
                minecraftVersion,
                versionFamily,
                loader,
                layerOrder,
                selected,
                shadowed,
                resourceStrategies,
                contentSha256);
    }

    private static List<SourceLayer> parseLayerOrder(JsonNode node, String path) {
        requireArray(node, path);
        List<SourceLayer> result = new ArrayList<>(node.size());
        for (int index = 0; index < node.size(); index++) {
            String value = requiredText(node, index, path);
            result.add(parseLayer(value, path + "/" + index));
        }
        if (!SourceLayer.fixedOrder().equals(result)) {
            throw invalid(path, "layerOrder 必须使用 target、loader、version-family、shared 的固定顺序");
        }
        return List.copyOf(result);
    }

    private static List<OverlayManifestEntry> parseOverlayEntries(JsonNode node, String path) {
        requireArray(node, path);
        List<OverlayManifestEntry> result = new ArrayList<>(node.size());
        for (int index = 0; index < node.size(); index++) {
            String itemPath = path + "/" + index;
            JsonNode item = node.get(index);
            requireObject(item, itemPath, OVERLAY_ENTRY_FIELDS);
            result.add(new OverlayManifestEntry(
                    requiredRelativePath(item, "logicalPath", itemPath),
                    parseLayer(requiredText(item, "layer", itemPath), child(itemPath, "layer")),
                    requiredRelativePath(item, "rootIdentity", itemPath),
                    requiredSha256(item, "sha256", itemPath),
                    requiredText(item, "fileType", itemPath),
                    nullableText(item, "fqcn", itemPath)));
        }
        return List.copyOf(result);
    }

    private static Map<String, ResourceStrategy> parseResourceStrategies(JsonNode node, String path) {
        requireObject(node, path, null);
        Map<String, ResourceStrategy> result = new TreeMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.properties().iterator();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String fieldPath = child(path, field.getKey());
            ResourceStrategy strategy = parseResourceStrategy(
                    requiredTextValue(field.getValue(), fieldPath), fieldPath);
            result.put(field.getKey(), strategy);
        }
        return Map.copyOf(result);
    }

    private static BackendCapabilitySnapshot parseBackend(JsonNode node, String path) {
        if (node == null || node.isNull()) {
            return null;
        }
        requireObject(node, path, BACKEND_FIELDS);
        return new BackendCapabilitySnapshot(
                requiredLogicalId(node, "backendId", path),
                requiredText(node, "profileVersion", path),
                new TreeSet<>(parseStrings(
                        required(node, "capabilities", path), child(path, "capabilities"))),
                new TreeSet<>(parseStrings(
                        required(node, "plannedNodeTypes", path), child(path, "plannedNodeTypes"))),
                requiredBoolean(node, "remapRequired", path));
    }

    private static JavaAvailability parseJavaAvailability(JsonNode node, String path) {
        requireObject(node, path, JAVA_AVAILABILITY_FIELDS);
        return new JavaAvailability(
                positiveInt(node, "hostJava", path),
                parsePositiveIntSet(required(node, "compilerJavas", path), child(path, "compilerJavas")),
                parsePositiveIntSet(required(node, "runtimeJavas", path), child(path, "runtimeJavas")),
                parsePositiveIntSet(required(node, "workerJavas", path), child(path, "workerJavas")));
    }

    private static PlannerPolicy parsePolicy(JsonNode node, String path) {
        requireObject(node, path, POLICY_FIELDS);
        Set<DatabaseStatus> allowedStatuses = EnumSet.noneOf(DatabaseStatus.class);
        JsonNode statusesNode = required(node, "allowedStatuses", path);
        String statusesPath = child(path, "allowedStatuses");
        requireArray(statusesNode, statusesPath);
        for (int index = 0; index < statusesNode.size(); index++) {
            String statusPath = statusesPath + "/" + index;
            allowedStatuses.add(parseStatus(requiredTextValue(statusesNode.get(index), statusPath), statusPath));
        }
        return new PlannerPolicy(
                allowedStatuses,
                requiredBoolean(node, "allowUnverified", path),
                requiredBoolean(node, "requireBackend", path),
                new LinkedHashSet<>(parseStrings(
                        required(node, "requiredBackendCapabilities", path),
                        child(path, "requiredBackendCapabilities"))));
    }

    private static List<String> parseRelativePaths(JsonNode node, String path) {
        requireArray(node, path);
        List<String> result = new ArrayList<>(node.size());
        for (int index = 0; index < node.size(); index++) {
            String itemPath = path + "/" + index;
            result.add(requiredRelativePathValue(node.get(index), itemPath));
        }
        return List.copyOf(result);
    }

    private static List<String> parseStrings(JsonNode node, String path) {
        requireArray(node, path);
        List<String> result = new ArrayList<>(node.size());
        for (int index = 0; index < node.size(); index++) {
            String itemPath = path + "/" + index;
            result.add(requiredTextValue(node.get(index), itemPath));
        }
        return List.copyOf(result);
    }

    private static Map<String, String> parseStringMap(JsonNode node, String path) {
        requireObject(node, path, null);
        Map<String, String> result = new TreeMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.properties().iterator();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String fieldPath = child(path, field.getKey());
            result.put(field.getKey(), requiredTextValue(field.getValue(), fieldPath));
        }
        return Map.copyOf(result);
    }

    private static Set<Integer> parsePositiveIntSet(JsonNode node, String path) {
        requireArray(node, path);
        Set<Integer> result = new TreeSet<>();
        for (int index = 0; index < node.size(); index++) {
            String itemPath = path + "/" + index;
            int value = requiredIntValue(node.get(index), itemPath);
            if (value < 1) {
                throw invalid(itemPath, "Java 版本必须是正整数");
            }
            result.add(value);
        }
        return Set.copyOf(result);
    }

    private static LoaderId parseLoader(String value, String path) {
        return LoaderId.tryParse(value).orElseThrow(() -> invalid(path, "Loader 必须使用小写 fabric、forge 或 neoforge"));
    }

    private static DatabaseStatus parseStatus(String value, String path) {
        for (DatabaseStatus status : DatabaseStatus.values()) {
            if (status.value().equals(value)) {
                return status;
            }
        }
        throw invalid(path, "状态必须使用现有的小写 wire 值");
    }

    private static MappingSelectionMode parseSelectionMode(String value, String path) {
        for (MappingSelectionMode mode : MappingSelectionMode.values()) {
            if (mode.name().equals(value)) {
                return mode;
            }
        }
        throw invalid(path, "selectionMode 必须使用 AUTO 或 LOCKED");
    }

    private static SourceLayer parseLayer(String value, String path) {
        for (SourceLayer layer : SourceLayer.values()) {
            if (layer.value().equals(value)) {
                return layer;
            }
        }
        throw invalid(path, "Source Overlay 层必须使用小写 wire 值");
    }

    private static ResourceStrategy parseResourceStrategy(String value, String path) {
        for (ResourceStrategy strategy : ResourceStrategy.values()) {
            if (strategy.name().equals(value)) {
                return strategy;
            }
        }
        throw invalid(path, "资源策略必须使用 ResourceStrategy 的枚举名");
    }

    private static String requiredSha256(JsonNode node, String field, String path) {
        String value = requiredText(node, field, path);
        return validateSha256(value, child(path, field));
    }

    private static String validateSha256(String value, String path) {
        if (!SHA256.matcher(value).matches()) {
            throw invalid(path, "SHA-256 必须是 64 位小写十六进制摘要");
        }
        return value;
    }

    private static String requiredRelativePath(JsonNode node, String field, String path) {
        String value = requiredText(node, field, path);
        if (isAbsolutePath(value)) {
            throw invalid(child(path, field), "路径必须是相对逻辑路径");
        }
        return value;
    }

    private static String requiredRelativePathValue(JsonNode node, String path) {
        String value = requiredTextValue(node, path);
        if (isAbsolutePath(value)) {
            throw invalid(path, "路径必须是相对逻辑路径");
        }
        return value;
    }

    private static String requiredText(JsonNode node, String field, String path) {
        return requiredTextValue(required(node, field, path), child(path, field));
    }

    private static String requiredText(JsonNode array, int index, String path) {
        return requiredTextValue(array.get(index), path + "/" + index);
    }

    private static String requiredLogicalId(JsonNode node, String field, String path) {
        String value = requiredText(node, field, path);
        if (!MappingDecisionKeys.logicalId(value)) {
            throw invalid(child(path, field), "必须是稳定逻辑标识");
        }
        return value;
    }

    private static String nullableText(JsonNode node, String field, String path) {
        JsonNode value = required(node, field, path);
        if (value.isNull()) {
            return null;
        }
        return requiredTextValue(value, child(path, field));
    }

    private static String requiredTextValue(JsonNode node, String path) {
        if (node == null || !node.isTextual()) {
            throw invalid(path, "必须是字符串");
        }
        String value = node.textValue();
        if (value == null || value.isBlank()) {
            throw invalid(path, "字符串不能为空");
        }
        validatePortableText(value, path);
        return value;
    }

    private static boolean requiredBoolean(JsonNode node, String field, String path) {
        return requiredBooleanValue(required(node, field, path), child(path, field));
    }

    private static boolean requiredBooleanValue(JsonNode node, String path) {
        if (node == null || !node.isBoolean()) {
            throw invalid(path, "必须是布尔值");
        }
        return node.booleanValue();
    }

    private static int positiveInt(JsonNode node, String field, String path) {
        int value = requiredInt(node, field, path);
        if (value < 1) {
            throw invalid(child(path, field), "必须是正整数");
        }
        return value;
    }

    private static Integer nullablePositiveInt(JsonNode node, String field, String path) {
        JsonNode value = required(node, field, path);
        if (value.isNull()) {
            return null;
        }
        int parsed = requiredIntValue(value, child(path, field));
        if (parsed < 1) {
            throw invalid(child(path, field), "必须是正整数或 null");
        }
        return parsed;
    }

    private static int requiredV1Schema(JsonNode node, String field, String path) {
        int schema = requiredInt(node, field, path);
        if (schema != 1) {
            throw invalid(child(path, field), "仅支持 " + field + " 为 1");
        }
        return schema;
    }

    private static int requiredInt(JsonNode node, String field, String path) {
        return requiredIntValue(required(node, field, path), child(path, field));
    }

    private static int requiredIntValue(JsonNode node, String path) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
            throw invalid(path, "必须是有效的 32 位整数");
        }
        return node.intValue();
    }

    private static JsonNode required(JsonNode node, String field, String path) {
        if (node == null || !node.isObject() || !node.has(field)) {
            throw invalid(child(path, field), "缺少必填字段");
        }
        return node.get(field);
    }

    private static void requireObject(JsonNode node, String path, Set<String> allowedFields) {
        if (node == null || !node.isObject()) {
            throw invalid(path, "必须是对象");
        }
        Iterator<String> fields = node.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            String fieldPath = child(path, field);
            if (METADATA_KEYS.contains(field.strip().toLowerCase(Locale.ROOT))) {
                throw invalid(fieldPath, "不得包含工作区、调用或时间信息");
            }
            validatePortableText(field, fieldPath);
            if (allowedFields != null && !allowedFields.contains(field)) {
                throw invalid(fieldPath, "未知字段");
            }
        }
    }

    private static void requireArray(JsonNode node, String path) {
        if (node == null || !node.isArray()) {
            throw invalid(path, "必须是数组");
        }
    }

    private static String child(String path, String field) {
        return "/".equals(path) ? "/" + field : path + "/" + field;
    }

    private static String mappingFieldPath(String path, String field) {
        return field == null || field.isBlank() ? path : child(path, field);
    }

    private static void validatePortableText(String value, String path) {
        if (value.isBlank() || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            throw invalid(path, "文本必须非空且不得包含换行");
        }
        if (UUID.matcher(value).find()) {
            throw invalid(path, "不得使用随机 UUID");
        }
        if (isAbsolutePath(value.stripLeading())) {
            throw invalid(path, "不得使用绝对路径");
        }
        String separated = CAMEL_CASE_BREAK.matcher(value).replaceAll(" ");
        if (DATE_TIME.matcher(value).find() || INVOCATION_METADATA.matcher(separated).find()) {
            throw invalid(path, "不得包含工作区、调用或时间信息");
        }
    }

    private static boolean isAbsolutePath(String value) {
        return value.startsWith("/")
                || value.startsWith("\\")
                || PathSyntax.hasDriveAbsolutePrefix(value);
    }

    private static IllegalArgumentException invalid(String path, String message) {
        return new IllegalArgumentException("fixture 字段 " + path + "：" + message);
    }
}
