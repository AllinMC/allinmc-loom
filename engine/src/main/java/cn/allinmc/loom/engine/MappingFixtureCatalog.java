package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.mapping.FixtureCatalogEntries;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingException;
import cn.allinmc.loom.model.MappingLockException;
import cn.allinmc.loom.model.MappingRequest;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.ProvenanceRecord;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

/** 只读取声明的本地目录表；地址仅作为来源标识，不能用于读取内容。 */
final class MappingFixtureCatalog {
    private static final String FIELD = FixtureCatalogEntries.FIELD;

    private interface Shape {
        void check(JsonNode node, String path);
    }

    private static final Shape TEXT = (node, path) -> {
        if (!node.isTextual()) {
            throw input(path, "必须是字符串");
        }
    };
    private static final Shape INT = (node, path) -> {
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw input(path, "必须是有效的 32 位整数");
        }
    };
    private static final Shape STRINGS = array(TEXT);
    private static final Shape SELECTION = object(Map.of("providerId", TEXT, "mappingVersion", TEXT,
            "sourceNamespace", TEXT, "targetNamespace", TEXT, "contentSha256", TEXT));
    private static final Shape PROOF = object(Map.of("sourceName", TEXT, "sourceUri", TEXT, "upstreamRevision", TEXT,
            "contentSha256", TEXT, "parserVersion", TEXT, "schemaVersion", INT, "evidence", STRINGS));
    private static final Shape STEP = object(Map.of("stepId", TEXT, "fromNamespace", TEXT, "toNamespace", TEXT,
            "toolId", TEXT, "toolVersion", TEXT));
    private static final Shape CANDIDATE = object(Map.of("selection", SELECTION, "sourceUri", TEXT, "provenance", PROOF,
            "capabilities", STRINGS, "transformationPath", array(STEP), "declaredPriority", INT, "contentBase64", TEXT));
    private static final Shape TARGET = object(Map.of("recordId", TEXT, "sourceNamespace", TEXT, "targetNamespace", TEXT,
            "allowedProviderIds", STRINGS, "requiredCapabilities", STRINGS, "candidates", array(CANDIDATE)));
    private static final Shape ROOT = object(Map.of("schemaVersion", INT, "targets", array(TARGET)));
    private final FixtureCatalogEntries entries;

    private MappingFixtureCatalog(FixtureCatalogEntries entries) {
        this.entries = entries;
    }

    static MappingFixtureCatalog read(Path path) {
        return new MappingFixtureCatalog(FixtureCatalogEntries.read(path, MappingFixtureCatalog::validate));
    }

    private static void validate(JsonNode root) {
        ROOT.check(root, FIELD);
        if (root.get("schemaVersion").intValue() != 1) {
            throw input(FIELD + ".schemaVersion", "仅支持 v1 目录表");
        }
    }

    List<String> recordIds() {
        return entries.recordIds();
    }

    JsonNode target(String recordId) {
        return entries.target(recordId);
    }

    static MappingCandidate resolve(JsonNode entry, LoomTarget target, MappingSelection locked) {
        String recordId = text(entry, "recordId");
        try {
            var request = new MappingRequest(target, text(entry, "sourceNamespace"), text(entry, "targetNamespace"),
                    strings(entry, "allowedProviderIds"), locked, strings(entry, "requiredCapabilities"), Map.of());
            var candidates = new ArrayList<MappingCandidate>();
            // 值相等的两个声明也可能附带不同实际内容；不能以声明摘要或值对象等价关系索引字节。
            var contents = new IdentityHashMap<MappingCandidate, String>();
            for (JsonNode item : entry.get("candidates")) {
                var candidate = candidate(item);
                candidates.add(candidate);
                contents.put(candidate, text(item, "contentBase64"));
            }
            return new MappingResolver().resolve(request, candidates, candidate -> {
                try {
                    return Base64.getDecoder().decode(contents.get(candidate));
                } catch (IllegalArgumentException e) {
                    // 不能提供可验证字节；由原解析器拒绝该候选，锁定时不允许回退。
                    return null;
                }
            }).resolution().candidate();
        } catch (MappingException e) {
            throw new MappingLockException(e.errorCode().value(), e.fieldPath(), "记录 " + recordId + "：" + e.getMessage(), e);
        }
    }

    private static MappingCandidate candidate(JsonNode item) {
        JsonNode s = item.get("selection");
        var selection = new MappingSelection(text(s, "providerId"), text(s, "mappingVersion"), text(s, "sourceNamespace"),
                text(s, "targetNamespace"), text(s, "contentSha256"));
        JsonNode p = item.get("provenance");
        // 目录表不记录采集时间；既有模型的该字段不参与来源身份或锁的投影。
        var proof = new ProvenanceRecord(text(p, "sourceName"), text(p, "sourceUri"), "", text(p, "upstreamRevision"),
                text(p, "contentSha256"), text(p, "parserVersion"), p.get("schemaVersion").intValue(), strings(p, "evidence"));
        var steps = new ArrayList<MappingTransformationStep>();
        for (JsonNode step : item.get("transformationPath")) {
            steps.add(new MappingTransformationStep(text(step, "stepId"), text(step, "fromNamespace"),
                    text(step, "toNamespace"), text(step, "toolId"), text(step, "toolVersion")));
        }
        return new MappingCandidate(selection, text(item, "sourceUri"), proof, strings(item, "capabilities"), steps,
                item.get("declaredPriority").intValue());
    }

    private static Shape object(Map<String, Shape> fields) {
        return (node, path) -> {
            if (node == null || !node.isObject()) {
                throw input(path, "必须是对象");
            }
            node.fields().forEachRemaining(field -> {
                var shape = fields.get(field.getKey());
                String child = path + "." + field.getKey();
                if (shape == null) {
                    throw input(child, "未知字段");
                }
                shape.check(field.getValue(), child);
            });
            if (node.size() != fields.size()) {
                String missing = fields.keySet().stream().filter(key -> !node.has(key)).sorted().findFirst().orElseThrow();
                throw input(path + "." + missing, "缺少必填字段");
            }
        };
    }

    private static Shape array(Shape element) {
        return (node, path) -> {
            if (!node.isArray()) {
                throw input(path, "必须是数组");
            }
            for (int i = 0; i < node.size(); i++) {
                element.check(node.get(i), path + "[" + i + "]");
            }
        };
    }

    private static String text(JsonNode node, String field) {
        return node.get(field).textValue();
    }

    private static List<String> strings(JsonNode node, String field) {
        return StreamSupport.stream(node.get(field).spliterator(), false).map(JsonNode::textValue).toList();
    }

    private static MappingLockException input(String path, String message) {
        return new MappingLockException("AICL-LOCK-INPUT", path, message);
    }
}
