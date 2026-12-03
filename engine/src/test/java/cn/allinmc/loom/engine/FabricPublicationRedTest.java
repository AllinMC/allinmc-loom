package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("FR-10B-2F engine-only 发布编排红测")
class FabricPublicationRedTest {
    private static final String COMPILE_IDENTITY = "compile:fixture-compile";
    private static final String REMAP_IDENTITY = "remap:fixture-remap";
    private static final String MAPPING_IDENTITY = "mapping:fixture-mapping";
    private static final String OVERLAY_IDENTITY = "overlay:fixture-overlay";
    private static final String TOOLCHAIN_IDENTITY = "toolchain:compiler-21-worker-21-runtime-21";
    private static final String PROVENANCE_IDENTITY = "provenance:fabric-meta-fixture";
    private static final String INPUT_KEY = "a".repeat(64);
    private static final String PLAN_SHA256 = "b".repeat(64);
    private static final ArtifactPublicationRequest.Limits LIMITS =
            new ArtifactPublicationRequest.Limits(1_048_576L, 32, 256);

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("VERIFIED package 应发布不可变 artifact 并提交 COMMITTED 清单")
    void verifiedPackagePublishesAndCommitsManifest() throws Exception {
        FabricPublicationWorkflowResult result = publish("invocation-1", "fabric-1-21-11", verifiedPackage());

        assertEquals(ArtifactInvocationManifest.Status.COMMITTED, result.status(), "发布结果必须是 COMMITTED");
        assertEquals(result.artifact().sha256(), result.manifest().artifact().sha256(), "清单摘要必须绑定发布结果");
        assertEquals(result.artifact().size(), result.manifest().artifact().size(), "清单长度必须绑定发布结果");
        assertEquals(result.artifact().relativePath(), result.manifest().artifact().relativePath(), "清单路径必须绑定发布结果");
        assertTrue(Files.isRegularFile(result.finalManifest(), LinkOption.NOFOLLOW_LINKS), "最终清单必须是普通文件");
        assertTrue(Files.isRegularFile(result.summaryPath(), LinkOption.NOFOLLOW_LINKS), "Fabric 摘要必须是普通文件");
        assertEquals(result.summarySha256(), ChecksumVerifier.sha256(result.summaryBytes()), "摘要摘要必须可复验");
    }

    @Test
    @DisplayName("合法稳定数字目标编号可发布并在摘要与 COMMITTED 清单中保持原值")
    void stableNumericTargetIdentityPublishesAndIsBound() throws Exception {
        String identity = "123456789012";
        FabricPublicationWorkflowResult result = publish("numeric-target", identity, verifiedPackage());

        assertEquals(ArtifactInvocationManifest.Status.COMMITTED, result.status());
        assertEquals(identity, result.manifest().inputs().targetIdentity());
        assertEquals(identity, FabricPublicationSummaryCodec.read(Files.readAllBytes(result.summaryPath())).targetIdentity());
    }

    @Test
    @DisplayName("目标身份不合法或与目标不一致时不得写入存储根")
    void invalidTargetIdentityIsRejectedBeforeStorageWrites() {
        FabricPackageResult candidate = verifiedPackage();
        for (String identity : List.of("..", "a/b", "a\\b", "a b", "b".repeat(129), "different-target")) {
            FabricPublicationException exception = assertThrows(FabricPublicationException.class,
                    () -> new FabricPublicationWorkflow().publish(request("bad-target", "target", identity, candidate)),
                    identity);
            assertFalse(Files.exists(tempDir.resolve("store"), LinkOption.NOFOLLOW_LINKS),
                    "拒绝非法身份前不得写入对象或调用文件：" + identity);
            assertEquals("targetIdentity", exception.fieldPath());
        }
    }

    @Test
    @DisplayName("摘要只将目标身份作为安全标识，其他身份仍应用自由文本限制")
    void summaryRejectsInvalidTargetTokenAndUnstableFreeText() {
        var result = publish("summary-guards", "target", verifiedPackage());
        String canonical = new String(result.summaryBytes(), StandardCharsets.UTF_8);

        for (String identity : List.of("..", "x/y", "a b", "a".repeat(129))) {
            String invalid = canonical.replace("\"targetIdentity\":\"target\"", "\"targetIdentity\":\"" + identity + "\"");
            var error = assertThrows(FabricPublicationException.class,
                    () -> FabricPublicationSummaryCodec.read(invalid.getBytes(StandardCharsets.UTF_8)), identity);
            assertEquals("targetIdentity", error.fieldPath());
        }
        for (String value : List.of("x/y", "x\\\\\\\\y", "123456789012", "pid=12", "00000000-0000-0000-0000-000000000001")) {
            String invalid = canonical.replace(COMPILE_IDENTITY, value);
            var error = assertThrows(FabricPublicationException.class,
                    () -> FabricPublicationSummaryCodec.read(invalid.getBytes(StandardCharsets.UTF_8)), value);
            assertEquals("compileIdentity", error.fieldPath());
        }
    }

    @Test
    @DisplayName("相同语义输入应生成相同 Fabric 摘要字节，不受调用 ID 和机器路径影响")
    void summaryIsCanonicalAndStable() throws Exception {
        FabricPublicationWorkflowResult first = publish("invocation-1", "fabric-1-21-11", verifiedPackage());
        FabricPublicationWorkflowResult second = publish("invocation-2", "fabric-1-21-11", verifiedPackage());

        assertArrayEquals(first.summaryBytes(), second.summaryBytes(), "相同语义摘要必须完全相同");
        assertEquals(first.summarySha256(), second.summarySha256(), "相同语义摘要摘要必须相同");
        String text = new String(first.summaryBytes(), StandardCharsets.UTF_8);
        assertFalse(text.contains(tempDir.toAbsolutePath().toString()), "摘要不得写入机器绝对路径");
        assertFalse(text.contains(String.valueOf(ProcessHandle.current().pid())), "摘要不得写入 PID");
        assertFalse(text.matches(".*[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}.*"),
                "摘要不得写入随机调用 ID");
        assertFalse(text.contains("COMMITTED"), "摘要正文不得伪造清单状态");
    }

    @Test
    @DisplayName("摘要编解码必须拒绝未知字段、重复键、BOM 和尾随 JSON")
    void summaryCodecRejectsMalformedJson() throws Exception {
        FabricPublicationWorkflowResult result = publish("codec", "fabric-1-21-11", verifiedPackage());
        String canonical = new String(result.summaryBytes(), StandardCharsets.UTF_8);

        assertThrows(FabricPublicationException.class,
                () -> FabricPublicationSummaryCodec.read((canonical.substring(0, canonical.length() - 1)
                        + ",\"unknown\":true}").getBytes(StandardCharsets.UTF_8)),
                "未知字段必须拒绝");
        assertThrows(FabricPublicationException.class,
                () -> FabricPublicationSummaryCodec.read(
                        ("\ufeff" + canonical).getBytes(StandardCharsets.UTF_8)),
                "BOM 必须拒绝");
        assertThrows(FabricPublicationException.class,
                () -> FabricPublicationSummaryCodec.read((canonical + " {}").getBytes(StandardCharsets.UTF_8)),
                "尾随 JSON 必须拒绝");
        assertThrows(FabricPublicationException.class,
                () -> FabricPublicationSummaryCodec.read(
                        canonical.replaceFirst("\\\"schema\\\":1", "\\\"schema\\\":1,\\\"schema\\\":1")
                                .getBytes(StandardCharsets.UTF_8)),
                "重复字段必须拒绝");
    }

    @Test
    @DisplayName("非 VERIFIED package 和字节摘要失配不得进入正式发布")
    void nonVerifiedOrMismatchedPackageIsRejected() {
        FabricPackageResult failed = packageResult(FabricPackageStatus.FAILED, verifiedPackage().bytes(), verifiedPackage().sha256());
        assertThrows(FabricPublicationException.class,
                () -> publish("failed-package", "fabric-1-21-11", failed),
                "失败 package 不得发布");

        FabricPackageResult mismatched = packageResult(FabricPackageStatus.VERIFIED, verifiedPackage().bytes(), "0".repeat(64));
        assertThrows(FabricPublicationException.class,
                () -> publish("mismatched-package", "fabric-1-21-11", mismatched),
                "摘要失配 package 不得发布");
        assertFalse(Files.exists(tempDir.resolve("store/manifests/mismatched-package/fabric-1-21-11.json"), LinkOption.NOFOLLOW_LINKS),
                "拒绝输入不得生成 COMMITTED 清单");
    }

    @Test
    @DisplayName("重复发布应幂等且不得覆盖原有 COMMITTED 清单")
    void repeatedPublicationIsIdempotent() throws Exception {
        FabricPublicationWorkflowResult first = publish("idempotent", "fabric-1-21-11", verifiedPackage());
        byte[] originalManifest = Files.readAllBytes(first.finalManifest());
        byte[] originalSummary = Files.readAllBytes(first.summaryPath());

        FabricPublicationWorkflowResult second = publish("idempotent", "fabric-1-21-11", verifiedPackage());

        assertEquals(first.artifact().relativePath(), second.artifact().relativePath(), "重复发布必须复用同一 artifact");
        assertArrayEquals(originalManifest, Files.readAllBytes(first.finalManifest()), "重复发布不得覆盖清单字节");
        assertArrayEquals(originalSummary, Files.readAllBytes(first.summaryPath()), "重复发布不得覆盖摘要字节");
    }

    @Test
    @DisplayName("冲突的已有 COMMITTED 清单不得被覆盖")
    void committedManifestConflictFailsClosed() throws Exception {
        FabricPublicationWorkflowResult first = publish("conflict", "fabric-1-21-11", verifiedPackage());
        byte[] originalManifest = Files.readAllBytes(first.finalManifest());
        FabricPackageResult changed = packageResult(
                FabricPackageStatus.VERIFIED,
                "changed-package".getBytes(StandardCharsets.UTF_8),
                "1".repeat(64));

        assertThrows(FabricPublicationException.class,
                () -> publish("conflict", "fabric-1-21-11", changed),
                "冲突清单必须失败闭锁");
        assertArrayEquals(originalManifest, Files.readAllBytes(first.finalManifest()), "冲突不得覆盖既有清单");
    }

    @Test
    @DisplayName("摘要冲突不得提交成功清单")
    void summaryConflictFailsClosed() throws Exception {
        Path summary = tempDir.resolve("store/manifests/summary-conflict/fabric-1-21-11.fabric-summary.json");
        Files.createDirectories(summary.getParent());
        Files.writeString(summary, "{\"schema\":1,\"conflict\":true}", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);

        assertThrows(FabricPublicationException.class,
                () -> publish("summary-conflict", "fabric-1-21-11", verifiedPackage()),
                "摘要冲突必须失败闭锁");
        assertFalse(Files.exists(tempDir.resolve("store/manifests/summary-conflict/fabric-1-21-11.json"), LinkOption.NOFOLLOW_LINKS),
                "摘要冲突不得生成 COMMITTED 清单");
    }

    @Test
    @DisplayName("错误 owner 不得被发布编排接管")
    void wrongOwnerFailsClosed() throws Exception {
        Path invocation = tempDir.resolve("store/invocations/wrong-owner");
        Files.createDirectories(invocation);
        Files.writeString(invocation.resolve(ArtifactPublisher.OWNER_MARKER_NAME), "wrong-owner\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);

        assertThrows(FabricPublicationException.class,
                () -> publish("wrong-owner", "fabric-1-21-11", verifiedPackage()),
                "错误 owner 必须拒绝接管");
        assertFalse(Files.exists(tempDir.resolve("store/manifests/wrong-owner/fabric-1-21-11.json"), LinkOption.NOFOLLOW_LINKS),
                "错误 owner 不得生成 COMMITTED 清单");
    }

    @Test
    @DisplayName("不同 invocation 的发布和清单必须互不影响")
    void invocationsRemainIsolated() throws Exception {
        FabricPublicationWorkflowResult first = publish("isolated-one", "fabric-1-21-11", verifiedPackage());
        FabricPublicationWorkflowResult second = publish("isolated-two", "fabric-1-21-11", verifiedPackage());

        assertNotEquals(first.finalManifest(), second.finalManifest(), "不同调用必须有独立清单");
        assertTrue(Files.exists(first.finalManifest(), LinkOption.NOFOLLOW_LINKS), "第一调用清单必须保留");
        assertTrue(Files.exists(second.finalManifest(), LinkOption.NOFOLLOW_LINKS), "第二调用清单必须保留");
        assertTrue(Files.exists(first.summaryPath(), LinkOption.NOFOLLOW_LINKS), "第一调用摘要必须保留");
        assertTrue(Files.exists(second.summaryPath(), LinkOption.NOFOLLOW_LINKS), "第二调用摘要必须保留");
    }

    private FabricPublicationWorkflowResult publish(
            String invocationId,
            String targetToken,
            FabricPackageResult packageResult) {
        return new FabricPublicationWorkflow().publish(request(invocationId, targetToken, targetToken, packageResult));
    }

    private FabricPublicationRequest request(
            String invocationId, String targetToken, String targetIdentity, FabricPackageResult packageResult) {
        return new FabricPublicationRequest(
                tempDir.resolve("store"),
                invocationId,
                targetToken,
                packageResult,
                targetIdentity,
                INPUT_KEY,
                PLAN_SHA256,
                COMPILE_IDENTITY,
                REMAP_IDENTITY,
                MAPPING_IDENTITY,
                OVERLAY_IDENTITY,
                TOOLCHAIN_IDENTITY,
                PROVENANCE_IDENTITY,
                ArtifactPublicationRequest.Mode.SHARED,
                LIMITS);
    }

    private FabricPackageResult verifiedPackage() {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("assets/example.txt", "fixture".getBytes(StandardCharsets.UTF_8));
        entries.put("cn/example/Example.class", new byte[] {0, 1, 2, 3});
        FabricPackageRequest request = FabricPackageRequest.builder()
                .entries(entries)
                .manifest(Map.of("Implementation-Version", "fixture-1"))
                .compileIdentity(COMPILE_IDENTITY)
                .remapIdentity(REMAP_IDENTITY)
                .mappingIdentity(MAPPING_IDENTITY)
                .overlayIdentity(OVERLAY_IDENTITY)
                .toolchainIdentity(TOOLCHAIN_IDENTITY)
                .stagingRoot(tempDir.resolve("package-staging"))
                .outputRoot(tempDir.resolve("package-outputs"))
                .build();
        return new FabricPackageContract().packageJar(request);
    }

    private FabricPackageResult packageResult(FabricPackageStatus status, byte[] bytes, String digest) {
        return new FabricPackageResult(
                bytes,
                digest,
                List.of("META-INF/MANIFEST.MF"),
                "Manifest-Version: 1.0\r\n\r\n".getBytes(StandardCharsets.UTF_8),
                Map.of("META-INF/MANIFEST.MF", 0L),
                "DEFLATED",
                status);
    }
}
