package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import cn.allinmc.loom.model.MappingLock;
import cn.allinmc.loom.model.MappingLock.Database;
import cn.allinmc.loom.model.MappingLock.Mapping;
import cn.allinmc.loom.model.MappingLock.Proof;
import cn.allinmc.loom.model.MappingLock.Target;
import cn.allinmc.loom.model.MappingLockException;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingTransformationStep;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("映射锁文件编解码")
class MappingLockCodecTest {
    private static final String DIGEST = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String CONTENT_DIGEST = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    @Test
    @DisplayName("写出字节应与 v1 金样完全一致并只保留一个换行")
    void writesCanonicalGoldenBytes() {
        MappingLock lock = sampleLock();

        byte[] expected = resource("mapping-lock-v1.json");

        assertArrayEquals(expected, MappingLockCodec.write(lock), "规范字节必须逐字节匹配金样");
    }

    @Test
    @DisplayName("金样读取后再次写出应保持逐字节稳定")
    void goldenRoundTripIsByteStable() {
        byte[] golden = resource("mapping-lock-v1.json");

        assertArrayEquals(golden, MappingLockCodec.write(MappingLockCodec.read(golden)), "金样往返不得漂移");
    }

    @Test
    @DisplayName("目标和集合换序后仍应得到同一规范字节")
    void orderingDoesNotChangeCanonicalBytes() {
        MappingLock first = sampleLock();
        MappingLock second = new MappingLock(
                first.database(),
                List.of(first.targets().get(1), first.targets().get(0)));

        assertArrayEquals(MappingLockCodec.write(first), MappingLockCodec.write(second), "目标和集合顺序应规范化");
    }

    @Test
    @DisplayName("锁摘要只覆盖去掉摘要字段的规范根对象")
    void digestCoversCanonicalRootWithoutDigestField() {
        byte[] golden = resource("mapping-lock-v1.json");
        String text = new String(golden, StandardCharsets.UTF_8);
        String withoutDigest = text.replace(",\"lockSha256\":\"" + digestValue(text) + "\"}", "}")
                .replace("\n", "");

        assertEquals(digestValue(text), ChecksumVerifier.sha256(withoutDigest.getBytes(StandardCharsets.UTF_8)), "摘要覆盖范围必须固定");
    }

    @Test
    @DisplayName("未知字段、重复键和尾随 JSON 值都应报告 FORMAT")
    void rejectsMalformedStructure() {
        assertCode("AICL-LOCK-FORMAT", "{\"schemaVersion\":1,\"schemaVersion\":1}");
        assertCode("AICL-LOCK-FORMAT", new String(resource("mapping-lock-v1.json"), StandardCharsets.UTF_8)
                .replace("\"lockSha256\"", "\"unknown\":true,\"lockSha256\""));
        assertCode("AICL-LOCK-FORMAT", new String(resource("mapping-lock-v1.json"), StandardCharsets.UTF_8) + "{}\n");
    }

    @Test
    @DisplayName("版本错误、摘要错误和空值类型应分别报告 VERSION、DIGEST、FORMAT")
    void classifiesVersionDigestAndTypeErrors() {
        String golden = new String(resource("mapping-lock-v1.json"), StandardCharsets.UTF_8);
        assertCode("AICL-LOCK-VERSION", golden.replace("\"schemaVersion\":1", "\"schemaVersion\":2"));
        assertCode("AICL-LOCK-DIGEST", golden.replace(DIGEST, "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"));
        assertCode("AICL-LOCK-FORMAT", golden.replace("\"loaderVersion\":null", "\"loaderVersion\":false"));
    }

    @Test
    @DisplayName("非 UTF-8 字节和 UTF-8 BOM 都应报告 FORMAT")
    void rejectsNonUtf8Bytes() {
        byte[] golden = resource("mapping-lock-v1.json");
        String text = new String(golden, StandardCharsets.UTF_8);

        assertCode("AICL-LOCK-FORMAT", text.getBytes(StandardCharsets.UTF_16LE));
        byte[] withBom = new byte[golden.length + 3];
        withBom[0] = (byte) 0xef;
        withBom[1] = (byte) 0xbb;
        withBom[2] = (byte) 0xbf;
        System.arraycopy(golden, 0, withBom, 3, golden.length);
        assertCode("AICL-LOCK-FORMAT", withBom);
    }

    @Test
    @DisplayName("来源逻辑 URI、证明摘要和连续转换路径必须彼此一致")
    void rejectsContradictorySemanticsOnWrite() {
        Target target = sampleLock().targets().get(0);
        Proof badProof = new Proof("other", target.mapping().provenance().sourceUri(), "rev-b", DIGEST,
                "parser", 1, List.of("evidence"));
        Mapping badMapping = new Mapping(target.mapping().selection(), target.mapping().sourceUri(), badProof,
                target.mapping().capabilities(), target.mapping().transformationPath());
        MappingLockException uriError = assertThrows(MappingLockException.class, () -> MappingLockCodec.write(
                new MappingLock(sampleLock().database(), List.of(new Target(target.recordId(), target.minecraftVersion(),
                        target.loader(), target.loaderVersion(), target.backend(), target.toolchainProfile(), target.status(), badMapping)))));
        assertEquals("AICL-LOCK-FORMAT", uriError.code(), "来源逻辑 URI 矛盾应报告格式错误");

        Mapping digestMapping = new Mapping(target.mapping().selection(), target.mapping().sourceUri(),
                new Proof("forge", target.mapping().provenance().sourceUri(), "rev-b", DIGEST, "parser", 1, List.of("evidence")),
                target.mapping().capabilities(), target.mapping().transformationPath());
        MappingLockException digestError = assertThrows(MappingLockException.class, () -> MappingLockCodec.write(
                new MappingLock(sampleLock().database(), List.of(new Target(target.recordId(), target.minecraftVersion(),
                        target.loader(), target.loaderVersion(), target.backend(), target.toolchainProfile(), target.status(), digestMapping)))));
        assertEquals("AICL-LOCK-FORMAT", digestError.code(), "证明摘要不一致应报告格式错误");

        MappingTransformationStep broken = new MappingTransformationStep("broken", "named", "srg", "tool", "1");
        MappingLock badPathLock = new MappingLock(sampleLock().database(), List.of(new Target(
                target.recordId(), target.minecraftVersion(), target.loader(), target.loaderVersion(), target.backend(),
                target.toolchainProfile(), target.status(), new Mapping(target.mapping().selection(), target.mapping().sourceUri(),
                        target.mapping().provenance(), target.mapping().capabilities(), List.of(broken)))));
        MappingLockException pathError = assertThrows(MappingLockException.class, () -> MappingLockCodec.write(badPathLock));
        assertEquals("AICL-LOCK-FORMAT", pathError.code(), "转换路径不连续应报告格式错误");
    }

    @Test
    @DisplayName("文件 URI、嵌入绝对路径和 UUID 应拒绝，普通稳定标识 workspace-tool 应允许")
    void rejectsMachineIdentityButAllowsStableWords() {
        Target target = sampleLock().targets().get(0);
        Proof pathProof = new Proof("fabric", target.mapping().provenance().sourceUri(), "rev-a", CONTENT_DIGEST,
                "parser-1", 1, List.of("cache=/tmp/secret"));
        MappingLock badPathLock = new MappingLock(sampleLock().database(), List.of(new Target(
                target.recordId(), target.minecraftVersion(), target.loader(), target.loaderVersion(), target.backend(),
                target.toolchainProfile(), target.status(), new Mapping(target.mapping().selection(), target.mapping().sourceUri(),
                        pathProof, target.mapping().capabilities(), target.mapping().transformationPath()))));
        MappingLockException pathError = assertThrows(MappingLockException.class, () -> MappingLockCodec.write(badPathLock));
        assertEquals("AICL-LOCK-FORMAT", pathError.code(), "证明文本中的绝对路径应拒绝");

        Proof fileProof = new Proof("fabric", "file:/tmp/mapping.tiny", "rev-a", CONTENT_DIGEST,
                "parser-1", 1, List.of("evidence"));
        MappingLockException fileError = assertThrows(MappingLockException.class, () -> MappingLockCodec.write(
                new MappingLock(sampleLock().database(), List.of(new Target(target.recordId(), target.minecraftVersion(),
                        target.loader(), target.loaderVersion(), target.backend(), target.toolchainProfile(), target.status(),
                        new Mapping(target.mapping().selection(), "file:/tmp/mapping.tiny", fileProof,
                                target.mapping().capabilities(), target.mapping().transformationPath()))))));
        assertEquals("AICL-LOCK-FORMAT", fileError.code(), "file URI 不得持久化");

        Proof stableProof = new Proof("workspace-tool", "fixture://provider-a/workspace-tool", "rev-a", CONTENT_DIGEST,
                "parser-1", 1, List.of("workspace-tool"));
        Mapping stableMapping = new Mapping(target.mapping().selection(), "fixture://provider-a/workspace-tool", stableProof,
                target.mapping().capabilities(), target.mapping().transformationPath());
        MappingLock stable = new MappingLock(sampleLock().database(), List.of(new Target(target.recordId(), target.minecraftVersion(),
                target.loader(), target.loaderVersion(), target.backend(), target.toolchainProfile(), target.status(), stableMapping)));
        assertArrayEquals(MappingLockCodec.write(stable), MappingLockCodec.write(stable), "合法稳定标识应可持久化");

        Proof uuidProof = new Proof("fabric", target.mapping().provenance().sourceUri(),
                "run-123e4567-e89b-12d3-a456-426614174000", CONTENT_DIGEST, "parser-1", 1, List.of("evidence"));
        MappingLock uuidLock = new MappingLock(sampleLock().database(), List.of(new Target(
                target.recordId(), target.minecraftVersion(), target.loader(), target.loaderVersion(), target.backend(),
                target.toolchainProfile(), target.status(), new Mapping(target.mapping().selection(), target.mapping().sourceUri(),
                        uuidProof, target.mapping().capabilities(), target.mapping().transformationPath()))));
        MappingLockException uuidError = assertThrows(MappingLockException.class, () -> MappingLockCodec.write(uuidLock));
        assertEquals("AICL-LOCK-FORMAT", uuidError.code(), "调用级 UUID 不得持久化");
    }

    @Test
    @DisplayName("重复目标、非 fixture 来源和机器路径应在写入时拒绝")
    void rejectsUnsafeValuesOnWrite() {
        Target target = sampleLock().targets().get(0);
        MappingLock duplicate = new MappingLock(sampleLock().database(), List.of(target, target));
        MappingLockException duplicateError = assertThrows(MappingLockException.class, () -> MappingLockCodec.write(duplicate));
        assertEquals("AICL-LOCK-TARGET", duplicateError.code(), "重复目标应报告目标错误");

        Mapping unsafeMapping = new Mapping(
                target.mapping().selection(),
                "/home/user/workspace/mapping.tiny",
                target.mapping().provenance(),
                target.mapping().capabilities(),
                target.mapping().transformationPath());
        MappingLock unsafe = new MappingLock(
                sampleLock().database(),
                List.of(new Target(target.recordId(), target.minecraftVersion(), target.loader(), target.loaderVersion(),
                        target.backend(), target.toolchainProfile(), target.status(), unsafeMapping)));
        MappingLockException unsafeError = assertThrows(MappingLockException.class, () -> MappingLockCodec.write(unsafe));
        assertEquals("AICL-LOCK-FORMAT", unsafeError.code(), "来源地址必须保持 fixture 逻辑地址");
    }

    @Test
    @DisplayName("锁证明拒绝路径而不剔除文本，逻辑来源允许下划线与波浪号")
    void lockProofPathBoundariesArePreserved() {
        List<String> allowed = List.of("根=\\\\host\\share", "根\u2003/tmp", "证据 path/entry");
        byte[] canonical = MappingLockCodec.write(withEvidence(allowed));
        assertArrayEquals(canonical, MappingLockCodec.write(MappingLockCodec.read(canonical)));
        Mapping mapping = MappingLockCodec.read(canonical).targets().get(0).mapping();
        assertEquals("fixture://provider_a~/stable", mapping.sourceUri());
        assertEquals(allowed.stream().sorted().toList(), mapping.provenance().evidence());
        for (String value : List.of("根=//host/share", "根=C:/tmp", "根=Z:\\tmp", "证据\t/tmp", "FILE:relative")) {
            MappingLockException error = assertThrows(MappingLockException.class,
                    () -> MappingLockCodec.write(withEvidence(List.of(value))), value);
            assertEquals("AICL-LOCK-FORMAT", error.code());
            assertEquals("$.targets[record-fabric].mapping.provenance.evidence", error.fieldPath());
        }
    }

    private static MappingLock withEvidence(List<String> evidence) {
        MappingLock original = sampleLock();
        Target target = original.targets().get(0);
        String uri = "fixture://provider_a~/stable";
        Proof proof = new Proof("stable", uri, "rev-a", CONTENT_DIGEST, "parser-1", 1, evidence);
        MappingSelection oldSelection = target.mapping().selection();
        var selection = new MappingSelection("provider_a~", oldSelection.mappingVersion(), oldSelection.sourceNamespace(),
                oldSelection.targetNamespace(), oldSelection.contentSha256());
        var replacement = new Mapping(selection, uri, proof, target.mapping().capabilities(), target.mapping().transformationPath());
        return new MappingLock(original.database(), List.of(new Target(target.recordId(), target.minecraftVersion(),
                target.loader(), target.loaderVersion(), target.backend(), target.toolchainProfile(), target.status(), replacement)));
    }

    private static void assertCode(String code, String text) {
        assertCode(code, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertCode(String code, byte[] bytes) {
        MappingLockException exception = assertThrows(
                MappingLockException.class,
                () -> MappingLockCodec.read(bytes));
        assertEquals(code, exception.code(), "错误分类必须稳定");
    }

    private static byte[] resource(String name) {
        try {
            return MappingLockCodecTest.class.getResourceAsStream("/golden/" + name).readAllBytes();
        } catch (Exception exception) {
            throw new AssertionError("无法读取金样资源", exception);
        }
    }

    private static String digestValue(String text) {
        int start = text.indexOf("\"lockSha256\":\"") + "\"lockSha256\":\"".length();
        return text.substring(start, start + 64);
    }

    private static MappingLock sampleLock() {
        MappingSelection fabricSelection = new MappingSelection("provider-a", "fixture-mapping-v2", "official", "named", CONTENT_DIGEST);
        MappingSelection forgeSelection = new MappingSelection("provider-b", "fixture-mapping-v1", "official", "intermediary", CONTENT_DIGEST);
        MappingTransformationStep firstStep = new MappingTransformationStep("first", "official", "intermediary", "tool-a", "1");
        MappingTransformationStep secondStep = new MappingTransformationStep("second", "intermediary", "named", "tool-b", "2");
        Proof fabricProof = new Proof("fabric", "fixture://provider-a/fabric", "fixture-revision-a", CONTENT_DIGEST,
                "fixture-parser-1", 1, List.of("z-evidence", "a-evidence", "a-evidence"));
        Proof forgeProof = new Proof("forge", "fixture://provider-b/forge", "fixture-revision-b", CONTENT_DIGEST,
                "fixture-parser-2", 1, List.of("forge-evidence"));
        Mapping fabricMapping = new Mapping(fabricSelection, "fixture://provider-a/fabric", fabricProof,
                List.of("zeta", "alpha", "alpha"), List.of(firstStep, secondStep));
        Mapping forgeMapping = new Mapping(forgeSelection, "fixture://provider-b/forge", forgeProof,
                List.of("forge"), List.of(firstStep));
        Target fabric = new Target("record-fabric", "synthetic-minecraft", "fabric", "fixture-loader", "fixture-backend", "fixture-profile",
                "unverified", fabricMapping);
        Target forge = new Target("record-forge", "synthetic-minecraft", "forge", null, null, "fixture-profile", "preview", forgeMapping);
        return new MappingLock(new Database(1, "snapshot-1", DIGEST), List.of(forge, fabric));
    }
}
