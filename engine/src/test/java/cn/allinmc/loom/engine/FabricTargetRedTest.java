package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.BackendResolution;
import cn.allinmc.loom.model.BackendStep;
import cn.allinmc.loom.model.FabricBuildResult;
import cn.allinmc.loom.model.FabricMetaMetadata;
import cn.allinmc.loom.model.FabricTarget;
import cn.allinmc.loom.model.FabricTargetRequest;
import cn.allinmc.loom.model.MappingProviderBinding;
import cn.allinmc.loom.model.OfficialMetadata;
import cn.allinmc.loom.model.RemapDecision;
import cn.allinmc.loom.model.ToolchainDescriptor;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("FR-10B Fabric 1.21.11 真实目标红测")
class FabricTargetRedTest {
    private static final String MINECRAFT_VERSION = "1.21.11";
    private static final String LOADER_VERSION = "0.20.1";
    private static final FabricTarget TARGET = new FabricTarget(MINECRAFT_VERSION, LOADER_VERSION);

    @Test
    @DisplayName("官方 Mojang fixture 应锁定 release、Java 21、client/server 构件及摘要")
    void officialMetadataFixtureParsesPinnedRelease() {
        OfficialMetadata metadata = new FabricMetadataLoader().loadOfficial(
                MINECRAFT_VERSION, fixture("official-mojang-1.21.11.json"));

        assertEquals(MINECRAFT_VERSION, metadata.versionId(), "官方版本 ID 必须固定为 1.21.11");
        assertEquals("release", metadata.type(), "官方版本类型必须是 release");
        assertEquals("2025-12-09T00:00:00+00:00", metadata.releaseTime(), "releaseTime 必须保留并可验证");
        assertEquals(21, metadata.javaMajor(), "官方运行时 Java 必须是 21");
        assertEquals("com.mojang:minecraft:1.21.11:client", metadata.clientArtifact().coordinate(),
                "client 构件坐标必须绑定目标版本");
        assertEquals(286489424, metadata.clientArtifact().size(), "client 构件大小必须来自 fixture 声明");
        assertEquals("8d7f5f4a5f7a2f6f0b7f1b1b1a9d0f6b5c7a2b1c", metadata.clientArtifact().sha1(),
                "client 构件摘要必须保留 SHA-1");
        assertEquals("https://piston-data.mojang.com/v1/objects/fixture-client-1.21.11/client.jar",
                metadata.clientArtifact().url(), "client 构件 URL 必须保留");
        assertEquals("com.mojang:minecraft:1.21.11:server", metadata.serverArtifact().coordinate(),
                "server 构件坐标必须绑定目标版本");
        assertEquals(52345678, metadata.serverArtifact().size(), "server 构件大小必须来自 fixture 声明");
        assertEquals("1f4e9a8b7c6d5e4f3a2b19081716151413121110", metadata.serverArtifact().sha1(),
                "server 构件摘要必须保留 SHA-1");
        assertEquals("https://piston-data.mojang.com/v1/objects/fixture-server-1.21.11/server.jar",
                metadata.serverArtifact().url(), "server 构件 URL 必须保留");
        assertTrue(metadata.provenance().sourceUri().contains("piston-meta.mojang.com"),
                "官方 provenance 必须指向 Mojang 来源");
    }

    @ParameterizedTest(name = "{0} fixture 应稳定拒绝")
    @ValueSource(strings = {
        "official-mojang-missing-field.json",
        "official-mojang-invalid-sha1.json",
        "official-mojang-invalid-release-time.json",
        "official-mojang-invalid-url.json",
        "official-mojang-version-mismatch.json",
        "official-mojang-latest-drift.json"
    })
    @DisplayName("官方元数据字段缺失、摘要格式、版本不匹配和 latest 漂移都必须稳定失败")
    void officialMetadataInvalidFixturesFailDeterministically(String fixtureName) {
        IllegalArgumentException first = assertThrows(IllegalArgumentException.class,
                () -> new FabricMetadataLoader().loadOfficial(MINECRAFT_VERSION, fixture(fixtureName)));
        IllegalArgumentException second = assertThrows(IllegalArgumentException.class,
                () -> new FabricMetadataLoader().loadOfficial(MINECRAFT_VERSION, fixture(fixtureName)));

        assertEquals(first.getMessage(), second.getMessage(), "同一坏 fixture 的诊断必须稳定");
        assertTrue(first.getMessage().contains("AICL-FABRIC-METADATA"), "诊断必须带 Fabric 元数据稳定错误码");
        assertFalse(first.getMessage().contains("latest"), "失败诊断不得暗示回退 latest");
    }

    @Test
    @DisplayName("官方版本解析不得读取 latest 或本地任意版本替代请求")
    void officialMetadataNeverFloatsToLatest() {
        OfficialMetadata metadata = new FabricMetadataLoader().loadOfficial(
                MINECRAFT_VERSION, fixture("official-mojang-1.21.11.json"));

        assertEquals(MINECRAFT_VERSION, metadata.versionId(), "请求 1.21.11 时不得解析成 latest 版本");
        assertFalse(metadata.versionId().equals("latest"), "官方目标身份不得漂移为 latest");
    }

    @Test
    @DisplayName("Fabric Meta fixture 应精确绑定 Loader、Intermediary、launcher 主类和库")
    void fabricMetaFixtureParsesPinnedLoaderAndIntermediary() {
        FabricMetaMetadata metadata = new FabricMetadataLoader().loadFabricMeta(
                TARGET, fixture("fabric-meta-1.21.11.json"));

        assertEquals(MINECRAFT_VERSION, metadata.minecraftVersion(), "Fabric Meta Minecraft 版本必须匹配请求");
        assertEquals(LOADER_VERSION, metadata.loaderVersion(), "Fabric Loader 版本必须精确为 0.20.1");
        assertEquals("stable", metadata.loaderChannel(), "Fabric Loader 必须是 stable");
        assertEquals("net.fabricmc:fabric-loader:0.20.1", metadata.loaderArtifact().coordinate(),
                "Loader 坐标必须精确绑定");
        assertEquals("net.fabricmc:intermediary:1.21.11", metadata.intermediary().coordinate(),
                "Intermediary 坐标必须精确绑定 Minecraft 版本");
        assertEquals("stable", metadata.intermediary().channel(), "Intermediary 必须是 stable");
        assertFalse(metadata.intermediary().coordinate().contains("placeholder"),
                "不得接受占位 intermediary");
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient", metadata.launcher().clientMainClass(),
                "launcher client 主类必须来自 metadata");
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotServer", metadata.launcher().serverMainClass(),
                "launcher server 主类必须来自 metadata");
        assertTrue(metadata.launcher().libraries().stream().anyMatch(library ->
                library.coordinate().equals("net.fabricmc:fabric-loader:0.20.1")
                        && library.size() == 1684321
                        && library.sha1().equals("aabbccddeeff00112233445566778899aabbccdd")
                        && library.url().equals("https://maven.fabricmc.net/")),
                "launcher libraries 必须保留绑定后的 Loader URL、大小和 SHA-1");
        assertTrue(metadata.launcher().libraries().stream().anyMatch(library ->
                library.coordinate().equals("net.fabricmc:intermediary:1.21.11")
                        && library.size() == 1234567
                        && library.sha1().equals("00112233445566778899aabbccddeeff00112233")
                        && library.url().equals("https://maven.fabricmc.net/")),
                "launcher libraries 必须保留绑定后的 Intermediary URL、大小和 SHA-1");
        assertEquals(1684321, metadata.loaderArtifact().size(), "Loader 构件大小必须来自绑定库");
        assertEquals("aabbccddeeff00112233445566778899aabbccdd", metadata.loaderArtifact().sha1(),
                "Loader 构件摘要必须来自绑定库");
        assertEquals(1234567, metadata.intermediary().size(), "Intermediary 构件大小必须来自绑定库");
        assertEquals("00112233445566778899aabbccddeeff00112233", metadata.intermediary().sha1(),
                "Intermediary 构件摘要必须来自绑定库");
        assertEquals("https://meta.fabricmc.net", metadata.provenance().sourceUri(),
                "Fabric Meta provenance 来源必须固定");
    }

    @ParameterizedTest(name = "{0} Fabric Meta fixture 应稳定拒绝")
    @ValueSource(strings = {
        "fabric-meta-loader-mismatch.json",
        "fabric-meta-unstable.json",
        "fabric-meta-placeholder-intermediary.json",
        "fabric-meta-invalid-provenance.json",
        "fabric-meta-missing-intermediary.json",
        "fabric-meta-version-drift.json"
    })
    @DisplayName("Fabric Meta 版本漂移、unstable 和占位 intermediary 必须拒绝")
    void fabricMetaInvalidFixturesFailDeterministically(String fixtureName) {
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> new FabricMetadataLoader().loadFabricMeta(TARGET, fixture(fixtureName)));

        assertTrue(exception.getMessage().contains("AICL-FABRIC-META"), "诊断必须带 Fabric Meta 稳定错误码");
        assertFalse(exception.getMessage().contains("fallback"), "Fabric Meta 失败不得隐式回退其他版本");
    }

    @Test
    @DisplayName("Java 21 runtime 或 toolchain 不满足时应返回 BACKEND-TOOLCHAIN-MISSING 且保留四角色身份")
    void missingJava21ProducesStableToolchainDiagnostic() {
        ToolchainDescriptor unavailable = new ToolchainDescriptor(
                17, 17, 17, 20, "gradle-host-17", "compiler-17", "worker-17", "runtime-20");
        FabricTargetRequest request = new FabricTargetRequest(
                TARGET, fixture("official-mojang-1.21.11.json"), fixture("fabric-meta-1.21.11.json"), unavailable);

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> new FabricTargetResolver().resolve(request));

        assertTrue(exception.getMessage().contains("AICL-BACKEND-TOOLCHAIN-MISSING"),
                "Java 21 不满足时必须返回稳定工具链错误");
        assertTrue(exception.getMessage().contains("gradle-host-17"), "诊断应保留 host 身份");
        assertTrue(exception.getMessage().contains("compiler-17"), "诊断应保留 compiler 身份");
        assertTrue(exception.getMessage().contains("worker-17"), "诊断应保留 worker 身份");
        assertTrue(exception.getMessage().contains("runtime-20"), "诊断应保留 runtime 身份");
    }

    @Test
    @DisplayName("非 1.21.11 与 0.20.1 目标必须稳定拒绝且不生成误导 evidence")
    void targetDriftIsRejectedBeforeEvidence() {
        FabricTarget drifted = new FabricTarget("1.21.10", LOADER_VERSION);
        FabricTargetRequest request = new FabricTargetRequest(
                drifted, fixture("official-mojang-1.21.11.json"), fixture("fabric-meta-1.21.11.json"), validToolchain());

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class, () -> new RealFabricBackend().resolve(request));

        assertTrue(exception.getMessage().contains("AICL-BACKEND-UNSUPPORTED"), "目标漂移必须使用稳定拒绝诊断");
        assertTrue(exception.getMessage().contains("fieldPath=/target"), "目标漂移诊断必须保留逻辑 fieldPath");
    }

    @Test
    @DisplayName("Fabric backend 应生成 metadata 到 manifest/artifact 的 typed steps")
    void realFabricBackendCreatesTypedSteps() {
        BackendResolution resolution = new RealFabricBackend().resolve(
                new FabricTargetRequest(TARGET, fixture("official-mojang-1.21.11.json"),
                        fixture("fabric-meta-1.21.11.json"),
                        new ToolchainDescriptor(17, 21, 21, 21,
                                "gradle-host-17", "compiler-21", "worker-21", "runtime-21")));

        assertEquals(List.of(
                "metadata", "game-artifact", "mappings", "compile", "remap-decision", "package", "manifest", "artifact"),
                resolution.steps().stream().map(BackendStep::id).toList(),
                "真实 Fabric backend 步骤必须保持稳定拓扑");
        assertTrue(resolution.steps().stream().anyMatch(step -> step.id().equals("remap-decision")),
                "remap decision 必须是显式 typed step");
        assertTrue(resolution.evidence().stream().anyMatch(value -> value.contains("1.21.11")),
                "backend evidence 必须保留目标身份");
    }

    @Test
    @DisplayName("mappings 明确要求时 remap required 是合法决策")
    void remapRequiredDecisionIsAccepted() {
        BackendResolution resolution = new RealFabricBackend().resolve(
                FabricTargetRequest.withMapping(TARGET, fixture("official-mojang-1.21.11.json"),
                        fixture("fabric-meta-1.21.11.json"),
                        validToolchain(),
                        MappingProviderBinding.intermediary("1.21.11", "sha256:fixture-intermediary")));

        assertEquals(RemapDecision.REQUIRED, resolution.remapDecision(), "Intermediary 到 named 的转换应要求 remap");
    }

    @Test
    @DisplayName("已有目标命名空间证据时 remap 不需要也是合法决策")
    void remapNotRequiredDecisionIsAccepted() {
        BackendResolution resolution = new RealFabricBackend().resolve(
                FabricTargetRequest.withMapping(TARGET, fixture("official-mojang-1.21.11.json"),
                        fixture("fabric-meta-1.21.11.json"),
                        validToolchain(),
                        MappingProviderBinding.namedRuntime("1.21.11", "sha256:fixture-named")));

        assertEquals(RemapDecision.NOT_REQUIRED, resolution.remapDecision(), "已有目标命名空间时可跳过 remap");
    }

    @ParameterizedTest(name = "{0} 映射输入应拒绝")
    @ValueSource(strings = {"missing-provider", "missing-checksum", "mismatched-checksum", "mismatched-version"})
    @DisplayName("mapping provider、checksum 和版本缺失或失配不得进入真实构建")
    void mappingProvenanceMismatchIsRejected(String mappingCase) {
        FabricTargetRequest request = FabricTargetRequest.invalidMappingCase(
                TARGET, mappingCase, fixture("official-mojang-1.21.11.json"), fixture("fabric-meta-1.21.11.json"));

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> new FabricTargetResolver().resolve(request));

        assertTrue(exception.getMessage().contains("AICL-MAPPING"), "映射拒绝必须带稳定映射错误码");
    }

    @Test
    @DisplayName("fixture 边界必须不联网、不读任意文件且不启动进程")
    void fixtureBoundaryDoesNotUseNetworkFilesOrProcesses() {
        assertNotNull(FabricMetadataLoader.class, "Fabric metadata loader 必须是可测试的纯 fixture 边界");
        assertNotNull(RealFabricBackend.class, "Fabric backend 必须是纯值解析边界");
        assertTrue(FabricTargetResolver.boundaryTypes().stream().noneMatch(type ->
                type.getName().startsWith("java.net")
                        || type.getName().equals("java.nio.file.Path")
                        || type.getName().equals("java.lang.ProcessBuilder")),
                "fixture 解析边界不得暴露网络、任意文件或外部进程类型");
    }

    @Test
    @DisplayName("任一步骤失败都不得发布成功 COMMITTED 清单或构件结果")
    void failedBuildDoesNotCommitManifestOrArtifact() {
        FabricBuildResult result = new RealFabricBackend().executeFixture(
                FabricTargetRequest.invalidMappingCase(
                        TARGET, "mismatched-checksum", fixture("official-mojang-1.21.11.json"),
                        fixture("fabric-meta-1.21.11.json")));

        assertFalse(result.success(), "失败目标不得报告成功");
        assertFalse(result.manifest().isCommitted(), "失败目标不得生成 COMMITTED 清单");
        assertTrue(result.artifact().isEmpty(), "失败目标不得返回构件结果");
    }

    @Test
    @DisplayName("fixture 解析成功只能标记 FIXTURE_ONLY/UNVERIFIED，不得提交清单或构件")
    void successfulFixtureRemainsUnverified() {
        FabricBuildResult result = new RealFabricBackend().executeFixture(
                new FabricTargetRequest(
                        TARGET,
                        fixture("official-mojang-1.21.11.json"),
                        fixture("fabric-meta-1.21.11.json"),
                        validToolchain()));

        assertTrue(result.success(), "fixture 解析成功应保留 success 语义");
        assertEquals(FabricBuildResult.Status.FIXTURE_ONLY, result.status(), "fixture 成功必须显式标记 FIXTURE_ONLY");
        assertTrue(result.isUnverified(), "fixture 成功必须标记为未验证");
        assertFalse(result.manifest().isCommitted(), "fixture 成功不得生成 COMMITTED 清单");
        assertTrue(result.artifact().isEmpty(), "fixture 成功不得返回合成构件");
    }

    @Test
    @DisplayName("client/server smoke 能力必须独立声明，不能互相冒充")
    void clientAndServerSmokeCapabilitiesAreIndependent() {
        BackendResolution clientOnly = new RealFabricBackend().resolve(
                FabricTargetRequest.forSmoke(TARGET, Set.of("CLIENT_RUN"), validToolchain()));
        BackendResolution serverOnly = new RealFabricBackend().resolve(
                FabricTargetRequest.forSmoke(TARGET, Set.of("SERVER_RUN"), validToolchain()));

        assertTrue(clientOnly.capabilities().contains("CLIENT_RUN"), "client smoke 必须独立声明");
        assertFalse(clientOnly.capabilities().contains("SERVER_RUN"), "client 通过不得冒充 server smoke");
        assertTrue(serverOnly.capabilities().contains("SERVER_RUN"), "server smoke 必须独立声明");
        assertFalse(serverOnly.capabilities().contains("CLIENT_RUN"), "server 通过不得冒充 client smoke");
    }

    private static ToolchainDescriptor validToolchain() {
        return new ToolchainDescriptor(17, 21, 21, 21,
                "gradle-host-17", "compiler-21", "worker-21", "runtime-21");
    }

    private static InputStream fixture(String name) {
        InputStream stream = FabricTargetRedTest.class.getResourceAsStream("/fixtures/" + name);
        if (stream == null) {
            throw new AssertionError("缺少测试资源: " + name);
        }
        return stream;
    }
}
