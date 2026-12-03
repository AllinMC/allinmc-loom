package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingErrorCode;
import cn.allinmc.loom.model.MappingException;
import cn.allinmc.loom.model.MappingRequest;
import cn.allinmc.loom.model.MappingResolution;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("FR-10B-2D Fabric Intermediary/Yarn Provider")
class FabricMappingProviderTest {
    private static final URI INTERMEDIARY_META = URI.create(
            "https://meta.fabricmc.net/v2/versions/intermediary/1.21.11");
    private static final URI YARN_META = URI.create("https://meta.fabricmc.net/v2/versions/yarn/1.21.11");
    private static final byte[] INTERMEDIARY_BYTES = tiny("official", "intermediary");
    private static final byte[] YARN_BYTES = tiny("intermediary", "named");

    @Test
    @DisplayName("Intermediary Provider 应从稳定 Meta 坐标下载并返回实际摘要")
    void resolvesIntermediaryFromStableMeta() {
        URI artifact = URI.create(
                "https://maven.fabricmc.net/net/fabricmc/intermediary/1.21.11/intermediary-1.21.11.jar");
        FakeTransport transport = new FakeTransport()
                .response(INTERMEDIARY_META, """
                        [{"version":"1.21.11","gameVersion":"1.21.11","stable":true,
                        "maven":"net.fabricmc:intermediary:1.21.11"}]
                        """)
                .response(artifact, INTERMEDIARY_BYTES)
                .response(sidecar(artifact), sidecarBytes(INTERMEDIARY_BYTES));

        MappingResolution resolution = provider(transport, "fabric-intermediary")
                .resolve(request("official", "intermediary", "fabric-intermediary"));

        assertEquals("1.21.11", resolution.candidate().selection().mappingVersion());
        assertEquals(ChecksumVerifier.sha256(INTERMEDIARY_BYTES),
                resolution.candidate().selection().contentSha256());
        assertTrue(resolution.candidate().provenance().evidence().contains(INTERMEDIARY_META.toString()),
                "候选来源证明应包含 Meta 逻辑身份");
        assertTrue(resolution.candidate().provenance().evidence().contains(sidecar(artifact).toString()),
                "候选来源证明应包含 sidecar 逻辑身份");
    }

    @Test
    @DisplayName("Yarn Provider 应从稳定响应选择精确 build 且不固化 latest")
    void resolvesYarnBuildFromStableMeta() {
        URI artifact = URI.create(
                "https://maven.fabricmc.net/net/fabricmc/yarn/1.21.11+build.2/yarn-1.21.11+build.2-v2.jar");
        FakeTransport transport = new FakeTransport()
                .response(YARN_META, """
                        [{"version":"latest","gameVersion":"1.21.11","stable":true,
                        "maven":"net.fabricmc:yarn:latest:v2"},
                        {"version":"1.21.11+build.2","gameVersion":"1.21.11","stable":true,
                        "maven":"net.fabricmc:yarn:1.21.11+build.2:v2"}]
                        """)
                .response(artifact, YARN_BYTES)
                .response(sidecar(artifact), sidecarBytes(YARN_BYTES));

        MappingResolution resolution = provider(transport, "fabric-yarn")
                .resolve(request("intermediary", "named", "fabric-yarn"));

        assertEquals("1.21.11+build.2", resolution.candidate().selection().mappingVersion());
        assertEquals("fabric-yarn", resolution.candidate().selection().providerId());
        assertEquals("mapping-header", resolution.candidate().transformationPath().get(0).toolId());
    }

    @Test
    @DisplayName("映射 Maven 坐标保留既有分组、构件和版号的 URI 原始路径")
    void keepsRawMavenCoordinatePath() {
        URI artifact = URI.create("https://maven.fabricmc.net/net/fabric_mc/artifact_+/1.21.11/artifact_+-1.21.11.jar");
        FakeTransport transport = new FakeTransport()
                .response(INTERMEDIARY_META, """
                        [{"version":"1.21.11","gameVersion":"1.21.11","stable":true,
                        "maven":"net.fabric_mc:artifact_+:1.21.11"}]
                        """)
                .response(artifact, INTERMEDIARY_BYTES)
                .response(sidecar(artifact), sidecarBytes(INTERMEDIARY_BYTES));
        var resolution = provider(transport, "fabric-intermediary")
                .resolve(request("official", "intermediary", "fabric-intermediary"));
        assertTrue(transport.requests().contains(artifact), "点分组变为路径段，加号保留原字面值");
        assertTrue(resolution.candidate().provenance().evidence().contains(artifact.toString()), "来源字面值须保留");
    }

    @Test
    @DisplayName("请求 latest 应在支持性边界稳定拒绝")
    void rejectsLatestRequest() {
        FakeTransport transport = new FakeTransport();
        MappingRequest request = new MappingRequest(
                target(), "intermediary", "named", List.of("fabric-yarn"), null, List.of("tiny-v2"),
                Map.of("mappingVersion", "latest"));

        assertTrue(!provider(transport, "fabric-yarn").supports(request).supported());
        MappingException exception = assertThrows(
                MappingException.class, () -> provider(transport, "fabric-yarn").resolve(request));
        assertEquals(MappingErrorCode.NOT_SUPPORTED, exception.errorCode());
        assertEquals("options.mappingVersion", exception.fieldPath());
        assertTrue(transport.requests().isEmpty(), "拒绝 latest 不应访问网络");
    }

    @Test
    @DisplayName("旁车摘要失配必须优先返回稳定 CHECKSUM_MISMATCH")
    void rejectsSidecarMismatch() {
        URI artifact = URI.create(
                "https://maven.fabricmc.net/net/fabricmc/intermediary/1.21.11/intermediary-1.21.11.jar");
        FakeTransport transport = new FakeTransport()
                .response(INTERMEDIARY_META, """
                        [{"version":"1.21.11","gameVersion":"1.21.11","stable":true,
                        "maven":"net.fabricmc:intermediary:1.21.11"}]
                        """)
                .response(artifact, INTERMEDIARY_BYTES)
                .response(sidecar(artifact), sidecarBytes(tiny("official", "named")));

        MappingException exception = assertThrows(
                MappingException.class,
                () -> provider(transport, "fabric-intermediary")
                        .resolve(request("official", "intermediary", "fabric-intermediary")));
        assertEquals(MappingErrorCode.CHECKSUM_MISMATCH, exception.errorCode());
        assertEquals("sidecar.contentSha256", exception.fieldPath());
    }

    @Test
    @DisplayName("实际 Tiny header 方向失配必须拒绝候选")
    void rejectsNamespaceMismatch() {
        URI artifact = URI.create(
                "https://maven.fabricmc.net/net/fabricmc/intermediary/1.21.11/intermediary-1.21.11.jar");
        FakeTransport transport = new FakeTransport()
                .response(INTERMEDIARY_META, """
                        [{"version":"1.21.11","gameVersion":"1.21.11","stable":true,
                        "maven":"net.fabricmc:intermediary:1.21.11"}]
                        """)
                .response(artifact, tiny("intermediary", "official"))
                .response(sidecar(artifact), sidecarBytes(tiny("intermediary", "official")));

        MappingException exception = assertThrows(
                MappingException.class,
                () -> provider(transport, "fabric-intermediary")
                        .resolve(request("official", "intermediary", "fabric-intermediary")));
        assertEquals(MappingErrorCode.CANDIDATE_INVALID, exception.errorCode());
        assertEquals("candidate.namespaceHeader", exception.fieldPath());
    }

    private static FabricMappingProvider provider(FakeTransport transport, String providerId) {
        return new FabricMappingProvider(
                transport, new FabricArtifactDownloader(transport, 1024 * 1024), providerId);
    }

    private static MappingRequest request(String source, String target, String provider) {
        return new MappingRequest(target(), source, target, List.of(provider), null, List.of("tiny-v2"), Map.of());
    }

    private static LoomTarget target() {
        return new LoomTarget("1.21.11", LoaderId.FABRIC);
    }

    private static byte[] tiny(String source, String target) {
        return ("tiny\t2\t0\t" + source + "\t" + target + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static URI sidecar(URI artifact) {
        return URI.create(artifact + ".sha256");
    }

    private static byte[] sidecarBytes(byte[] bytes) {
        return (ChecksumVerifier.sha256(bytes) + "  mapping.jar\n").getBytes(StandardCharsets.US_ASCII);
    }

    private static final class FakeTransport implements FabricExecutionTransport {
        private final Map<URI, FabricTransportResponse> responses = new HashMap<>();
        private final List<URI> requests = new java.util.ArrayList<>();

        FakeTransport response(URI uri, String body) {
            return response(uri, body.getBytes(StandardCharsets.UTF_8));
        }

        FakeTransport response(URI uri, byte[] body) {
            responses.put(uri, FabricTransportResponse.ok(body));
            return this;
        }

        @Override
        public FabricTransportResponse execute(URI uri) {
            requests.add(uri);
            FabricTransportResponse response = responses.get(uri);
            return response == null ? FabricTransportResponse.status(404) : response;
        }

        List<URI> requests() {
            return List.copyOf(requests);
        }
    }
}
