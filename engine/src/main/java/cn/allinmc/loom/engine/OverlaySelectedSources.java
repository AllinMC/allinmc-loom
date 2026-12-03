package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.overlay.OverlayPathRules;
import cn.allinmc.loom.model.OverlayCandidate;
import cn.allinmc.loom.model.SourceRoot;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 物化并复核与规范清单绑定的源文件视图。 */
public final class OverlaySelectedSources {
    private static final int MAX_MANIFEST = 32 * 1024 * 1024;
    private static final int MAX_FILE = 64 * 1024 * 1024;
    private static final int MAX_ENTRIES = 100_000;
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final Set<String> ROOT_FIELDS = Set.of("resolverVersion", "targetId", "minecraftVersion",
            "versionFamily", "loader", "layerOrder", "resourceStrategies", "selected", "shadowed", "contentSha256");
    private static final Set<String> ENTRY_FIELDS = Set.of("logicalPath", "layer", "rootIdentity", "sha256", "fileType", "fqcn");

    private OverlaySelectedSources() {
    }

    /** 将一次解析的候选拷贝到专属输出，任何失败均删除本次输出。 */
    public static void materialize(SourceOverlayResolver.Selection selection, Path selectedDir, Path manifestFile)
            throws IOException {
        Path directory = selectedDir.toAbsolutePath().normalize();
        Path manifest = manifestFile.toAbsolutePath().normalize();
        if (manifest.startsWith(directory) || directory.startsWith(manifest)) {
            throw new IOException("清单与选中目录不能重叠");
        }
        clear(directory, manifest);
        try {
            Files.createDirectories(directory);
            if (selection.candidates().size() > MAX_ENTRIES) {
                throw new IOException("选中文件数量超过上限");
            }
            for (OverlayCandidate candidate : selection.candidates()) {
                String logical = OverlayPathRules.validPath(candidate.logicalPath(), true);
                SourceRoot root = null;
                for (SourceRoot item : selection.roots()) {
                    if (item.layer() == candidate.layer() && item.identity().equals(candidate.rootIdentity())) {
                        if (root != null) {
                            throw new IOException("源根身份不唯一");
                        }
                        root = item;
                    }
                }
                if (root == null || Files.isSymbolicLink(root.path())) {
                    throw new IOException("找不到可信声明源根");
                }
                Path rootPath = root.path().toAbsolutePath().normalize();
                Path source = candidate.file().toAbsolutePath().normalize();
                if (!source.equals(rootPath.resolve(logical).normalize())
                        || !source.toRealPath().startsWith(rootPath.toRealPath())
                        || !Files.isRegularFile(source)) {
                    throw new IOException("源文件不属于声明源根");
                }
                byte[] bytes = boundedRead(source, MAX_FILE);
                if (!ChecksumVerifier.sha256(bytes).equals(candidate.sha256())) {
                    throw new IOException("源文件在解析后发生变化");
                }
                Path destination = directory.resolve(logical);
                Files.createDirectories(destination.getParent());
                Files.write(destination, bytes, java.nio.file.StandardOpenOption.CREATE_NEW);
            }
            OverlayManifestSerializer.write(manifest, selection.manifest());
            verify(directory, manifest);
        } catch (IOException | RuntimeException exception) {
            try {
                deleteTree(directory);
                Files.deleteIfExists(manifest);
            } catch (IOException cleanup) {
                exception.addSuppressed(cleanup);
            }
            throw exception;
        }
    }

    /** 清理本任务专属的选中目录和清单。 */
    public static void clear(Path selectedDir, Path manifestFile) throws IOException {
        Path directory = selectedDir.toAbsolutePath().normalize();
        Path manifest = manifestFile.toAbsolutePath().normalize();
        if (manifest.startsWith(directory) || directory.startsWith(manifest)) {
            throw new IOException("AICL-OVERLAY-OUTPUT: 清单与选中目录不能重叠");
        }
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    && Files.notExists(manifest, LinkOption.NOFOLLOW_LINKS)) {
                // Gradle 会提前创建空输出目录。只用非递归删除，绝不清理没有可核验清单的内容。
                Files.delete(directory);
                return;
            }
            verify(directory, manifest);
            deleteTree(directory);
        } else if (Files.exists(manifest, LinkOption.NOFOLLOW_LINKS)) {
            manifestDigest(manifest);
        }
        Files.deleteIfExists(manifest);
    }

    /** 校验清单及目录的完整性并返回可信文件列表。 */
    public static VerifiedSelection verify(Path selectedDir, Path manifestFile) throws IOException {
        try {
            return verifySelection(selectedDir, manifestFile);
        } catch (IOException | RuntimeException exception) {
            throw new IOException("AICL-OVERLAY-VERIFY: 选中视图校验失败", exception);
        }
    }

    private static VerifiedSelection verifySelection(Path selectedDir, Path manifestFile) throws IOException {
        Parsed parsed = parse(manifestFile);
        Path directory = selectedDir.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("选中目录不存在或不是普通目录");
        }
        Map<String, Entry> remaining = new HashMap<>(parsed.entries());
        Set<String> expectedDirectories = new HashSet<>();
        for (String logical : remaining.keySet()) {
            OverlayPathRules.collectParents(logical, expectedDirectories);
        }
        List<Path> javaFiles = new ArrayList<>();
        List<Resource> resources = new ArrayList<>();
        try (var paths = Files.walk(directory)) {
            var iterator = paths.iterator();
            int count = 0;
            while (iterator.hasNext()) {
                Path file = iterator.next();
                if (file.equals(directory)) {
                    continue;
                }
                if (++count > MAX_ENTRIES * 16) {
                    throw new IOException("选中目录项目数量超过上限");
                }
                String logical = directory.relativize(file).toString().replace('\\', '/');
                if (Files.isSymbolicLink(file)) {
                    throw new IOException("选中目录不得包含符号链接");
                }
                if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
                    if (!expectedDirectories.remove(logical)) {
                        throw new IOException("选中目录包含多余目录");
                    }
                    continue;
                }
                Entry entry = remaining.remove(logical);
                if (entry == null || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        || !ChecksumVerifier.sha256(boundedRead(file, MAX_FILE)).equals(entry.sha256())) {
                    throw new IOException("选中文件缺失、多余或摘要不匹配");
                }
                if (entry.java()) {
                    javaFiles.add(file);
                } else {
                    resources.add(new Resource(logical, file));
                }
            }
        }
        if (!remaining.isEmpty() || !expectedDirectories.isEmpty()) {
            throw new IOException("选中目录缺少清单项目");
        }
        javaFiles.sort(Path::compareTo);
        resources.sort(java.util.Comparator.comparing(Resource::logicalPath));
        return new VerifiedSelection(parsed.digest(), javaFiles, resources);
    }

    /** 复核清单规范正文后返回其摘要。 */
    public static String manifestDigest(Path manifestFile) throws IOException {
        try {
            return parse(manifestFile).digest();
        } catch (IOException | RuntimeException exception) {
            throw new IOException("AICL-OVERLAY-MANIFEST: 清单校验失败", exception);
        }
    }

    private static Parsed parse(Path manifestFile) throws IOException {
        byte[] bytes = boundedRead(manifestFile, MAX_MANIFEST);
        JsonNode root;
        try (JsonParser parser = MAPPER.getFactory().createParser(bytes)) {
            root = MAPPER.readTree(parser);
            if (root == null || parser.nextToken() != null) {
                throw new IOException("清单 JSON 为空或包含尾随内容");
            }
        }
        fields(root, ROOT_FIELDS, ROOT_FIELDS);
        for (String field : List.of("resolverVersion", "targetId", "minecraftVersion", "versionFamily", "loader", "contentSha256")) {
            text(root, field);
        }
        if (!root.get("layerOrder").isArray() || root.get("layerOrder").size() != 4) {
            throw new IOException("层顺序非法");
        }
        List<String> layers = List.of("target", "loader", "version-family", "shared");
        for (int i = 0; i < layers.size(); i++) {
            if (!root.get("layerOrder").get(i).isTextual() || !layers.get(i).equals(root.get("layerOrder").get(i).textValue())) {
                throw new IOException("层顺序非法");
            }
        }
        JsonNode strategies = root.get("resourceStrategies");
        if (!strategies.isObject() || strategies.size() > 128) {
            throw new IOException("资源策略非法");
        }
        var values = strategies.elements();
        while (values.hasNext()) {
            if (!values.next().isTextual()) {
                throw new IOException("资源策略非法");
            }
        }
        Map<String, Entry> selected = new HashMap<>();
        Set<List<String>> seen = new HashSet<>();
        for (String group : List.of("selected", "shadowed")) {
            JsonNode entries = root.get(group);
            if (!entries.isArray() || entries.size() > MAX_ENTRIES) {
                throw new IOException("清单条目数量非法");
            }
            for (JsonNode node : entries) {
                fields(node, ENTRY_FIELDS, Set.of("logicalPath", "layer", "rootIdentity", "sha256", "fileType"));
                String logical = OverlayPathRules.validPath(text(node, "logicalPath"), group.equals("selected"));
                String sha = text(node, "sha256");
                String type = text(node, "fileType");
                if (!sha.matches("[0-9a-f]{64}") || !layers.contains(text(node, "layer"))
                        || text(node, "rootIdentity").isEmpty()
                        || !(type.equals("java") || type.equals("resource"))
                        || type.equals("java") != logical.endsWith(".java")
                        || (node.has("fqcn") && !node.get("fqcn").isTextual())) {
                    throw new IOException("清单条目非法");
                }
                if (!seen.add(List.of(logical, text(node, "layer"), text(node, "rootIdentity")))) {
                    throw new IOException("清单包含重复候选");
                }
                if (group.equals("selected") && selected.putIfAbsent(logical, new Entry(sha, type.equals("java"))) != null) {
                    throw new IOException("清单包含重复选中路径");
                }
            }
        }
        String digest = text(root, "contentSha256");
        if (!digest.matches("[0-9a-f]{64}")) {
            throw new IOException("清单摘要格式非法");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> body = MAPPER.convertValue(root, Map.class);
        body.remove("contentSha256");
        if (!ChecksumVerifier.sha256(MAPPER.writeValueAsBytes(body)).equals(digest)) {
            throw new IOException("清单规范摘要不匹配");
        }
        return new Parsed(digest, selected);
    }

    private static void fields(JsonNode object, Set<String> allowed, Set<String> required) throws IOException {
        if (!object.isObject()) {
            throw new IOException("清单对象格式非法");
        }
        var names = object.fieldNames();
        while (names.hasNext()) {
            if (!allowed.contains(names.next())) {
                throw new IOException("清单包含未知字段");
            }
        }
        for (String field : required) {
            if (!object.has(field)) {
                throw new IOException("清单缺少字段");
            }
        }
    }

    private static String text(JsonNode object, String field) throws IOException {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual() || value.textValue().length() > 4096) {
            throw new IOException("清单文本字段非法");
        }
        return value.textValue();
    }

    private static byte[] boundedRead(Path path, int maximum) throws IOException {
        try (InputStream input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes(maximum + 1);
            if (bytes.length > maximum) {
                throw new IOException("文件超过大小上限");
            }
            return bytes;
        }
    }

    private static void deleteTree(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    /** 已校验目录中的资源。 */
    public record Resource(String logicalPath, Path file) {
    }

    /** 已校验清单及其源文件和资源列表。 */
    public record VerifiedSelection(String contentSha256, List<Path> javaFiles, List<Resource> resources) {
        public VerifiedSelection {
            javaFiles = List.copyOf(javaFiles);
            resources = List.copyOf(resources);
        }
    }

    private record Entry(String sha256, boolean java) {
    }

    private record Parsed(String digest, Map<String, Entry> entries) {
    }
}
