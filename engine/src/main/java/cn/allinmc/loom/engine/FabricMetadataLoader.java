package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.Artifact;
import cn.allinmc.loom.model.FabricMetaMetadata;
import cn.allinmc.loom.model.FabricTarget;
import cn.allinmc.loom.model.LauncherMetadata;
import cn.allinmc.loom.model.OfficialMetadata;
import cn.allinmc.loom.model.Provenance;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 严格解析离线官方和 Fabric Meta fixture，不执行网络或文件访问。 */
public final class FabricMetadataLoader {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OFFICIAL_CODE = "AICL-FABRIC-METADATA";
    private static final String META_CODE = "AICL-FABRIC-META";

    public OfficialMetadata loadOfficial(String expectedVersion, InputStream input) {
        required(expectedVersion, "expectedVersion", OFFICIAL_CODE);
        JsonNode root = read(input, OFFICIAL_CODE);
        rejectUnknown(root, Set.of("id", "type", "releaseTime", "javaVersion", "downloads", "provenance"), OFFICIAL_CODE);
        String version = text(root, "id", "/id", OFFICIAL_CODE);
        if (!expectedVersion.equals(version) || "latest".equals(version)) {
            throw invalid(OFFICIAL_CODE, "/id", "官方版本标识与请求不匹配");
        }
        String type = text(root, "type", "/type", OFFICIAL_CODE);
        if (!"release".equals(type)) {
            throw invalid(OFFICIAL_CODE, "/type", "官方版本不是 release");
        }
        String releaseTime = releaseTime(root, OFFICIAL_CODE);
        JsonNode java = object(root, "javaVersion", "/javaVersion", OFFICIAL_CODE);
        int javaMajor = integer(java, "majorVersion", "/javaVersion/majorVersion", OFFICIAL_CODE);
        JsonNode downloads = object(root, "downloads", "/downloads", OFFICIAL_CODE);
        Artifact client = officialArtifact(downloads, "client", expectedVersion, OFFICIAL_CODE);
        Artifact server = officialArtifact(downloads, "server", expectedVersion, OFFICIAL_CODE);
        Provenance provenance = provenance(object(root, "provenance", "/provenance", OFFICIAL_CODE),
                OFFICIAL_CODE, "fixture-official-v1");
        return new OfficialMetadata(version, type, releaseTime, javaMajor, client, server, provenance);
    }

    public FabricMetaMetadata loadFabricMeta(FabricTarget target, InputStream input) {
        if (target == null) {
            throw invalid(META_CODE, "/target", "Fabric 目标不能为空");
        }
        JsonNode root = read(input, META_CODE);
        rejectUnknown(root, Set.of("game", "loader", "intermediary", "launcher", "provenance"), META_CODE);
        String game = text(root, "game", "/game", META_CODE);
        if (!target.minecraftVersion().equals(game) || "latest".equals(game)) {
            throw invalid(META_CODE, "/game", "Fabric Meta Minecraft 版本与请求不匹配");
        }
        JsonNode loaderNode = object(root, "loader", "/loader", META_CODE);
        rejectUnknown(loaderNode, Set.of("version", "stable", "maven"), META_CODE);
        String loaderVersion = text(loaderNode, "version", "/loader/version", META_CODE);
        if (!target.loaderVersion().equals(loaderVersion)) {
            throw invalid(META_CODE, "/loader/version", "Fabric Loader 版本与请求不匹配");
        }
        if (!bool(loaderNode, "stable", "/loader/stable", META_CODE)) {
            throw invalid(META_CODE, "/loader/stable", "Fabric Loader 必须是 stable");
        }
        String loaderCoordinate = text(loaderNode, "maven", "/loader/maven", META_CODE);
        if (!loaderCoordinate.equals("net.fabricmc:fabric-loader:" + target.loaderVersion())) {
            throw invalid(META_CODE, "/loader/maven", "Fabric Loader 坐标与请求不匹配");
        }
        JsonNode intermediaryNode = object(root, "intermediary", "/intermediary", META_CODE);
        rejectUnknown(intermediaryNode, Set.of("version", "stable", "maven"), META_CODE);
        String intermediaryVersion = text(intermediaryNode, "version", "/intermediary/version", META_CODE);
        String intermediaryCoordinate = text(intermediaryNode, "maven", "/intermediary/maven", META_CODE);
        if (!target.minecraftVersion().equals(intermediaryVersion)
                || intermediaryCoordinate.equals("net.fabricmc:intermediary:placeholder")
                || intermediaryCoordinate.contains("placeholder")
                || !intermediaryCoordinate.equals("net.fabricmc:intermediary:" + target.minecraftVersion())) {
            throw invalid(META_CODE, "/intermediary", "Intermediary 版本或坐标不可验证");
        }
        if (!bool(intermediaryNode, "stable", "/intermediary/stable", META_CODE)) {
            throw invalid(META_CODE, "/intermediary/stable", "Intermediary 必须是 stable");
        }
        JsonNode launcherNode = object(root, "launcher", "/launcher", META_CODE);
        rejectUnknown(launcherNode, Set.of("clientMainClass", "serverMainClass", "javaMajor", "platform", "libraries"), META_CODE);
        List<Artifact> libraries = libraries(launcherNode, loaderCoordinate, intermediaryCoordinate, META_CODE);
        LauncherMetadata launcher = new LauncherMetadata(
                text(launcherNode, "clientMainClass", "/launcher/clientMainClass", META_CODE),
                text(launcherNode, "serverMainClass", "/launcher/serverMainClass", META_CODE),
                integer(launcherNode, "javaMajor", "/launcher/javaMajor", META_CODE),
                text(launcherNode, "platform", "/launcher/platform", META_CODE), libraries);
        Provenance provenance = provenance(object(root, "provenance", "/provenance", META_CODE),
                META_CODE, "fixture-fabric-meta-v1");
        Artifact loader = boundLibrary(libraries, loaderCoordinate, "/launcher/libraries", META_CODE);
        Artifact intermediary = boundLibrary(libraries, intermediaryCoordinate, "/launcher/libraries", META_CODE);
        return new FabricMetaMetadata(game, loaderVersion, "stable", loader, intermediary, launcher, provenance);
    }

    private static Artifact officialArtifact(JsonNode downloads, String name, String version, String code) {
        JsonNode node = object(downloads, name, "/downloads/" + name, code);
        rejectUnknown(node, Set.of("url", "size", "sha1"), code);
        String url = url(node, "/downloads/" + name + "/url", code);
        long size = longValue(node, "size", "/downloads/" + name + "/size", code);
        String sha1 = sha1(node, "/downloads/" + name + "/sha1", code);
        return new Artifact("com.mojang:minecraft:" + version + ":" + name, size, sha1, null, url);
    }

    private static List<Artifact> libraries(
            JsonNode launcher, String loaderCoordinate, String intermediaryCoordinate, String code) {
        JsonNode node = launcher.get("libraries");
        if (node == null || !node.isArray()) {
            throw invalid(code, "/launcher/libraries", "libraries 必须是数组");
        }
        List<Artifact> values = new ArrayList<>();
        for (int index = 0; index < node.size(); index++) {
            JsonNode library = node.get(index);
            String path = "/launcher/libraries/" + index;
            requireObject(library, path, code);
            rejectUnknown(library, Set.of("maven", "url", "size", "sha1"), code);
            String coordinate = text(library, "maven", path + "/maven", code);
            String url = url(library, path + "/url", code);
            long size = longValue(library, "size", path + "/size", code);
            String sha1 = sha1(library, path + "/sha1", code);
            String channel = coordinate.equals(loaderCoordinate) || coordinate.equals(intermediaryCoordinate)
                    ? "stable"
                    : null;
            values.add(new Artifact(coordinate, size, sha1, channel, url));
        }
        return values;
    }

    private static Artifact boundLibrary(List<Artifact> libraries, String coordinate, String path, String code) {
        List<Artifact> matches = libraries.stream()
                .filter(value -> value.coordinate().equals(coordinate))
                .toList();
        if (matches.size() != 1) {
            throw invalid(code, path, "launcher libraries 缺少唯一绑定的 " + coordinate);
        }
        return matches.get(0);
    }

    private static Provenance provenance(JsonNode node, String code, String defaultParser) {
        rejectUnknown(node, Set.of("sourceUri", "declaredSha1", "declaredSha256", "parserVersion"), code);
        String source = url(node, "/provenance/sourceUri", code);
        boolean hasSha1 = node.has("declaredSha1");
        boolean hasSha256 = node.has("declaredSha256");
        if (!hasSha1 && !hasSha256) {
            throw invalid(code, "/provenance", "必须声明 declaredSha1 或 declaredSha256");
        }
        if (hasSha1) {
            digest(node, "declaredSha1", 40, "/provenance/declaredSha1", code);
        }
        if (hasSha256) {
            digest(node, "declaredSha256", 64, "/provenance/declaredSha256", code);
        }
        String digest = hasSha1
                ? digest(node, "declaredSha1", 40, "/provenance/declaredSha1", code)
                : digest(node, "declaredSha256", 64, "/provenance/declaredSha256", code);
        String parser = node.has("parserVersion")
                ? text(node, "parserVersion", "/provenance/parserVersion", code)
                : defaultParser;
        return new Provenance(source, digest, parser);
    }

    private static JsonNode read(InputStream input, String code) {
        if (input == null) {
            throw invalid(code, "/input", "fixture 输入流不能为空");
        }
        try {
            return MAPPER.readTree(input.readAllBytes());
        } catch (IOException | RuntimeException exception) {
            throw invalid(code, "/input", "fixture JSON 无法解析");
        }
    }

    private static void rejectUnknown(JsonNode node, Set<String> allowed, String code) {
        requireObject(node, "/", code);
        Iterator<String> fields = node.fieldNames();
        while (fields.hasNext()) {
            if (!allowed.contains(fields.next())) {
                throw invalid(code, "/", "fixture 包含未知字段");
            }
        }
    }

    private static JsonNode object(JsonNode parent, String field, String path, String code) {
        JsonNode node = parent.get(field);
        requireObject(node, path, code);
        return node;
    }

    private static void requireObject(JsonNode node, String path, String code) {
        if (node == null || !node.isObject()) {
            throw invalid(code, path, "字段必须是对象");
        }
    }

    private static String text(JsonNode node, String field, String path, String code) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw invalid(code, path, "字段必须是非空字符串");
        }
        return value.textValue();
    }

    private static int integer(JsonNode node, String field, String path, String code) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber()) {
            throw invalid(code, path, "字段必须是整数");
        }
        return value.intValue();
    }

    private static long longValue(JsonNode node, String field, String path, String code) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || value.longValue() < 0) {
            throw invalid(code, path, "字段必须是非负整数");
        }
        return value.longValue();
    }

    private static boolean bool(JsonNode node, String field, String path, String code) {
        JsonNode value = node.get(field);
        if (value == null || !value.isBoolean()) {
            throw invalid(code, path, "字段必须是布尔值");
        }
        return value.booleanValue();
    }

    private static String sha1(JsonNode node, String path, String code) {
        return digest(node, "sha1", 40, path, code);
    }

    private static String digest(JsonNode node, String field, int length, String path, String code) {
        String value = text(node, field, path, code).toLowerCase(Locale.ROOT);
        if (!value.matches("[0-9a-f]{" + length + "}")) {
            throw invalid(code, path, field + " 必须是 " + length + " 位十六进制摘要");
        }
        return value;
    }

    private static String releaseTime(JsonNode root, String code) {
        String value = text(root, "releaseTime", "/releaseTime", code);
        try {
            OffsetDateTime.parse(value);
        } catch (DateTimeParseException exception) {
            throw invalid(code, "/releaseTime", "releaseTime 必须是 ISO_OFFSET_DATE_TIME");
        }
        return value;
    }

    private static String url(JsonNode node, String path, String code) {
        String value = text(node, path.substring(path.lastIndexOf('/') + 1), path, code);
        try {
            URI uri = new URI(value);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null
                    || uri.getHost().isBlank()) {
                throw invalid(code, path, "URL 必须是带主机的 HTTP(S) 地址");
            }
        } catch (URISyntaxException exception) {
            throw invalid(code, path, "URL 格式非法");
        }
        return value;
    }

    private static String required(String value, String field, String code) {
        if (value == null || value.isBlank()) {
            throw invalid(code, "/" + field, "字段不能为空");
        }
        return value;
    }

    private static IllegalArgumentException invalid(String code, String path, String message) {
        return new IllegalArgumentException(code + " " + path + "：" + message);
    }
}
