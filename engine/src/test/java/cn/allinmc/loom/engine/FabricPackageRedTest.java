package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("FR-10B-2E Fabric 确定性 JAR 打包红测")
class FabricPackageRedTest {
    private static final String COMPILE_IDENTITY = "compile:fixture-compile";
    private static final String REMAP_IDENTITY = "remap:fixture-remap";
    private static final String MAPPING_IDENTITY = "mapping:fixture-mapping";
    private static final String OVERLAY_IDENTITY = "overlay:fixture-overlay";
    private static final String TOOLCHAIN_IDENTITY = "toolchain:compiler-21-worker-21";

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("同一 package 输入必须生成完全相同的 entry 顺序、manifest、时间戳、压缩字节和 SHA-256")
    void samePackageInputsProduceIdenticalJarBytesAndDigest() throws Exception {
        Map<String, byte[]> entries = orderedEntries();
        FabricPackageResult first = packageJar(request(entries, Map.of("Implementation-Version", "fixture-1")));
        FabricPackageResult second = packageJar(request(entries, Map.of("Implementation-Version", "fixture-1")));

        assertArrayEquals(first.bytes(), second.bytes(), "同一输入的 JAR 字节必须完全一致");
        assertEquals(first.sha256(), second.sha256(), "同一输入的 JAR 摘要必须完全一致");
        assertEquals(List.of("META-INF/MANIFEST.MF", "assets/example.txt", "cn/example/Example.class"),
                first.entryNames(), "entry 必须按规范化路径排序");
        assertEquals(first.manifestBytes(), second.manifestBytes(), "manifest 字节必须稳定");
        assertEquals(first.entryTimestamps(), second.entryTimestamps(), "entry 时间戳必须固定且稳定");
        assertEquals(first.compressionMethod(), second.compressionMethod(), "压缩策略必须稳定");
        assertFalse(first.serializedText().contains(String.valueOf(ProcessHandle.current().pid())),
                "最终 JAR 不得写入当前进程 PID");
        assertFalse(first.serializedText().contains(tempDir.toAbsolutePath().toString()),
                "最终 JAR 不得写入机器绝对路径");
        assertFalse(first.serializedText().matches(".*[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}.*"),
                "最终 JAR 不得写入随机调用 ID");
    }

    @Test
    @DisplayName("改变资源语义输入必须改变最终 JAR 摘要")
    void semanticEntryChangeChangesJarDigest() throws Exception {
        FabricPackageResult original = packageJar(request(orderedEntries(), Map.of("Implementation-Version", "fixture-1")));
        Map<String, byte[]> changedEntries = orderedEntries();
        changedEntries.put("assets/example.txt", "changed".getBytes(StandardCharsets.UTF_8));

        FabricPackageResult changed = packageJar(
                request(changedEntries, Map.of("Implementation-Version", "fixture-1")));

        assertNotEquals(original.sha256(), changed.sha256(), "语义资源变化必须改变最终摘要");
        assertFalse(original.sha256().isBlank(), "原始摘要不得为空");
        assertFalse(changed.sha256().isBlank(), "变化后的摘要不得为空");
    }

    @Test
    @DisplayName("改变 compile、remap、mapping、Overlay 或 toolchain identity 必须进入 package 输入摘要")
    void packageDigestBindsAllUpstreamIdentities() throws Exception {
        FabricPackageRequest baseline = request(orderedEntries(), Map.of("Implementation-Version", "fixture-1"));
        FabricPackageResult baselineResult = packageJar(baseline);

        assertNotEquals(baselineResult.sha256(), packageJar(baseline.withCompileIdentity("compile:changed")).sha256(),
                "compile identity 必须绑定 package 输入");
        assertNotEquals(baselineResult.sha256(), packageJar(baseline.withRemapIdentity("remap:changed")).sha256(),
                "remap identity 必须绑定 package 输入");
        assertNotEquals(baselineResult.sha256(), packageJar(baseline.withMappingIdentity("mapping:changed")).sha256(),
                "mapping identity 必须绑定 package 输入");
        assertNotEquals(baselineResult.sha256(), packageJar(baseline.withOverlayIdentity("overlay:changed")).sha256(),
                "Overlay identity 必须绑定 package 输入");
        assertNotEquals(baselineResult.sha256(), packageJar(baseline.withToolchainIdentity("toolchain:changed")).sha256(),
                "toolchain identity 必须绑定 package 输入");
    }

    @Test
    @DisplayName("绝对 entry、父目录片段、重复 entry 和符号链接必须在打包前拒绝")
    void unsafeAndDuplicateEntriesAreRejected() throws Exception {
        assertThrows(FabricPackageException.class,
                () -> packageJar(request(Map.of("/absolute.txt", bytes("bad")), Map.of())),
                "绝对 entry 必须拒绝");
        assertThrows(FabricPackageException.class,
                () -> packageJar(request(Map.of("../escape.txt", bytes("bad")), Map.of())),
                "父目录 entry 必须拒绝");
        assertThrows(FabricPackageException.class,
                () -> packageJar(requestWithDuplicateEntries(List.of(
                        new FabricPackageEntry("duplicate.txt", bytes("one")),
                        new FabricPackageEntry("duplicate.txt", bytes("two"))), Map.of())),
                "重复 entry 必须拒绝");
        assertThrows(FabricPackageException.class,
                () -> packageJar(requestWithSymbolicLink("link.txt", "outside.txt")),
                "符号链接 entry 必须拒绝");
    }

    @Test
    @DisplayName("损坏 ZIP/JAR、长度失配和 SHA-256 失配必须无法成为 VERIFIED 候选")
    void damagedArchiveAndMismatchedFactsAreRejected() throws Exception {
        FabricPackageResult valid = packageJar(request(orderedEntries(), Map.of("Implementation-Version", "fixture-1")));
        FabricPackageVerifier verifier = new FabricPackageVerifier();

        assertThrows(FabricPackageException.class,
                () -> verifier.verify("not-a-zip".getBytes(StandardCharsets.UTF_8), valid.length(), valid.sha256()),
                "损坏 ZIP/JAR 必须拒绝");
        assertThrows(FabricPackageException.class,
                () -> verifier.verify(valid.bytes(), valid.length() + 1, valid.sha256()),
                "长度失配必须拒绝");
        assertThrows(FabricPackageException.class,
                () -> verifier.verify(valid.bytes(), valid.length(), "0".repeat(64)),
                "SHA-256 失配必须拒绝");
    }

    @Test
    @DisplayName("package 失败只清理本次暂存，不得删除其他目标或已发布不可变对象，也不得生成 COMMITTED")
    void packageFailureCleansOnlyCurrentStagingAndNeverCommits() throws Exception {
        Path otherTarget = tempDir.resolve("invocations/other/targets/fabric-1/work");
        Path publishedObject = tempDir.resolve("objects/sha256/aa/published.jar");
        Files.createDirectories(otherTarget);
        Files.createDirectories(publishedObject.getParent());
        Files.write(publishedObject, bytes("published"), StandardOpenOption.CREATE_NEW);
        Files.write(otherTarget.resolve("keep.jar"), bytes("keep"), StandardOpenOption.CREATE_NEW);

        FabricPackageRequest failing = request(orderedEntries(), Map.of("Implementation-Version", "fixture-1"))
                .withStagingRoot(tempDir.resolve("invocations/current/targets/fabric-1/work"))
                .withOutputRoot(tempDir.resolve("invocations/current/targets/fabric-1/outputs"))
                .withFailureInjection(FabricPackageFailure.DUPLICATE_ENTRY);

        FabricPackageException error = assertThrows(FabricPackageException.class,
                () -> packageJar(failing), "打包失败必须传播结构化失败");

        assertEquals("AICL-FABRIC-PACKAGE-DUPLICATE-ENTRY", error.code(), "失败码必须稳定");
        assertTrue(Files.exists(otherTarget.resolve("keep.jar")), "其他目标文件必须保留");
        assertArrayEquals(bytes("published"), Files.readAllBytes(publishedObject), "已发布对象字节必须保留");
        assertFalse(Files.exists(tempDir.resolve("manifests/current/fabric-1.json")),
                "打包失败不得生成任何最终清单");
        assertFalse(Files.exists(tempDir.resolve("manifests/current/fabric-1.COMMITTED")),
                "打包失败不得生成 COMMITTED 标记");
        assertTrue(error.cleanedStagingOnly(), "失败清理范围必须限制在本次暂存");
    }

    @Test
    @DisplayName("成功 package 只能输出可验证 VERIFIED 候选，不能进入 FR-09B/09C 正式发布")
    void successfulPackageProducesVerifiedCandidateOnly() throws Exception {
        FabricPackageResult result = packageJar(request(orderedEntries(), Map.of("Implementation-Version", "fixture-1")));

        assertEquals(FabricPackageStatus.VERIFIED, result.status(), "成功 package 必须是 VERIFIED");
        assertTrue(result.isVerifiable(), "VERIFIED 候选必须可再次验证");
        assertTrue(result.committedManifest().isEmpty(), "2F 之前不得生成 COMMITTED 清单");
        assertFalse(result.formalPublicationAttempted(), "本批次不得接入正式发布");
        assertEquals("package", result.stepIdentity(), "结果必须保留 package step identity");
    }

    @Test
    @DisplayName("符号链接 fixture 在不支持符号链接的文件系统上应显式跳过而不是伪造通过")
    void symbolicLinkFixtureRequiresFilesystemSupport() throws Exception {
        Path target = tempDir.resolve("target.txt");
        Path link = tempDir.resolve("link.txt");
        Files.writeString(target, "target", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(link, target.getFileName());
        } catch (UnsupportedOperationException | IOException exception) {
            assumeTrue(false, "当前文件系统不支持符号链接，跳过符号链接 fixture");
            return;
        }
        assertTrue(Files.isSymbolicLink(link), "测试 fixture 必须确实是符号链接");
        assertTrue(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS), "符号链接目标必须是普通文件");
    }

    private FabricPackageResult packageJar(FabricPackageRequest request) {
        return new FabricPackageContract().packageJar(request);
    }

    private FabricPackageRequest request(Map<String, byte[]> entries, Map<String, String> manifest) {
        return FabricPackageRequest.builder()
                .entries(entries)
                .manifest(manifest)
                .compileIdentity(COMPILE_IDENTITY)
                .remapIdentity(REMAP_IDENTITY)
                .mappingIdentity(MAPPING_IDENTITY)
                .overlayIdentity(OVERLAY_IDENTITY)
                .toolchainIdentity(TOOLCHAIN_IDENTITY)
                .stagingRoot(tempDir.resolve("staging"))
                .outputRoot(tempDir.resolve("outputs"))
                .build();
    }

    private FabricPackageRequest requestWithDuplicateEntries(List<FabricPackageEntry> entries,
            Map<String, String> manifest) {
        return FabricPackageRequest.builder()
                .entries(entries)
                .manifest(manifest)
                .compileIdentity(COMPILE_IDENTITY)
                .remapIdentity(REMAP_IDENTITY)
                .mappingIdentity(MAPPING_IDENTITY)
                .overlayIdentity(OVERLAY_IDENTITY)
                .toolchainIdentity(TOOLCHAIN_IDENTITY)
                .stagingRoot(tempDir.resolve("staging"))
                .outputRoot(tempDir.resolve("outputs"))
                .build();
    }

    private FabricPackageRequest requestWithSymbolicLink(String name, String target) {
        return FabricPackageRequest.builder()
                .symbolicLink(name, target)
                .manifest(Map.of())
                .compileIdentity(COMPILE_IDENTITY)
                .remapIdentity(REMAP_IDENTITY)
                .mappingIdentity(MAPPING_IDENTITY)
                .overlayIdentity(OVERLAY_IDENTITY)
                .toolchainIdentity(TOOLCHAIN_IDENTITY)
                .stagingRoot(tempDir.resolve("staging"))
                .outputRoot(tempDir.resolve("outputs"))
                .build();
    }

    private Map<String, byte[]> orderedEntries() {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("cn/example/Example.class", bytes("class-bytes"));
        entries.put("assets/example.txt", bytes("resource"));
        return entries;
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unused")
    private static String sha256(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] value = digest.digest(bytes);
        StringBuilder result = new StringBuilder(value.length * 2);
        for (byte item : value) {
            result.append(String.format("%02x", item));
        }
        return result.toString();
    }
}
