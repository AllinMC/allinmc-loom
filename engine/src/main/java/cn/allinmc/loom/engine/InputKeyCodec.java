package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.path.PathSyntax;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

public final class InputKeyCodec {
    private static final ObjectWriter JSON = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .disable(SerializationFeature.INDENT_OUTPUT)
            .disable(JsonWriteFeature.ESCAPE_NON_ASCII, JsonWriteFeature.ESCAPE_FORWARD_SLASHES)
            .build().writer();
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Set<String> MINECRAFT_METADATA = Set.of("gameVersion", "releaseChannel");
    private static final Set<String> LOADER_METADATA = Set.of("loaderFamily", "minecraftVersion");
    private static final Set<String> MAPPING_OPTIONS = Set.of("stripSynthetic", "unmatched");
    private static final Set<String> REMAP_OPTIONS = Set.of("fixRecords", "removeUnused");

    private InputKeyCodec() {
    }

    public static CanonicalInputKey encode(int schemaVersion, InputKeyInputs input) {
        if (schemaVersion <= 0) {
            throw InputKeyException.invalid("schemaVersion", "必须是正整数");
        }
        if (input == null) {
            throw InputKeyException.invalid("inputs", "不能为空");
        }
        Projection projection = project(input);
        Map<String, Object> document = new TreeMap<>();
        document.put("inputs", projection.fields());
        document.put("kind", projection.kind());
        document.put("schemaVersion", schemaVersion);
        try {
            byte[] bytes = JSON.writeValueAsBytes(document);
            return new CanonicalInputKey(schemaVersion, projection.kind(), bytes, sha256(bytes));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法编码规范输入键", exception);
        }
    }

    private static Projection project(InputKeyInputs input) {
        if (input instanceof InputKeyInputs.Minecraft minecraft) {
            return minecraft(minecraft);
        }
        if (input instanceof InputKeyInputs.Loader loader) {
            return loader(loader);
        }
        if (input instanceof InputKeyInputs.Mapping mapping) {
            return mapping(mapping);
        }
        if (input instanceof InputKeyInputs.Overlay overlay) {
            return overlay(overlay);
        }
        if (input instanceof InputKeyInputs.Compile compile) {
            return compile(compile);
        }
        if (input instanceof InputKeyInputs.Remap remap) {
            return remap(remap);
        }
        throw InputKeyException.invalid("inputs", "不支持的输入类型");
    }

    private static Projection minecraft(InputKeyInputs.Minecraft input) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("coordinate", text(input.coordinate(), "coordinate"));
        fields.put("artifactType", text(input.artifactType(), "artifactType"));
        fields.put("contentSha256", digest(input.contentSha256(), "contentSha256"));
        fields.put("metadata", allowedMap(input.metadata(), "metadata", MINECRAFT_METADATA));
        return new Projection("minecraft", fields);
    }

    private static Projection loader(InputKeyInputs.Loader input) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("coordinate", text(input.coordinate(), "coordinate"));
        fields.put("version", text(input.version(), "version"));
        fields.put("contentSha256", digest(input.contentSha256(), "contentSha256"));
        fields.put("metadata", allowedMap(input.metadata(), "metadata", LOADER_METADATA));
        return new Projection("loader", fields);
    }

    private static Projection mapping(InputKeyInputs.Mapping input) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("provider", text(input.providerId(), "providerId"));
        fields.put("version", text(input.mappingVersion(), "mappingVersion"));
        fields.put("sourceNamespace", text(input.sourceNamespace(), "sourceNamespace"));
        fields.put("targetNamespace", text(input.targetNamespace(), "targetNamespace"));
        fields.put("contentSha256", digest(input.contentSha256(), "contentSha256"));
        fields.put("transformations", transformationRows(input.transformations()));
        fields.put("options", allowedMap(input.options(), "options", MAPPING_OPTIONS));
        return new Projection("mapping", fields);
    }

    private static Projection overlay(InputKeyInputs.Overlay input) {
        List<OverlayRow> rows = new ArrayList<>();
        for (InputKeyInputs.OverlayEntry entry : input.entries()) {
            rows.add(overlayRow(entry));
        }
        rows.sort(Comparator.comparing(OverlayRow::logicalPath)
                .thenComparing(OverlayRow::fileType)
                .thenComparing(OverlayRow::contentSha256)
                .thenComparing(OverlayRow::strategy));
        List<Map<String, Object>> entries = rows.stream().map(InputKeyCodec::overlayFields).toList();

        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("entries", entries);
        fields.put("layerOrder", orderedStrings(input.layerOrder(), "layerOrder"));
        fields.put("mergeStrategy", text(input.resourceStrategy(), "resourceStrategy"));
        return new Projection("overlay", fields);
    }

    private static Projection compile(InputKeyInputs.Compile input) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("overlayKey", digest(input.overlayKey(), "overlayKey"));
        fields.put("classpath", classpathRows(input.classpath()));
        fields.put("processors", processorRows(input.processors()));
        fields.put("compilerId", text(input.compilerId(), "compilerId"));
        fields.put("compilerVersion", text(input.compilerVersion(), "compilerVersion"));
        fields.put("compilerContentSha256", digest(input.compilerContentSha256(), "compilerContentSha256"));
        if (input.release() <= 0) {
            throw InputKeyException.invalid("release", "必须是正整数");
        }
        fields.put("release", input.release());
        fields.put("arguments", orderedStrings(input.arguments(), "arguments"));
        return new Projection("compile", fields);
    }

    private static Projection remap(InputKeyInputs.Remap input) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("compiledContentSha256", digest(input.compiledContentSha256(), "compiledContentSha256"));
        fields.put("mappingKey", digest(input.mappingKey(), "mappingKey"));
        fields.put("remapperId", text(input.remapperId(), "remapperId"));
        fields.put("remapperVersion", text(input.remapperVersion(), "remapperVersion"));
        fields.put("remapperContentSha256", digest(input.remapperContentSha256(), "remapperContentSha256"));
        fields.put("options", allowedMap(input.options(), "options", REMAP_OPTIONS));
        return new Projection("remap", fields);
    }

    private static List<Map<String, Object>> transformationRows(
            List<InputKeyInputs.TransformationStep> transformations) {
        List<Map<String, Object>> rows = new ArrayList<>(transformations.size());
        for (int index = 0; index < transformations.size(); index++) {
            InputKeyInputs.TransformationStep step = transformations.get(index);
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("stepId", text(step.stepId(), "transformations[" + index + "].stepId"));
            fields.put("fromNamespace", text(step.fromNamespace(), "transformations[" + index + "].fromNamespace"));
            fields.put("toNamespace", text(step.toNamespace(), "transformations[" + index + "].toNamespace"));
            fields.put("toolId", text(step.toolId(), "transformations[" + index + "].toolId"));
            fields.put("toolVersion", text(step.toolVersion(), "transformations[" + index + "].toolVersion"));
            rows.add(fields);
        }
        return List.copyOf(rows);
    }

    private static List<Map<String, Object>> classpathRows(List<InputKeyInputs.ClasspathEntry> entries) {
        List<Map<String, Object>> rows = new ArrayList<>(entries.size());
        for (int index = 0; index < entries.size(); index++) {
            InputKeyInputs.ClasspathEntry entry = entries.get(index);
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("coordinate", text(entry.coordinate(), "classpath[" + index + "].coordinate"));
            fields.put("contentSha256", digest(entry.contentSha256(), "classpath[" + index + "].contentSha256"));
            rows.add(fields);
        }
        return List.copyOf(rows);
    }

    private static List<Map<String, Object>> processorRows(List<InputKeyInputs.ProcessorEntry> entries) {
        List<Map<String, Object>> rows = new ArrayList<>(entries.size());
        for (int index = 0; index < entries.size(); index++) {
            InputKeyInputs.ProcessorEntry entry = entries.get(index);
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("coordinate", text(entry.coordinate(), "processors[" + index + "].coordinate"));
            fields.put("contentSha256", digest(entry.contentSha256(), "processors[" + index + "].contentSha256"));
            rows.add(fields);
        }
        return List.copyOf(rows);
    }

    private static OverlayRow overlayRow(InputKeyInputs.OverlayEntry entry) {
        return new OverlayRow(
                logicalPath(entry.logicalPath(), "logicalPath"),
                text(entry.fileType(), "fileType"),
                digest(entry.contentSha256(), "contentSha256"),
                text(entry.strategy(), "strategy"));
    }

    private static Map<String, Object> overlayFields(OverlayRow row) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("logicalPath", row.logicalPath());
        fields.put("fileType", row.fileType());
        fields.put("contentSha256", row.contentSha256());
        fields.put("strategy", row.strategy());
        return fields;
    }

    private static Map<String, String> allowedMap(
            Map<String, String> source, String fieldPath, Set<String> allowedKeys) {
        if (source == null) {
            throw InputKeyException.invalid(fieldPath, "不能为空");
        }
        Map<String, String> result = new TreeMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw InputKeyException.invalid(fieldPath, "键必须是字符串");
            }
            if (!allowedKeys.contains(key)) {
                throw InputKeyException.invalid(fieldPath, "包含未知字段：" + key);
            }
            if (!(entry.getValue() instanceof String value)) {
                throw InputKeyException.invalid(fieldPath + "." + key, "值必须是字符串且不能为空");
            }
            result.put(key, text(value, fieldPath + "." + key));
        }
        return Map.copyOf(result);
    }

    private static List<String> orderedStrings(List<String> values, String fieldPath) {
        if (values == null) {
            throw InputKeyException.invalid(fieldPath, "不能为空");
        }
        List<String> result = new ArrayList<>(values.size());
        for (int index = 0; index < values.size(); index++) {
            result.add(text(values.get(index), fieldPath + "[" + index + "]"));
        }
        return List.copyOf(result);
    }

    private static String logicalPath(String value, String fieldPath) {
        String path = text(value, fieldPath);
        if (path.startsWith("/") || path.startsWith("\\") || path.contains("\\")
                || path.contains("//") || path.regionMatches(true, 0, "file:", 0, 5)
                || (PathSyntax.hasDriveAbsolutePrefix(path) && !PathSyntax.hasLineTerminator(path))) {
            throw InputKeyException.invalid(fieldPath, "必须是规范相对路径");
        }
        // 按段从左到右保留首个失败及其诊断。
        for (int start = 0; start <= path.length();) {
            int slash = path.indexOf('/', start);
            int end = slash < 0 ? path.length() : slash;
            if (PathSyntax.isEmptyOrDotSegment(path, start, end)) {
                throw InputKeyException.invalid(fieldPath, "不得包含空段、. 或 ..");
            }
            for (int index = start; index < end; index++) {
                if (Character.isISOControl(path.charAt(index))) {
                    throw InputKeyException.invalid(fieldPath, "不得包含控制字符");
                }
            }
            start = end + 1;
        }
        return path;
    }

    private static String digest(String value, String fieldPath) {
        String digest = text(value, fieldPath);
        if (!SHA256.matcher(digest).matches()) {
            throw InputKeyException.invalid(fieldPath, "必须是 64 位小写 SHA-256");
        }
        return digest;
    }

    private static String text(String value, String fieldPath) {
        if (value == null || value.isBlank()) {
            throw InputKeyException.invalid(fieldPath, "不能为空或全为空白");
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isHighSurrogate(character)) {
                if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(index + 1))) {
                    throw InputKeyException.invalid(fieldPath, "不得包含孤立代理项");
                }
                index++;
            } else if (Character.isLowSurrogate(character)) {
                throw InputKeyException.invalid(fieldPath, "不得包含孤立代理项");
            }
        }
        return value;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行时必须提供 SHA-256", exception);
        }
    }

    private record Projection(String kind, Map<String, Object> fields) {
    }

    private record OverlayRow(String logicalPath, String fileType, String contentSha256, String strategy) {
    }
}
