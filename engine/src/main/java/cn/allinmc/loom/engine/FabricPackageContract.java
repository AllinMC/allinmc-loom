package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.fabric.packaging.DeterministicJarWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** 生成并关闭后复验确定性 Fabric JAR 候选，不负责正式发布。 */
public final class FabricPackageContract {
    private static final String MANIFEST_NAME = "META-INF/MANIFEST.MF";

    public FabricPackageResult packageJar(FabricPackageRequest request) {
        if (request == null) {
            throw new FabricPackageException(FabricPackageException.PATH_CODE, "request", "package 请求不能为空");
        }
        Path stagingRoot = request.stagingRoot().toAbsolutePath().normalize();
        Path staging = stagingRoot.resolve("package-" + UUID.randomUUID()).normalize();
        if (!staging.startsWith(stagingRoot)) {
            throw new FabricPackageException(FabricPackageException.PATH_CODE, "stagingRoot", "暂存目录越界");
        }
        try {
            Files.createDirectories(staging);
            byte[] bytes = serialize(request);
            Path staged = staging.resolve("package.jar.tmp");
            Files.write(staged, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            if (request.failureInjection() == FabricPackageFailure.DUPLICATE_ENTRY) {
                throw new FabricPackageException(
                        FabricPackageException.DUPLICATE_ENTRY_CODE, "entry", "注入的重复 entry 失败");
            }
            String digest = ChecksumVerifier.sha256(bytes);
            FabricPackageVerifier verifier = new FabricPackageVerifier();
            verifier.verify(bytes, bytes.length, digest);
            FabricPackageVerifier.Facts facts = FabricPackageVerifier.structure(bytes);
            Path candidate = request.outputRoot().toAbsolutePath().normalize()
                    .resolve("package-" + digest + ".jar");
            publishCandidate(candidate, bytes);
            Files.deleteIfExists(staged);
            FabricPackageResult result = new FabricPackageResult(
                    bytes,
                    digest,
                    facts.names(),
                    facts.manifest(),
                    facts.timestamps(),
                    facts.compressionMethod(),
                    FabricPackageStatus.VERIFIED);
            cleanupStaging(staging);
            return result;
        } catch (FabricPackageException exception) {
            cleanupStaging(staging);
            throw exception.cleaned();
        } catch (IOException | RuntimeException exception) {
            cleanupStaging(staging);
            throw new FabricPackageException(
                    FabricPackageException.WRITE_CODE,
                    "package",
                    "无法生成或保存 package JAR",
                    exception,
                    true);
        }
    }

    public FabricPackageResult verifyCandidate(byte[] bytes) {
        if (bytes == null) {
            throw new FabricPackageException(FabricPackageException.FORMAT_CODE, "bytes", "package 字节不能为空");
        }
        String digest = ChecksumVerifier.sha256(bytes);
        FabricPackageVerifier verifier = new FabricPackageVerifier();
        verifier.verify(bytes, bytes.length, digest);
        FabricPackageVerifier.Facts facts = FabricPackageVerifier.structure(bytes);
        return new FabricPackageResult(
                bytes,
                digest,
                facts.names(),
                facts.manifest(),
                facts.timestamps(),
                facts.compressionMethod(),
                FabricPackageStatus.VERIFIED);
    }

    private static byte[] serialize(FabricPackageRequest request) {
        List<FabricPackageEntry> entries = new ArrayList<>(request.entries());
        Map<String, FabricPackageEntry> unique = new LinkedHashMap<>();
        for (FabricPackageEntry entry : entries) {
            if (entry == null) {
                throw new FabricPackageException(FabricPackageException.PATH_CODE, "entry", "entry 不能为空");
            }
            String name = FabricPackageEntry.normalizeName(entry.name());
            if (MANIFEST_NAME.equals(name)) {
                throw new FabricPackageException(
                        FabricPackageException.DUPLICATE_ENTRY_CODE, name, "manifest entry 由 package 契约固定生成");
            }
            if (entry.symbolicLink()) {
                throw new FabricPackageException(
                        FabricPackageException.SYMBOLIC_LINK_CODE, name, "package 不接受符号链接 entry");
            }
            if (unique.putIfAbsent(name, entry) != null) {
                throw new FabricPackageException(
                        FabricPackageException.DUPLICATE_ENTRY_CODE, name, "package 包含重复 entry");
            }
        }
        List<FabricPackageEntry> sorted = new ArrayList<>(unique.values());
        sorted.sort(Comparator.comparing(FabricPackageEntry::name));
        byte[] manifest = manifest(request);
        try {
            return DeterministicJarWriter.write(MANIFEST_NAME, manifest, sorted);
        } catch (IOException exception) {
            throw new FabricPackageException(
                    FabricPackageException.WRITE_CODE, "jar", "无法写入确定性 JAR", exception, false);
        }
    }

    private static byte[] manifest(FabricPackageRequest request) {
        TreeMap<String, String> values = new TreeMap<>();
        request.manifest().forEach((key, value) -> {
            if (key == null || key.isBlank() || key.indexOf('\r') >= 0 || key.indexOf('\n') >= 0
                    || value == null || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
                throw new FabricPackageException(FabricPackageException.PATH_CODE, "manifest", "manifest 字段非法");
            }
            if (!"Manifest-Version".equals(key)) {
                values.put(key, value);
            }
        });
        values.put("AllinMC-Compile-Identity", request.compileIdentity());
        values.put("AllinMC-Mapping-Identity", request.mappingIdentity());
        values.put("AllinMC-Overlay-Identity", request.overlayIdentity());
        values.put("AllinMC-Remap-Identity", request.remapIdentity());
        values.put("AllinMC-Toolchain-Identity", request.toolchainIdentity());
        StringBuilder text = new StringBuilder("Manifest-Version: 1.0\r\n");
        values.forEach((key, value) -> text.append(key).append(": ").append(value).append("\r\n"));
        text.append("\r\n");
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void publishCandidate(Path candidate, byte[] bytes) throws IOException {
        Files.createDirectories(candidate.getParent());
        if (Files.exists(candidate)) {
            if (!Files.isRegularFile(candidate) || !java.util.Arrays.equals(Files.readAllBytes(candidate), bytes)) {
                throw new FabricPackageException(
                        FabricPackageException.WRITE_CODE, "output", "既有候选对象与摘要冲突");
            }
            return;
        }
        Path temporary = candidate.resolveSibling(candidate.getFileName() + ".tmp");
        Files.write(temporary, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        try {
            Files.move(temporary, candidate, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.FileAlreadyExistsException exception) {
            Files.deleteIfExists(temporary);
            if (!Files.isRegularFile(candidate)
                    || !java.util.Arrays.equals(Files.readAllBytes(candidate), bytes)) {
                throw new FabricPackageException(
                        FabricPackageException.WRITE_CODE, "output", "竞争产生的候选对象与摘要冲突", exception, false);
            }
        }
    }

    private static void cleanupStaging(Path staging) {
        if (staging == null) {
            return;
        }
        try {
            if (Files.exists(staging) && !Files.isSymbolicLink(staging)) {
                try (var paths = Files.walk(staging)) {
                    paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException | RuntimeException ignored) {
                            // 清理失败不覆盖原始 package 诊断。
                        }
                    });
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 清理失败不覆盖原始 package 诊断。
        }
    }
}
