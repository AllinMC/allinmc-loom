package cn.allinmc.loom.engine;

import static cn.allinmc.loom.engine.FabricServerFiles.failure;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 只从当前目标固定发布位置读取已提交事实，并复验实际运行字节。 */
final class FabricServerPublication {
    private static final int MAX_RESULT_BYTES = 64 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32).maxStringLength(16_384).build())
            .build()).enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    Mod verify(FabricServerPreparation.Request request, FabricSourceFacts facts, Path inputs) throws IOException {
        Path root = FabricServerFiles.path(request.publicationRoot(), "PUBLICATION", "publicationRoot");
        Path manifest = root.resolve("manifests").resolve(request.invocationId()).resolve(request.targetToken() + ".json");
        var committed = readCommitted(request, manifest);
        var artifact = committed.artifact();
        verifyPublishResult(request.publishResult(), manifest, artifact.sha256());
        if (artifact.size() > FabricServerArchives.MAX_PACKAGE_BYTES) {
            throw failure("PUBLICATION", "artifact", "已提交模组超过大小上限");
        }
        verifiedBytes(request.packageJar(), artifact, "package.jar");
        // relativePath 已经由清单协议验证为当前目标固定私有路径或由摘要派生的共享路径。
        Path artifactFile = root.resolve(artifact.relativePath());
        byte[] published = verifiedBytes(artifactFile, artifact, "artifact");
        return verifyMod(published, artifact, request.targetToken(), facts, inputs);
    }

    private static ArtifactInvocationManifest readCommitted(FabricServerPreparation.Request request, Path manifest) {
        byte[] bytes = FabricServerFiles.read(manifest, MAX_RESULT_BYTES, "PUBLICATION", "manifest");
        ArtifactInvocationManifest committed;
        try {
            committed = ArtifactManifestCodec.read(bytes);
        } catch (ArtifactManifestException exception) {
            throw failure("PUBLICATION", "manifest", "无法解码 FR-09C 最终清单");
        }
        if (committed.status() != ArtifactInvocationManifest.Status.COMMITTED
                || !request.invocationId().equals(committed.invocationId()) || !request.targetToken().equals(committed.targetToken())
                || committed.inputs() == null || !request.targetToken().equals(committed.inputs().targetIdentity())
                || committed.inputs().inputKey() == null || committed.inputs().planSha256() == null) {
            throw failure("PUBLICATION", "manifest", "最终清单未提交当前调用和精确目标的构件");
        }
        return committed;
    }

    private static void verifyPublishResult(Path file, Path manifest, String sha256) {
        byte[] bytes = FabricServerFiles.read(file, MAX_RESULT_BYTES, "PUBLICATION", "publish.json");
        JsonNode result = readJson(bytes, "PUBLICATION", "publish.json");
        if (result.size() != 3 || !"COMMITTED".equals(result.path("status").textValue())
                || !sha256.equals(result.path("artifactSha256").textValue())
                || !manifest.toString().equals(result.path("manifest").textValue())) {
            throw failure("PUBLICATION", "publish.json", "发布结果必须与本次固定清单位置、提交状态及构件摘要一致");
        }
    }

    private static byte[] verifiedBytes(Path file, ArtifactInvocationManifest.Artifact artifact, String field) {
        byte[] bytes = FabricServerFiles.read(file, (int) artifact.size(), "PUBLICATION", field);
        if (bytes.length != artifact.size() || !artifact.sha256().equals(ChecksumVerifier.sha256(bytes))) {
            throw failure("PUBLICATION", field, "实际模组长度或 SHA-256 与同次已提交构件不一致");
        }
        return bytes;
    }

    private static Mod verifyMod(byte[] published, ArtifactInvocationManifest.Artifact artifact,
            String target, FabricSourceFacts facts, Path inputs) throws IOException {
        Map<String, byte[]> metadata;
        FabricPackageResult packageResult;
        try {
            metadata = FabricServerArchives.boundedPackageMetadata(published);
            packageResult = new FabricPackageContract().verifyCandidate(published);
        } catch (IOException | FabricPackageException | IllegalArgumentException exception) {
            throw failure("MOD", "package.jar", "已发布模组不是有界、有效的 Fabric package 归档");
        }
        byte[] modMetadata = metadata.get(FabricServerArchives.MOD_METADATA);
        if (modMetadata == null) {
            throw failure("MOD", "fabric.mod.json", "已发布模组缺少服务端元数据");
        }
        Path staged = inputs.resolve("package-verified-candidate.jar");
        FabricServerFiles.write(staged, published);
        try {
            FabricServerArchives.verifyPackageDirectory(staged, packageResult, metadata);
        } catch (IOException | IllegalArgumentException exception) {
            throw failure("MOD", "package.jar", "已发布模组中央目录与待运行内容不一致");
        } finally {
            Files.delete(staged);
        }
        verifyIdentity(packageResult, target, facts);
        JsonNode mod = readJson(modMetadata, "MOD", "fabric.mod.json");
        String id = mod.path("id").textValue();
        JsonNode environment = mod.get("environment");
        if (!mod.path("schemaVersion").isIntegralNumber() || !mod.path("schemaVersion").canConvertToInt()
                || mod.path("schemaVersion").intValue() != 1 || id == null || !id.matches("[a-z][a-z0-9_-]{1,63}")
                || (environment != null && !"*".equals(environment.textValue()) && !"server".equals(environment.textValue()))) {
            throw failure("MOD", "fabric.mod.json", "已发布归档不含有效的服务端 Fabric 模组标识");
        }
        return new Mod(id, serverEntrypoints(mod), artifact.relativePath(), artifact.sha256(), published);
    }

    private static void verifyIdentity(FabricPackageResult result, String target, FabricSourceFacts facts) {
        var fields = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        String text = result.manifestBytes();
        if (!text.startsWith("Manifest-Version: 1.0\r\n") || !text.endsWith("\r\n\r\n")) {
            throw failure("MOD", "manifest", "已发布模组缺少确定性的包身份");
        }
        for (String line : text.substring(0, text.length() - 4).split("\r\n", -1)) {
            int separator = line.indexOf(": ");
            if (separator <= 0 || fields.putIfAbsent(line.substring(0, separator), line.substring(separator + 2)) != null) {
                throw failure("MOD", "manifest", "已发布模组的包身份字段重复或无效");
            }
        }
        if (!target.equals(fields.get("AllinMC-Target")) || !"intermediary".equals(fields.get("AllinMC-Namespace"))
                || !facts.minecraftVersion().equals(fields.get("AllinMC-Minecraft-Version"))
                || !facts.loaderVersion().equals(fields.get("AllinMC-Fabric-Loader-Version"))
                || !facts.identity().equals(fields.get("AllinMC-Prepared-Sources-Sha256"))
                || !("tiny-v2-sha256:" + facts.mappingSha256()).equals(fields.get("AllinMC-Mapping-Identity"))) {
            throw failure("MOD", "manifest", "已发布模组没有绑定当前来源、映射与 intermediary 包身份");
        }
    }

    private static List<String> serverEntrypoints(JsonNode mod) {
        JsonNode server = mod.path("entrypoints").path("server");
        if (!server.isArray() || server.isEmpty() || server.size() > 32) {
            throw failure("MOD", "fabric.mod.json", "必须声明有界且非空的 Fabric 服务端入口");
        }
        var result = new ArrayList<String>();
        for (JsonNode item : server) {
            String value = item.textValue();
            if (item.isObject() && item.size() == 2) {
                String adapter = item.path("adapter").textValue();
                if (adapter != null && adapter.matches("[A-Za-z0-9_.-]{1,128}")) {
                    value = item.path("value").textValue();
                }
            }
            if (value == null || value.length() > 256 || !value.matches("[A-Za-z_$][A-Za-z0-9_$.]*(?:::[A-Za-z_$][A-Za-z0-9_$]*)?")) {
                throw failure("MOD", "fabric.mod.json", "Fabric 服务端入口类、成员或适配器声明无效");
            }
            result.add(value);
        }
        return List.copyOf(result);
    }

    private static JsonNode readJson(byte[] bytes, String code, String field) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (!text.startsWith("\ufeff")) {
                JsonNode value = JSON.readTree(text);
                if (value != null && value.isObject()) {
                    return value;
                }
            }
        } catch (IOException exception) {
            throw failure(code, field, "无法解码无重复键和尾随数据的 UTF-8 JSON");
        }
        throw failure(code, field, "必须是无 BOM 的 UTF-8 JSON 对象");
    }

    record Mod(String id, List<String> entrypoints, String relativeSource, String sha256, byte[] bytes) {
    }
}
