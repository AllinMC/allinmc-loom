package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("构件调用清单 v1 编解码契约")
class ArtifactManifestCodecTest {
    private static final String DIGEST = "a".repeat(64);
    private static final String INPUT_KEY = "b".repeat(64);
    private static final String PLAN_DIGEST = "c".repeat(64);
    private static final String GOLDEN = "{\"artifact\":{\"relativePath\":\"objects/sha256/aa/"
            + DIGEST + ".jar\",\"sha256\":\"" + DIGEST + "\",\"size\":42,\"storageKind\":\"SHARED\"},"
            + "\"inputs\":{\"inputKey\":\"" + INPUT_KEY + "\",\"planSha256\":\"" + PLAN_DIGEST
            + "\",\"targetIdentity\":\"target-1\"},\"invocationId\":\"invocation-1\",\"schema\":1,"
            + "\"status\":\"COMMITTED\",\"target\":\"target-1\"}";

    @Test
    @DisplayName("手工 golden 应按规范 UTF-8 字节往返且无尾随换行")
    void goldenRoundTripUsesCanonicalUtf8() {
        ArtifactInvocationManifest manifest = ArtifactManifestCodec.read(GOLDEN.getBytes(StandardCharsets.UTF_8));
        byte[] encoded = ArtifactManifestCodec.write(manifest);
        assertArrayEquals(GOLDEN.getBytes(StandardCharsets.UTF_8), encoded, "规范 JSON 字节必须保持稳定");
        assertFalse(new String(encoded, StandardCharsets.UTF_8).endsWith("\n"), "规范输出不得有尾随换行");
    }

    @Test
    @DisplayName("四种状态应只接受各自允许的构件和诊断字段")
    void fourStatusesHaveDistinctSemantics() {
        assertEquals(ArtifactInvocationManifest.Status.PREPARED, prepared().status(), "准备状态应可无构件");
        assertEquals(ArtifactInvocationManifest.Status.VERIFIED, verified().status(), "已验证状态应携带构件");
        assertEquals(ArtifactInvocationManifest.Status.COMMITTED, committed().status(), "已提交状态应携带构件");
        assertEquals(ArtifactInvocationManifest.Status.FAILED, failed().status(), "失败状态应携带诊断");
        assertThrows(ArtifactManifestException.class, () -> new ArtifactInvocationManifest(
                1, "invocation-1", "target-1", ArtifactInvocationManifest.Status.VERIFIED, null, null, null));
        assertThrows(ArtifactManifestException.class, () -> new ArtifactInvocationManifest(
                1, "invocation-1", "target-1", ArtifactInvocationManifest.Status.COMMITTED,
                artifact(), null, diagnostic()));
        assertThrows(ArtifactManifestException.class, () -> new ArtifactInvocationManifest(
                1, "invocation-1", "target-1", ArtifactInvocationManifest.Status.FAILED, null, null, null));
    }

    @Test
    @DisplayName("模型值和可选输入应保持不可变且编码不写出空字段")
    void modelValuesAreDefensivelyStable() {
        ArtifactInvocationManifest.Inputs inputs = new ArtifactInvocationManifest.Inputs(null, null, "target-1");
        ArtifactInvocationManifest manifest = new ArtifactInvocationManifest(
                1, "invocation-1", "target-1", ArtifactInvocationManifest.Status.PREPARED, null, inputs, null);
        assertEquals("target-1", manifest.inputs().targetIdentity(), "输入身份应保持原值");
        assertFalse(ArtifactManifestCodec.canonicalJson(manifest).contains("inputKey"), "空输入键应省略");
        assertFalse(ArtifactManifestCodec.canonicalJson(manifest).contains("diagnostic"), "空诊断应省略");
    }

    @Test
    @DisplayName("未知字段、重复键、尾随值、BOM 和非 UTF-8 均应拒绝")
    void rejectsMalformedJsonEnvelope() {
        assertThrows(ArtifactManifestException.class, () -> read(GOLDEN.substring(0, GOLDEN.length() - 1)
                + ",\"unknown\":true}"));
        assertThrows(ArtifactManifestException.class, () -> read(GOLDEN.replace("\"schema\":1", "\"schema\":1,\"schema\":1")));
        assertThrows(ArtifactManifestException.class, () -> read(GOLDEN + " {}"));
        assertThrows(ArtifactManifestException.class, () -> read("\ufeff" + GOLDEN));
        assertThrows(ArtifactManifestException.class, () -> ArtifactManifestCodec.read(new byte[] {(byte) 0xff, (byte) 0xfe, 0x7b}));
        assertThrows(ArtifactManifestException.class, () -> read("{\"schema\":1}"));
    }

    @Test
    @DisplayName("绝对路径、父目录、点段、反斜杠、file URI 和盘符路径均应拒绝")
    void rejectsUnsafeRelativePaths() {
        for (String path : List.of("/tmp/a.jar", "C:/tmp/a.jar", "../a.jar", "a/../../b.jar", "a\\b.jar",
                "a//b.jar", "./a.jar", "file:a.jar", "a/\u0001.jar")) {
            assertThrows(ArtifactManifestException.class, () -> read(GOLDEN.replace(
                    "objects/sha256/aa/" + DIGEST + ".jar", path)), "非法路径必须失败：" + path);
        }
    }

    @Test
    @DisplayName("摘要、长度、存储范围和身份不一致均应拒绝")
    void rejectsInvalidArtifactFacts() {
        assertThrows(ArtifactManifestException.class, () -> read(GOLDEN.replace(DIGEST, "A".repeat(64))));
        assertThrows(ArtifactManifestException.class, () -> read(GOLDEN.replace("\"size\":42", "\"size\":0")));
        assertThrows(ArtifactManifestException.class, () -> read(GOLDEN.replace("\"size\":42", "\"size\":-1")));
        assertThrows(ArtifactManifestException.class, () -> read(GOLDEN.replace("\"size\":42", "\"size\":9223372036854775808")));
        assertThrows(ArtifactManifestException.class, () -> read(GOLDEN.replace("\"storageKind\":\"SHARED\"", "\"storageKind\":\"UNKNOWN\"")));
        assertThrows(ArtifactManifestException.class, () -> read(GOLDEN.replace("\"targetIdentity\":\"target-1\"", "\"targetIdentity\":\"other-target\"")));
        assertThrows(ArtifactManifestException.class, () -> read(GOLDEN.replace("\"storageKind\":\"SHARED\"", "\"storageKind\":null")));
    }

    @Test
    @DisplayName("诊断消息应拒绝机器绝对路径、PID、UUID 和时间戳模式，并允许合法 Unicode")
    void rejectsDiagnosticLeakage() {
        for (String message : List.of("失败于 /tmp/work/item.jar", "pid=1234", "请求 UUID 00000000-0000-0000-0000-000000000001",
                "发生于 2026-11-19T00:00:00Z", "时间 1700000000")) {
            assertThrows(ArtifactManifestException.class, () -> new ArtifactInvocationManifest(
                    1, "invocation-1", "target-1", ArtifactInvocationManifest.Status.FAILED, null, null,
                    new ArtifactInvocationManifest.Diagnostic("AICL-TEST", "artifact", message)), message);
        }
        ArtifactInvocationManifest.Diagnostic unicode = new ArtifactInvocationManifest.Diagnostic(
                "AICL-TEST", "artifact", "构件验证失败🙂");
        assertEquals("构件验证失败🙂", unicode.message(), "合法补充平面 Unicode 应保留");
        assertThrows(ArtifactManifestException.class, () -> new ArtifactInvocationManifest.Diagnostic(
                "AICL-TEST", "artifact", "孤立代理项\uD800"));
        assertThrows(ArtifactManifestException.class, () -> new ArtifactInvocationManifest.Diagnostic(
                "AICL-TEST", "artifact", "x".repeat(4097)));
    }

    @Test
    @DisplayName("诊断消息按版本 1 分隔符识别路径，其他字段的逻辑文本不受影响")
    void diagnosticPathBoundariesArePreserved() {
        for (String message : List.of("/", "根=//host/share", "根=C:/tmp", "根:Z:\\tmp", "fixture://provider/name")) {
            ArtifactManifestException error = assertThrows(ArtifactManifestException.class,
                    () -> new ArtifactInvocationManifest.Diagnostic("AICL-TEST", "artifact", message), message);
            assertEquals(ArtifactManifestException.SEMANTICS_CODE, error.code());
            assertEquals("diagnostic.message", error.fieldPath());
        }
        for (String message : List.of("根：/tmp", "证据\u2003/tmp", "根：C:\\tmp", "目录\\relative", "根=\\\\host\\share")) {
            ArtifactInvocationManifest.Diagnostic diagnostic = new ArtifactInvocationManifest.Diagnostic(
                    "AICL/TEST", "artifact/entry", message);
            assertEquals(message, diagnostic.message());
            assertEquals("artifact/entry", diagnostic.fieldPath());
            assertEquals("AICL/TEST", diagnostic.code());
        }
    }

    @Test
    @DisplayName("异常应暴露稳定错误码和字段路径而不依赖原始异常文本")
    void exposesStableErrorIdentity() {
        ArtifactManifestException error = assertThrows(ArtifactManifestException.class, () -> read("{}"));
        assertEquals(ArtifactManifestException.FORMAT_CODE, error.code(), "错误码必须稳定");
        assertEquals("schema", error.fieldPath(), "字段路径必须指向缺失字段");
        assertTrue(error.getMessage().contains("字段"), "错误消息应是稳定中文摘要");
    }

    private static ArtifactInvocationManifest prepared() {
        return new ArtifactInvocationManifest(1, "invocation-1", "target-1",
                ArtifactInvocationManifest.Status.PREPARED, null, null, null);
    }

    private static ArtifactInvocationManifest verified() {
        return new ArtifactInvocationManifest(1, "invocation-1", "target-1",
                ArtifactInvocationManifest.Status.VERIFIED, artifact(), null, null);
    }

    private static ArtifactInvocationManifest committed() {
        return new ArtifactInvocationManifest(1, "invocation-1", "target-1",
                ArtifactInvocationManifest.Status.COMMITTED, artifact(), null, null);
    }

    private static ArtifactInvocationManifest failed() {
        return new ArtifactInvocationManifest(1, "invocation-1", "target-1",
                ArtifactInvocationManifest.Status.FAILED, null, null, diagnostic());
    }

    private static ArtifactInvocationManifest.Artifact artifact() {
        return new ArtifactInvocationManifest.Artifact(
                ArtifactPublicationResult.StorageKind.SHARED,
                "objects/sha256/aa/" + DIGEST + ".jar", DIGEST, 42);
    }

    private static ArtifactInvocationManifest.Diagnostic diagnostic() {
        return new ArtifactInvocationManifest.Diagnostic("AICL-TEST", "artifact", "构件验证失败");
    }

    private static void read(String json) {
        ArtifactManifestCodec.read(json.getBytes(StandardCharsets.UTF_8));
    }
}
