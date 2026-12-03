package cn.allinmc.loom.gradle.internal.fabric;

import static cn.allinmc.loom.gradle.internal.fabric.FabricArchiveLimits.MAX_ENTRIES;
import static cn.allinmc.loom.gradle.internal.fabric.FabricArchiveLimits.MAX_ENTRY_BYTES;
import static cn.allinmc.loom.gradle.internal.fabric.FabricArchiveLimits.MAX_FACT_BYTES;
import static cn.allinmc.loom.gradle.internal.fabric.FabricArchiveLimits.MAX_JAR_BYTES;

import cn.allinmc.loom.engine.FabricPackageEntry;
import cn.allinmc.loom.engine.FabricSourceFacts;
import cn.allinmc.loom.engine.FabricSourcePreparation;
import cn.allinmc.loom.engine.OverlaySelectedSources;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.gradle.api.file.RegularFileProperty;

/** 正式 Fabric 小切片的 package 输入边界，不表示运行时支持。 */
final class FabricVerifiedPackageInputs {
    private static final String MANIFEST = "META-INF/MANIFEST.MF";
    private static final String COMPILER_RELEASE = "AllinMC-Compiler-Release";
    private static final String COMPILER_WORKER_JAVA = "AllinMC-Compiler-Worker-Java-Feature";
    private static final String OVERLAY_MANIFEST_SHA256 = "AllinMC-Overlay-Manifest-Sha256";
    private static final String OVERLAY_IDENTITY = "AllinMC-Overlay-Identity";
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final String COMPILER_FEATURE = "21";
    private static final Pattern COMPILER = Pattern.compile("toolchain:compiler-(?:worker-)?" + COMPILER_FEATURE);
    private static final Pattern JSON_MEMBER = Pattern.compile(
            "[ \\t\\r\\n]*\"([A-Za-z][A-Za-z0-9]*)\"[ \\t\\r\\n]*:[ \\t\\r\\n]*"
                    + "(?:\"([A-Za-z0-9_:.|+\\-]+)\"|([1-9][0-9]{0,15}))[ \\t\\r\\n]*([,}])");
    private static final Set<String> REMAP_STRING_FIELDS = Set.of(
            "status", "isolation", "namespace", "toolchainIdentity", "inputSha256", "mappingSha256", "outputSha256");
    private static final Set<String> REMAP_NUMBER_FIELDS = Set.of("hostPid", "workerPid", "outputSize");
    private static final String REMAP_TOOLCHAIN = "tiny-remapper:0.15.0|mapping-io:0.7.1";

    private final String target;
    private final FabricSourceFacts sources;
    private final String sourceIdentity;
    private final Map<String, String> remap;
    private final String overlayDigest;

    private FabricVerifiedPackageInputs(
            String target, FabricSourceFacts sources, String sourceIdentity, Map<String, String> remap,
            String overlayDigest) {
        this.target = target;
        this.sources = sources;
        this.sourceIdentity = sourceIdentity;
        this.remap = remap;
        this.overlayDigest = overlayDigest;
    }

    static FabricVerifiedPackageInputs read(
            RegularFileProperty prepared, RegularFileProperty remapFacts, RegularFileProperty overlayManifest,
            String target, String namespace, String toolchain) throws IOException {
        require("intermediary".equals(namespace), "正式 target namespace 必须是 intermediary");
        require(COMPILER.matcher(toolchain).matches(), "未选定正式 compiler Worker 工具链");
        var sources = FabricSourcePreparation.readFacts(requiredPath(prepared, "prepared sources"));
        require(target.equals("fabric-" + sources.minecraftVersion().replace('.', '-')),
                "prepared sources 与 target 不一致");
        var remap = readRemapFacts(requiredPath(remapFacts, "remap facts"));
        require("COMPLETED".equals(remap.get("status")), "remap 未完成");
        require("PROCESS".equals(remap.get("isolation")) && !remap.get("hostPid").equals(remap.get("workerPid")),
                "remap 未在独立 Worker 执行");
        require(namespace.equals(remap.get("namespace")), "remap namespace 与目标不一致");
        require(REMAP_TOOLCHAIN.equals(remap.get("toolchainIdentity")), "remap 工具链身份不一致");
        for (String field : List.of("inputSha256", "mappingSha256", "outputSha256")) {
            require(DIGEST.matcher(remap.get(field)).matches(), "remap " + field + " 无效");
        }
        require(sources.mappingSha256().equals(remap.get("mappingSha256")), "prepared 与 remap mapping SHA-256 不一致");
        String identity = sources.identity();
        require(DIGEST.matcher(identity).matches(), "prepared sources 无有效 SHA-256 身份");
        String overlayDigest = overlayManifest.isPresent()
                ? OverlaySelectedSources.manifestDigest(requiredPath(overlayManifest, "overlay manifest")) : null;
        require(overlayDigest == null || DIGEST.matcher(overlayDigest).matches(), "overlay manifest SHA-256 无效");
        return new FabricVerifiedPackageInputs(target, sources, identity, remap, overlayDigest);
    }

    static Path requiredPath(RegularFileProperty property, String field) throws IOException {
        require(property.isPresent(), "缺少 " + field);
        return property.getAsFile().get().toPath();
    }

    Map<String, String> verifyUpstream(byte[] compileJar, byte[] remapJar) throws IOException {
        require(remap.get("inputSha256").equals(sha256(compileJar)), "compile JAR 与 remap inputSha256 不一致");
        require(remap.get("outputSha256").equals(sha256(remapJar)), "remap JAR 与 outputSha256 不一致");
        require(remapJar.length == Long.parseLong(remap.get("outputSize")), "remap JAR 与 outputSize 不一致");
        byte[] manifestBytes = scanJar(compileJar, false).manifest();
        require(manifestBytes != null, "compile JAR 缺少 manifest");
        var attributes = new Manifest(new ByteArrayInputStream(manifestBytes)).getMainAttributes();
        String compileOverlayDigest = attributes.getValue(OVERLAY_MANIFEST_SHA256);
        require(overlayDigest == null ? compileOverlayDigest == null : overlayDigest.equals(compileOverlayDigest),
                "compile manifest 与 overlay manifest SHA-256 不一致");
        return manifestFields(attributes.getValue(COMPILER_RELEASE), attributes.getValue(COMPILER_WORKER_JAVA));
    }

    Map<String, String> verifyCandidate(byte[] candidate) throws IOException {
        byte[] manifestBytes = scanJar(candidate, false).manifest();
        require(manifestBytes != null, "package JAR 缺少 manifest");
        var attributes = new Manifest(new ByteArrayInputStream(manifestBytes)).getMainAttributes();
        Map<String, String> fields = manifestFields(
                attributes.getValue(COMPILER_RELEASE), attributes.getValue(COMPILER_WORKER_JAVA));
        // 对照 package 的规范 manifest，而非接受 Java Manifest 对重复字段的覆盖语义。
        StringBuilder expected = new StringBuilder("Manifest-Version: 1.0\r\n");
        new TreeMap<>(fields).forEach((key, value) -> expected.append(key).append(": ").append(value).append("\r\n"));
        require(expected.append("\r\n").toString().equals(new String(manifestBytes, StandardCharsets.UTF_8)),
                "package manifest 与已验证输入不一致");
        return fields;
    }

    private Map<String, String> manifestFields(String release, String workerJava) throws IOException {
        require(COMPILER_FEATURE.equals(release) && COMPILER_FEATURE.equals(workerJava),
                "compile manifest 与选定的 compiler Worker 工具链不一致");
        String toolchainIdentity = "javac-release:" + release + "|compiler-worker-java:" + workerJava
                + "|" + remap.get("toolchainIdentity");
        return Map.ofEntries(
                Map.entry(COMPILER_RELEASE, release),
                Map.entry(COMPILER_WORKER_JAVA, workerJava),
                Map.entry("AllinMC-Target", target),
                Map.entry("AllinMC-Namespace", remap.get("namespace")),
                Map.entry("AllinMC-Minecraft-Version", sources.minecraftVersion()),
                Map.entry("AllinMC-Fabric-Loader-Version", sources.loaderVersion()),
                Map.entry("AllinMC-Minecraft-Metadata-Sha256", sources.versionMetadata().sha256()),
                Map.entry("AllinMC-Fabric-Metadata-Sha256", sources.fabricMetadata().sha256()),
                Map.entry("AllinMC-Prepared-Sources-Sha256", sourceIdentity),
                Map.entry("AllinMC-Compile-Identity", "compile-sha256:" + remap.get("inputSha256")),
                Map.entry("AllinMC-Mapping-Identity", "tiny-v2-sha256:" + remap.get("mappingSha256")),
                Map.entry(OVERLAY_IDENTITY, overlayDigest == null
                        ? "source-roots:compiled-sha256:" + remap.get("inputSha256") : "overlay:sha256:" + overlayDigest),
                Map.entry("AllinMC-Remap-Identity", "remap-sha256:" + remap.get("outputSha256")),
                Map.entry("AllinMC-Toolchain-Identity", toolchainIdentity));
    }

    String planSha256(Map<String, String> fields) {
        if (overlayDigest != null) {
            return projectedSha256("allinmc-fabric-typed-publication-plan-v1", target, remap.get("namespace"),
                    "prepare:official-pinned-sources", "compile:overlay-process-worker",
                    "remap:verified-tiny-v2-process-worker", "package:deterministic-jar", "publish:2f-auto",
                    sourceIdentity, fields.get("AllinMC-Mapping-Identity"), fields.get("AllinMC-Toolchain-Identity"),
                    fields.get(OVERLAY_IDENTITY));
        }
        return projectedSha256("allinmc-fabric-typed-publication-plan-v1", target, remap.get("namespace"),
                "prepare:official-pinned-sources", "compile:explicit-source-roots-process-worker",
                "remap:verified-tiny-v2-process-worker", "package:deterministic-jar", "publish:2f-auto",
                sourceIdentity, fields.get("AllinMC-Mapping-Identity"), fields.get("AllinMC-Toolchain-Identity"));
    }

    String inputKey(String planSha256) {
        if (overlayDigest != null) {
            return projectedSha256("allinmc-fabric-publication-input-v1", planSha256,
                    remap.get("inputSha256"), remap.get("outputSha256"), "overlay:sha256:" + overlayDigest);
        }
        return projectedSha256("allinmc-fabric-publication-input-v1", planSha256,
                remap.get("inputSha256"), remap.get("outputSha256"));
    }

    String provenanceIdentity() {
        return "official-pinned-sources-sha256:" + sourceIdentity;
    }

    static JarContents scanJar(byte[] jar, boolean keepEntries) throws IOException {
        List<FabricPackageEntry> entries = new ArrayList<>();
        Set<String> names = new HashSet<>();
        byte[] manifest = null;
        long total = 0;
        byte[] buffer = new byte[8192];
        try (var zip = new ZipInputStream(new ByteArrayInputStream(jar), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                require(names.size() < MAX_ENTRIES && names.add(name), "JAR entry 过多或重复");
                int limit = MANIFEST.equals(name) ? MAX_FACT_BYTES : MAX_ENTRY_BYTES;
                require(entry.getSize() <= limit, "JAR entry 声明长度超限");
                boolean keep = MANIFEST.equals(name) || (keepEntries && !entry.isDirectory());
                var content = keep ? new ByteArrayOutputStream() : null;
                int size = 0;
                int count;
                while ((count = zip.read(buffer)) != -1) {
                    size += count;
                    total += count;
                    require(size <= limit && total <= MAX_JAR_BYTES, "JAR entry 展开长度超限");
                    if (content != null) {
                        content.write(buffer, 0, count);
                    }
                }
                if (content != null) {
                    if (MANIFEST.equals(name)) {
                        manifest = content.toByteArray();
                    } else {
                        entries.add(new FabricPackageEntry(name, content.toByteArray()));
                    }
                }
            }
        }
        require(!names.isEmpty(), "不存在可读取的 JAR entry");
        return new JarContents(entries, manifest);
    }

    static byte[] readJar(Path path) throws IOException {
        return readBounded(path, MAX_JAR_BYTES);
    }

    private static byte[] readBounded(Path path, int limit) throws IOException {
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS), "输入必须是普通文件");
        require(Files.size(path) <= limit, "输入文件长度超限");
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(limit + 1);
            require(bytes.length <= limit, "输入文件长度超限");
            return bytes;
        }
    }

    private static Map<String, String> readRemapFacts(Path path) throws IOException {
        // Worker 的 facts 是平坦对象：严格 UTF-8、无重复键、只接受实际产出的 ASCII 字符串和正整数。
        String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(
                readBounded(path, MAX_FACT_BYTES))).toString().replaceAll("^[ \\t\\r\\n]+|[ \\t\\r\\n]+$", "");
        require(text.startsWith("{"), "remap facts 必须是 JSON 对象");
        var matcher = JSON_MEMBER.matcher(text);
        Map<String, String> fields = new HashMap<>();
        int position = 1;
        while (true) {
            require(matcher.region(position, text.length()).lookingAt(), "remap facts JSON 格式无效");
            String key = matcher.group(1);
            String string = matcher.group(2);
            require(string == null ? REMAP_NUMBER_FIELDS.contains(key) : REMAP_STRING_FIELDS.contains(key),
                    "remap facts 字段或字段类型无效");
            require(fields.putIfAbsent(key, string == null ? matcher.group(3) : string) == null,
                    "remap facts 含重复字段");
            position = matcher.end();
            if ("}".equals(matcher.group(4))) {
                break;
            }
        }
        require(position == text.length() && fields.size() == REMAP_STRING_FIELDS.size() + REMAP_NUMBER_FIELDS.size(),
                "remap facts 字段不完整或存在多余内容");
        return Map.copyOf(fields);
    }

    private static String projectedSha256(String... orderedFields) {
        // 每字段都是先写 4 字节大端长度的 UTF-8；首字段区分不同摘要域及投影版本。
        try (var bytes = new ByteArrayOutputStream(); var output = new DataOutputStream(bytes)) {
            for (String field : orderedFields) {
                byte[] encoded = field.getBytes(StandardCharsets.UTF_8);
                output.writeInt(encoded.length);
                output.write(encoded);
            }
            return sha256(bytes.toByteArray());
        } catch (IOException exception) {
            throw new IllegalStateException("内存中的规范投影写入失败", exception);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JVM 未提供 SHA-256", exception);
        }
    }

    static void require(boolean condition, String diagnostic) throws IOException {
        if (!condition) {
            throw new IOException(diagnostic);
        }
    }

    record JarContents(List<FabricPackageEntry> entries, byte[] manifest) {
    }
}
