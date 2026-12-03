package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.FabricArtifactDigest;
import cn.allinmc.loom.model.FabricCompileRequest;
import cn.allinmc.loom.model.FabricCompileStep;
import cn.allinmc.loom.model.FabricExecutionResult;
import cn.allinmc.loom.model.FabricMappingFacts;
import cn.allinmc.loom.model.FabricNamespaceFacts;
import cn.allinmc.loom.model.FabricOutputDigest;
import cn.allinmc.loom.model.FabricRemapRequest;
import cn.allinmc.loom.model.FabricRemapResult;
import cn.allinmc.loom.model.FabricToolchainIdentity;
import cn.allinmc.loom.model.RemapDecision;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("FR-10B-2E 编译与重映射纯值契约红测")
class FabricCompileRemapRedTest {
    private static final String OVERLAY_DIGEST = "a".repeat(64);
    private static final String GAME_DIGEST = "b".repeat(64);
    private static final String DEPENDENCY_DIGEST = "c".repeat(64);
    private static final String MAPPING_DIGEST = "d".repeat(64);
    private static final String CLASS_OUTPUT_DIGEST = "e".repeat(64);
    private static final String REMAPPED_OUTPUT_DIGEST = "f".repeat(64);

    @Test
    @DisplayName("纯值编译输入的规范身份应绑定 Overlay、构件、映射、四角色 Java、release、classpath、processor 和参数")
    void canonicalIdentityIncludesSemanticFacts() {
        FabricCompileRequest request = validRequest();

        String canonical = request.canonicalIdentity().canonicalText();

        assertTrue(canonical.contains(OVERLAY_DIGEST), "规范身份必须包含 Overlay manifest 摘要");
        assertTrue(canonical.contains(GAME_DIGEST), "规范身份必须包含游戏构件摘要");
        assertTrue(canonical.contains(DEPENDENCY_DIGEST), "规范身份必须包含依赖构件摘要");
        assertTrue(canonical.contains("fabric-yarn"), "规范身份必须包含映射 provider");
        assertTrue(canonical.contains("1.21.11+build.2"), "规范身份必须包含映射版本");
        assertTrue(canonical.contains("intermediary"), "规范身份必须包含映射源命名空间");
        assertTrue(canonical.contains("named"), "规范身份必须包含映射目标命名空间");
        assertTrue(canonical.contains(MAPPING_DIGEST), "规范身份必须包含映射内容摘要");
        assertTrue(canonical.contains("compiler-java-21"), "规范身份必须包含编译 Java 身份");
        assertTrue(canonical.contains("worker-java-21"), "规范身份必须包含 Worker Java 身份");
        assertTrue(canonical.contains("runtime-java-21"), "规范身份必须包含运行时 Java 身份");
        assertTrue(canonical.contains("release=21"), "规范身份必须包含 release");
        assertTrue(canonical.contains("processor-a.jar"), "规范身份必须包含 processor");
        assertTrue(canonical.contains("-parameters"), "规范身份必须包含编译参数");
        assertEquals(64, request.canonicalIdentity().sha256().length(), "规范身份摘要必须是 SHA-256");
    }

    @Test
    @DisplayName("机器绝对路径、PID、时间和调用 ID 不得进入规范身份")
    void canonicalIdentityExcludesMachineFactors() {
        FabricCompileRequest first = validRequest()
                .withMachineContext("/tmp/checkout-a", 101L, "2026-11-20T00:00:00Z", "call-a");
        FabricCompileRequest second = validRequest()
                .withMachineContext("/var/tmp/checkout-b", 202L, "2026-11-21T00:00:00Z", "call-b");

        assertEquals(
                first.canonicalIdentity().sha256(),
                second.canonicalIdentity().sha256(),
                "机器因素变化不得改变规范身份摘要");
        assertFalse(first.canonicalIdentity().canonicalText().contains("/tmp/checkout-a"), "规范身份不得包含绝对路径");
        assertFalse(first.canonicalIdentity().canonicalText().contains("101"), "规范身份不得包含 PID");
        assertFalse(first.canonicalIdentity().canonicalText().contains("2026-11-20"), "规范身份不得包含时间");
        assertFalse(first.canonicalIdentity().canonicalText().contains("call-a"), "规范身份不得包含调用 ID");
    }

    @Test
    @DisplayName("任何语义输入变化都应改变编译输入摘要")
    void semanticInputChangesDigest() {
        FabricCompileRequest base = validRequest();
        List<FabricCompileRequest> variants = List.of(
                base.withOverlayManifestDigest("1".repeat(64)),
                base.withGameArtifact(new FabricArtifactDigest("game", "2".repeat(64))),
                base.withDependencyArtifacts(List.of(new FabricArtifactDigest("dependency", "3".repeat(64)))),
                base.withMappingFacts(new FabricMappingFacts("other-provider", "1", "intermediary", "named", "4".repeat(64))),
                base.withToolchain(new FabricToolchainIdentity("compiler-java-22", "worker-java-21", "runtime-java-21")),
                base.withRelease(22),
                base.withClasspath(List.of(new FabricArtifactDigest("classpath-other", "5".repeat(64)))),
                base.withProcessors(List.of("processor-b.jar")),
                base.withCompilerArguments(List.of("-g")));

        for (FabricCompileRequest variant : variants) {
            assertNotEquals(
                    base.canonicalIdentity().sha256(),
                    variant.canonicalIdentity().sha256(),
                    "语义输入变化必须改变规范身份摘要");
        }
    }

    @Test
    @DisplayName("缺失 compiler、worker、runtime Java、Overlay、classpath 构件或映射事实应稳定失败")
    void missingCompileFactsFailStably() {
        List<FabricCompileRequest> invalidRequests = List.of(
                validRequest().withoutCompilerJava(),
                validRequest().withoutWorkerJava(),
                validRequest().withoutRuntimeJava(),
                validRequest().withoutOverlayManifest(),
                validRequest().withoutClasspathArtifact(),
                validRequest().withoutMappingFacts());

        for (FabricCompileRequest invalid : invalidRequests) {
            FabricCompileException first = assertThrows(
                    FabricCompileException.class,
                    () -> FabricCompileEngine.validate(invalid));
            FabricCompileException second = assertThrows(
                    FabricCompileException.class,
                    () -> FabricCompileEngine.validate(invalid));
            assertEquals("AICL-FABRIC-COMPILE-INPUT-MISSING", first.code(), "缺失输入必须使用稳定错误码");
            assertEquals(first.diagnostic(), second.diagnostic(), "相同缺失输入的诊断必须稳定");
        }
    }

    @Test
    @DisplayName("compile 和 remap 应使用带输入输出摘要的 typed steps")
    void typedCompileAndRemapStepsBindExplicitOutputs() {
        FabricCompileStep compile = FabricCompileStep.compile(
                "compile", OVERLAY_DIGEST, List.of(GAME_DIGEST, DEPENDENCY_DIGEST), CLASS_OUTPUT_DIGEST);
        FabricCompileStep remap = FabricCompileStep.remap(
                "remap", CLASS_OUTPUT_DIGEST, MAPPING_DIGEST, REMAPPED_OUTPUT_DIGEST);

        assertEquals(FabricCompileStep.Type.COMPILE, compile.type(), "编译步骤类型必须明确");
        assertEquals(FabricCompileStep.Type.REMAP, remap.type(), "重映射步骤类型必须明确");
        assertEquals(List.of("compile"), remap.prerequisiteIds(), "重映射必须显式依赖编译");
        assertEquals(CLASS_OUTPUT_DIGEST, remap.inputDigest(), "重映射输入必须绑定编译输出摘要");
        assertEquals(REMAPPED_OUTPUT_DIGEST, remap.outputDigest(), "重映射必须声明输出摘要");
    }

    @Test
    @DisplayName("REQUIRED 和 NOT_REQUIRED remap 决策都必须由实际 namespace facts 证明")
    void remapDecisionRequiresNamespaceFacts() {
        FabricNamespaceFacts sameNamespace = new FabricNamespaceFacts("named", "named", true);
        FabricNamespaceFacts differentNamespace = new FabricNamespaceFacts("intermediary", "named", false);

        FabricRemapRequest notRequired = FabricRemapRequest.from(
                CLASS_OUTPUT_DIGEST, new FabricMappingFacts("none", "none", "named", "named", MAPPING_DIGEST),
                RemapDecision.NOT_REQUIRED, sameNamespace);
        FabricRemapRequest required = FabricRemapRequest.from(
                CLASS_OUTPUT_DIGEST, validRequest().mappingFacts(), RemapDecision.REQUIRED, differentNamespace);

        assertEquals(RemapDecision.NOT_REQUIRED, FabricRemapEngine.decide(notRequired).decision(), "相同命名空间应证明无需 remap");
        assertEquals(RemapDecision.REQUIRED, FabricRemapEngine.decide(required).decision(), "不同命名空间应证明必须 remap");
        assertThrows(
                FabricRemapException.class,
                () -> FabricRemapEngine.decide(required.withNamespaceFacts(sameNamespace)),
                "REQUIRED 与实际命名空间事实冲突时必须失败");
    }

    @Test
    @DisplayName("fake remap adapter 应返回结构化 request/result，并保留工具身份和输出事实")
    void fakeAdapterReturnsStructuredContract() {
        FabricRemapRequest request = FabricRemapRequest.from(
                CLASS_OUTPUT_DIGEST, validRequest().mappingFacts(), RemapDecision.REQUIRED,
                new FabricNamespaceFacts("intermediary", "named", false));
        FabricRemapAdapter adapter = new FakeFabricRemapAdapter(
                "fake-remapper", "fixture-1", REMAPPED_OUTPUT_DIGEST, "named");

        FabricRemapResult result = adapter.remap(request);

        assertEquals("fake-remapper", result.toolIdentity().id(), "结果必须记录 remap 工具身份");
        assertEquals("fixture-1", result.toolIdentity().version(), "结果必须记录 remap 工具版本");
        assertEquals(REMAPPED_OUTPUT_DIGEST, result.output().sha256(), "结果必须记录输出摘要");
        assertEquals("named", result.output().namespace(), "结果必须记录输出命名空间");
        assertEquals(request, result.request(), "结果必须保留结构化输入请求");
    }

    @Test
    @DisplayName("真实 remap 工具未选定时不得把 tiny-remapper 写入工具身份，并应返回稳定 unavailable 诊断")
    void unavailableRemapperProducesStableDiagnostic() {
        FabricRemapRequest request = FabricRemapRequest.from(
                CLASS_OUTPUT_DIGEST, validRequest().mappingFacts(), RemapDecision.REQUIRED,
                new FabricNamespaceFacts("intermediary", "named", false));

        FabricRemapUnavailableException first = assertThrows(
                FabricRemapUnavailableException.class,
                () -> FabricRemapEngine.executeRequired(request));
        FabricRemapUnavailableException second = assertThrows(
                FabricRemapUnavailableException.class,
                () -> FabricRemapEngine.executeRequired(request));

        assertEquals("AICL-FABRIC-REMAP-UNAVAILABLE", first.code(), "未选定 remap 库必须稳定阻塞");
        assertEquals(first.diagnostic(), second.diagnostic(), "unavailable 诊断必须稳定");
        assertFalse(first.diagnostic().contains("tiny-remapper"), "真实工具身份未选定前不得伪造 tiny-remapper");
    }

    @Test
    @DisplayName("编译或重映射输出摘要、命名空间失配时不得返回成功结果")
    void outputFactsMismatchFailsWithoutSuccess() {
        FabricOutputDigest wrongDigest = new FabricOutputDigest("named", "0".repeat(64), 12L);
        FabricOutputDigest wrongNamespace = new FabricOutputDigest("intermediary", REMAPPED_OUTPUT_DIGEST, 12L);

        assertThrows(
                FabricOutputVerificationException.class,
                () -> FabricCompileEngine.verifyOutput(CLASS_OUTPUT_DIGEST, wrongDigest),
                "编译输出摘要失配必须失败");
        assertThrows(
                FabricOutputVerificationException.class,
                () -> FabricRemapEngine.verifyOutput(REMAPPED_OUTPUT_DIGEST, "named", wrongNamespace),
                "重映射输出命名空间失配必须失败");
    }

    @Test
    @DisplayName("编译或重映射失败不得生成 COMMITTED 或部分成功结果")
    void failedExecutionNeverCommitsOrPublishesPartialOutputs() {
        FabricExecutionResult result = FabricCompileEngine.executeForTest(
                validRequest(), FabricRemapRequest.from(
                        CLASS_OUTPUT_DIGEST, validRequest().mappingFacts(), RemapDecision.REQUIRED,
                        new FabricNamespaceFacts("intermediary", "named", false)),
                FabricExecutionResult.failure("AICL-FABRIC-COMPILE-FAILED"));

        assertEquals("FAILED", result.status(), "失败执行必须保留失败状态");
        assertFalse(result.hasCommittedArtifact(), "失败执行不得生成 COMMITTED 构件");
        assertTrue(result.partialOutputs().isEmpty(), "失败执行不得暴露部分结果");
        assertFalse(result.manifestStates().contains("COMMITTED"), "失败执行不得写入 COMMITTED 清单状态");
    }

    private static FabricCompileRequest validRequest() {
        return new FabricCompileRequest(
                OVERLAY_DIGEST,
                new FabricArtifactDigest("game", GAME_DIGEST),
                List.of(new FabricArtifactDigest("dependency", DEPENDENCY_DIGEST)),
                new FabricMappingFacts("fabric-yarn", "1.21.11+build.2", "intermediary", "named", MAPPING_DIGEST),
                new FabricToolchainIdentity("compiler-java-21", "worker-java-21", "runtime-java-21"),
                21,
                List.of(new FabricArtifactDigest("classpath", "1".repeat(64))),
                List.of("processor-a.jar"),
                List.of("-parameters", "-Xlint:all"),
                Map.of("source", "src/main/java"));
    }
}
