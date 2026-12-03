package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.MappingLockException;
import cn.allinmc.loom.model.VersionDatabaseErrorCode;
import cn.allinmc.loom.model.VersionDatabaseException;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 校验方言和引用边界后，将同一棵 Schema 树交给原数据库加载器，避免预检后重新打开文件。 */
final class MappingLockDatabase {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private MappingLockDatabase() {
    }

    static VersionDatabaseSnapshot load(Path database, Path digest, Path schema, MappingFixtureCatalog catalog) {
        try {
            JsonNode node = JSON.readTree(Files.readString(schema));
            if (node == null || !node.isObject()) {
                throw invalid("", "目标记录 Schema 必须是对象");
            }
            checkReferences(node, "");
            return VersionDatabaseLoader.forLocalSchema(node).load(database, digest);
        } catch (VersionDatabaseException e) {
            // 快照级错误没有已验证的记录身份，不能将某条目录记录伪称为失败记录。
            String context = e.fieldPath().startsWith("/records/") ? "" : "目录表 recordId=" + catalog.recordIds() + "：";
            throw new MappingLockException(e.errorCode().value(), e.fieldPath(), context + e.getMessage(), e);
        } catch (IOException e) {
            throw new MappingLockException(VersionDatabaseErrorCode.IO_FAILURE.value(), schema.toString(),
                    "目录表 recordId=" + catalog.recordIds() + "：无法读取目标记录 Schema", e);
        } catch (MappingLockException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new MappingLockException(VersionDatabaseErrorCode.SCHEMA_INVALID.value(), schema.toString(),
                    "目录表 recordId=" + catalog.recordIds() + "：目标记录 Schema 无效", e);
        }
    }

    private static void checkReferences(JsonNode node, String path) {
        if (node.isObject()) {
            node.fields().forEachRemaining(field -> {
                String key = field.getKey();
                JsonNode child = field.getValue();
                String location = path + "/" + key;
                switch (key) {
                    case "$schema" -> {
                        if (!"https://json-schema.org/draft/2020-12/schema".equals(child.textValue())) {
                            throw invalid(location, "只允许内建 2020-12 方言");
                        }
                    }
                    case "$ref", "$dynamicRef", "$recursiveRef" -> {
                        if (!child.isTextual() || !child.textValue().startsWith("#")) {
                            throw invalid(location, "只允许同一文档的片段引用");
                        }
                    }
                    case "$vocabulary" -> throw invalid(location, "不允许自定义词汇表");
                    default -> checkReferences(child, location);
                }
            });
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                checkReferences(node.get(i), path + "/" + i);
            }
        }
    }

    private static MappingLockException invalid(String path, String message) {
        return new MappingLockException("AICL-LOCK-INPUT", "loom.database.schema" + path, message);
    }
}
