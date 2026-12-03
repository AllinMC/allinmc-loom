package cn.allinmc.loom.engine;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 正式映射锁 v2 的严格解析和同目录原子发布。 */
public final class FabricMappingLockCodec {
    private static final String SCHEMA_RESOURCE = "/fabric-mapping-lock.schema.json";
    private static final int MAX_LOCK_BYTES = 16 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private FabricMappingLockCodec() {
    }

    public static FabricMappingLock read(Path path) {
        if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw FabricMappingLock.invalid("/lock", "正式映射锁必须是普通文件");
        }
        byte[] bytes;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(MAX_LOCK_BYTES + 1);
        } catch (IOException exception) {
            throw FabricMappingLock.invalid("/lock", "无法读取正式映射锁");
        }
        if (bytes.length > MAX_LOCK_BYTES) {
            throw FabricMappingLock.invalid("/lock", "正式映射锁超过大小上限");
        }
        JsonNode root = strictJson(bytes, "/lock");
        validate(root);
        return new FabricMappingLock(root.get("archiveLength").longValue(),
                root.get("archiveSha256").textValue(), root.get("mappingSha256").textValue());
    }

    public static void write(Path path, FabricMappingLock lock) {
        if (path == null || lock == null) {
            throw FabricMappingLock.invalid("/lock", "正式映射锁及写入路径不能为空");
        }
        byte[] bytes = encode(lock);
        Path destination = path.toAbsolutePath().normalize();
        Path parent = destination.getParent();
        if (parent == null || (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS))) {
            throw FabricMappingLock.invalid("/lock", "正式映射锁目标必须是普通文件");
        }
        Path pending = null;
        try {
            createLockDirectory(parent);
            pending = Files.createTempFile(parent, ".fabric-mapping-lock-", ".pending");
            Files.write(pending, bytes);
            Files.move(pending, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException exception) {
            throw FabricMappingLock.invalid("/lock", "无法原子发布正式映射锁");
        } finally {
            if (pending != null) {
                try {
                    Files.deleteIfExists(pending);
                } catch (IOException ignored) {
                    // 清理失败不覆盖原始发布结果。
                }
            }
        }
    }

    private static void createLockDirectory(Path parent) throws IOException {
        Path directory = parent.getRoot();
        for (Path segment : parent) {
            directory = directory.resolve(segment);
            if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    Files.createDirectory(directory);
                } catch (java.nio.file.FileAlreadyExistsException ignored) {
                    // 并发创建后仍按不跟随符号链接的规则复检目录。
                }
            }
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                throw FabricMappingLock.invalid("/lock", "正式映射锁的父路径不能经过符号链接或非目录");
            }
        }
    }

    static JsonNode strictJson(byte[] bytes, String field) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return JSON.readTree(text);
        } catch (IOException exception) {
            throw FabricMappingLock.invalid(field, "映射数据必须是无重复键或尾随内容的 UTF-8 JSON");
        }
    }

    private static byte[] encode(FabricMappingLock lock) {
        var root = JSON.createObjectNode();
        root.put("schemaVersion", FabricMappingLock.SCHEMA_VERSION);
        root.put("minecraftVersion", FabricMappingLock.MINECRAFT_VERSION);
        root.put("loaderVersion", FabricMappingLock.LOADER_VERSION);
        root.put("coordinate", lock.coordinate());
        root.put("metaUri", FabricMappingLock.META_URI.toString());
        root.put("archiveUri", lock.archiveUri().toString());
        root.put("sidecarUri", lock.sidecarUri().toString());
        root.put("archiveLength", lock.archiveLength());
        root.put("archiveSha256", lock.archiveSha256());
        root.put("archiveEntry", FabricMappingLock.ARCHIVE_ENTRY);
        root.put("mappingSha256", lock.mappingSha256());
        root.put("format", FabricMappingLock.FORMAT);
        root.put("sourceNamespace", FabricMappingLock.SOURCE_NAMESPACE);
        root.put("targetNamespace", FabricMappingLock.TARGET_NAMESPACE);
        var route = root.putArray("transformationPath");
        FabricMappingLock.TRANSFORMATION_PATH.forEach(route::add);
        validate(root);
        try {
            String text = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root).replace("\r\n", "\n");
            return (text + "\n").getBytes(StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw FabricMappingLock.invalid("/lock", "正式映射锁无法序列化");
        }
    }

    private static void validate(JsonNode root) {
        JsonSchema schema = SchemaHolder.SCHEMA;
        if (schema == null) {
            throw FabricMappingLock.invalid("/lock", "包内正式映射锁 v2 Schema 缺失或无法加载");
        }
        if (root == null || !root.path("schemaVersion").isInt() || !root.path("archiveLength").isIntegralNumber()
                || !schema.validate(root).isEmpty()) {
            throw FabricMappingLock.invalid("/lock", "正式映射锁不符合精确目标、来源、摘要或命名空间约束");
        }
    }

    private static final class SchemaHolder {
        private static final JsonSchema SCHEMA = load();

        private static JsonSchema load() {
            try (var stream = FabricMappingLockCodec.class.getResourceAsStream(SCHEMA_RESOURCE)) {
                return stream == null ? null : JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
                        .getSchema(JSON.readTree(stream));
            } catch (IOException | RuntimeException exception) {
                return null;
            }
        }
    }
}
