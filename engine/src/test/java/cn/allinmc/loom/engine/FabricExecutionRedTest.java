package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("FR-10B-2B/2C Fabric 执行期与下载验证红测")
class FabricExecutionRedTest {
    private static final String MINECRAFT_VERSION = "1.21.11";
    private static final String LOADER_VERSION = "0.20.1";
    private static final URI OFFICIAL_MANIFEST = URI.create(
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    private static final URI OFFICIAL_VERSION_JSON = URI.create(
            "https://piston-meta.mojang.com/v1/packages/version-1.21.11.json");
    private static final URI FABRIC_META = URI.create(
            "https://meta.fabricmc.net/v2/versions/loader/1.21.11/0.20.1");
    private static final URI MOJANG_LIBRARY = URI.create("https://libraries.minecraft.net/example/java/java/1.0/java-1.0.jar");
    private static final byte[] VALID_JAR = validJar();
    private static final String VALID_SHA1 = digest("SHA-1", VALID_JAR);
    private static final String VALID_SHA256 = digest("SHA-256", VALID_JAR);

    @Nested
    @DisplayName("执行期官方来源与元数据边界")
    class MetadataExecutionBoundary {
        @Test
        @DisplayName("Mojang manifest 应解析精确版本 JSON，Fabric Meta 应保留真实响应形状")
        void resolvesExactVersionJsonAndFabricMetaResponseShape() {
            InMemoryFabricTransport transport = new InMemoryFabricTransport()
                    .respond(OFFICIAL_MANIFEST, manifestResponse())
                    .respond(OFFICIAL_VERSION_JSON, officialVersionResponse())
                    .respond(FABRIC_META, fabricMetaResponse());

            FabricExecutionMetadata metadata = new FabricExecutionMetadataLoader(transport)
                    .loadExact(MINECRAFT_VERSION, LOADER_VERSION);

            assertEquals(MINECRAFT_VERSION, metadata.minecraftVersion(), "元数据必须锁定 1.21.11");
            assertEquals("release", metadata.releaseType(), "Minecraft 类型必须是 release");
            assertEquals(21, metadata.javaMajor(), "运行时 Java 必须是 21");
            assertEquals(LOADER_VERSION, metadata.loaderVersion(), "Loader 版本必须是 0.20.1");
            assertEquals("stable", metadata.loaderChannel(), "Loader 必须来自 stable 响应");
            assertEquals("1.21.11", metadata.intermediaryVersion(), "Intermediary 必须绑定目标版本");
            assertEquals(
                    "net.fabricmc.loader.impl.launch.knot.KnotServer",
                    metadata.serverMainClass(),
                    "Fabric Meta launcher 主类必须保留");
            assertEquals(List.of(OFFICIAL_MANIFEST, OFFICIAL_VERSION_JSON, FABRIC_META), transport.requests());
            assertEquals(OFFICIAL_MANIFEST, metadata.manifestUri());
            assertEquals(OFFICIAL_VERSION_JSON, metadata.versionUri());
            assertEquals(FABRIC_META, metadata.fabricMetaUri());
            assertEquals(digest("SHA-256", officialVersionResponse().getBytes(StandardCharsets.UTF_8)), metadata.versionSha256());
            assertEquals(digest("SHA-256", fabricMetaResponse().getBytes(StandardCharsets.UTF_8)), metadata.fabricMetaSha256());
            assertEquals(new FabricArtifactDownloadRequest(URI.create("https://piston-data.mojang.com/client.jar"),
                    VALID_JAR.length, VALID_SHA1, null), metadata.clientArtifact());
            assertEquals(new FabricArtifactDownloadRequest(URI.create("https://piston-data.mojang.com/server.jar"),
                    VALID_JAR.length, VALID_SHA1, null), metadata.serverArtifact());
            assertEquals(URI.create("https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar"),
                    metadata.loaderArtifactUri());
            assertEquals(List.of(
                    new FabricExecutionMetadata.Library("a.example:api:1.0",
                            request("https://maven.fabricmc.net/a/example/api/1.0/api-1.0.jar")),
                    new FabricExecutionMetadata.Library("example.java:java:1.0",
                            new FabricArtifactDownloadRequest(MOJANG_LIBRARY, VALID_JAR.length, VALID_SHA1, null)),
                    new FabricExecutionMetadata.Library("z.example:api:1.0",
                            request("https://maven.fabricmc.net/z/example/api/1.0/api-1.0.jar"))), metadata.compileLibraries());
            assertThrows(UnsupportedOperationException.class, metadata.compileLibraries()::clear);
        }

        @Test
        @DisplayName("官方 manifest 指向的主机必须受控，禁止通过重定向逃逸允许来源")
        void rejectsRedirectOutsideControlledHosts() {
            InMemoryFabricTransport transport = new InMemoryFabricTransport()
                    .redirect(OFFICIAL_MANIFEST, URI.create("https://evil.example/manifest.json"));

            FabricExecutionException exception = assertThrows(
                    FabricExecutionException.class,
                    () -> new FabricExecutionMetadataLoader(transport)
                            .loadExact(MINECRAFT_VERSION, LOADER_VERSION));

            assertEquals("AICL-FABRIC-METADATA-SOURCE", exception.code(), "来源边界必须使用稳定诊断");
            assertTrue(exception.getMessage().contains("redirect"), "来源失败应说明重定向边界");
            assertEquals(List.of(OFFICIAL_MANIFEST), transport.requests(), "禁止跟随越界重定向继续请求");
        }

        @Test
        @DisplayName("非 HTTPS、非官方主机和 latest 版本均不得进入执行期")
        void rejectsUncontrolledUrlsAndLatestFallback() {
            InMemoryFabricTransport transport = new InMemoryFabricTransport()
                    .respond(OFFICIAL_MANIFEST, manifestResponse("http://evil.example/1.21.11.json"));

            FabricExecutionException exception = assertThrows(
                    FabricExecutionException.class,
                    () -> new FabricExecutionMetadataLoader(transport)
                            .loadExact(MINECRAFT_VERSION, LOADER_VERSION));

            assertEquals("AICL-FABRIC-METADATA-SOURCE", exception.code(), "非法 URL 必须稳定失败");
            assertFalse(exception.getMessage().contains("latest"), "失败不得暗示 latest 回退");
            assertEquals(List.of(OFFICIAL_MANIFEST), transport.requests());
        }

        @Test
        @DisplayName("manifest 的版本来源与重定向不能越出已审查的元数据边界")
        void rejectsUnreviewedVersionOriginsAndRedirects() {
            for (String url : List.of(
                    "https://meta.fabricmc.net/version.json",
                    "https://reader@piston-meta.mojang.com/version.json",
                    "https://piston-meta.mojang.com:8443/version.json",
                    "https://piston-meta.mojang.com/version.json?view=full",
                    "https://piston-meta.mojang.com/version.json#release")) {
                InMemoryFabricTransport transport = new InMemoryFabricTransport()
                        .respond(OFFICIAL_MANIFEST, manifestResponse(url));
                assertEquals("AICL-FABRIC-METADATA-SOURCE", assertThrows(FabricExecutionException.class,
                        () -> new FabricExecutionMetadataLoader(transport).loadExact(MINECRAFT_VERSION, LOADER_VERSION)).code());
                assertEquals(List.of(OFFICIAL_MANIFEST), transport.requests());
            }
            InMemoryFabricTransport redirected = new InMemoryFabricTransport()
                    .respond(OFFICIAL_MANIFEST, manifestResponse())
                    .redirect(OFFICIAL_VERSION_JSON, URI.create("https://maven.fabricmc.net/version.json"));
            assertEquals("AICL-FABRIC-METADATA-SOURCE", assertThrows(FabricExecutionException.class,
                    () -> new FabricExecutionMetadataLoader(redirected).loadExact(MINECRAFT_VERSION, LOADER_VERSION)).code());
            assertEquals(List.of(OFFICIAL_MANIFEST, OFFICIAL_VERSION_JSON), redirected.requests());
        }

        @Test
        @DisplayName("在解析版本 JSON 之前先验证 manifest 声明的 SHA-1")
        void verifiesManifestSha1BeforeParsing() {
            InMemoryFabricTransport transport = new InMemoryFabricTransport()
                    .respond(OFFICIAL_MANIFEST, manifestResponse())
                    .respond(OFFICIAL_VERSION_JSON, "not JSON");
            FabricExecutionException failure = assertThrows(FabricExecutionException.class,
                    () -> new FabricExecutionMetadataLoader(transport).loadExact(MINECRAFT_VERSION, LOADER_VERSION));
            assertEquals("AICL-FABRIC-METADATA-DIGEST", failure.code());
            assertEquals(List.of(OFFICIAL_MANIFEST, OFFICIAL_VERSION_JSON), transport.requests());
        }

        @Test
        @DisplayName("拒绝错误的 release、版本、Java、构件长度和摘要字段")
        void rejectsInvalidOfficialVersionFields() {
            String official = officialVersionResponse();
            for (String metadata : List.of(
                    official.replace("\"id\":\"1.21.11\"", "\"id\":\"1.21.10\""),
                    official.replace("\"type\":\"release\"", "\"type\":\"snapshot\""),
                    official.replace("\"majorVersion\":21", "\"majorVersion\":4294967317"),
                    official.replace("\"size\":" + VALID_JAR.length, "\"size\":0"),
                    official.replace("\"size\":" + VALID_JAR.length, "\"size\":18446744073709551617"),
                    official.replace(VALID_SHA1, "not-a-sha1"))) {
                InMemoryFabricTransport transport = metadataTransport(metadata, fabricMetaResponse());
                FabricExecutionException failure = assertThrows(FabricExecutionException.class,
                        () -> new FabricExecutionMetadataLoader(transport).loadExact(MINECRAFT_VERSION, LOADER_VERSION));
                assertTrue(Set.of("AICL-FABRIC-METADATA-FORMAT", "AICL-FABRIC-METADATA-VERSION").contains(failure.code()));
                assertEquals(List.of(OFFICIAL_MANIFEST, OFFICIAL_VERSION_JSON), transport.requests());
            }
        }

        @Test
        @DisplayName("拒绝旧 Fabric 数组形状、非 stable 记录、无效库字段与冲突")
        void rejectsInvalidFabricMetaFieldsAndLibraryConflicts() {
            String fabric = fabricMetaResponse();
            for (String metadata : List.of(
                    "[" + fabric + "]",
                    fabric.replace("\"stable\":true", "\"stable\":false"),
                    fabric.replace("\"stable\":true", "\"stable\":\"true\""),
                    fabric.replace(VALID_SHA256, "not-a-sha256"),
                    fabric.replace("https://maven.fabricmc.net/", "https://libraries.minecraft.net/"),
                    fabric.replace(fabricLibrary("a.example:api:1.0"),
                            fabricLibrary("a.example:api:1.0") + "," + fabricLibrary("a.example:api:2.0")))) {
                InMemoryFabricTransport transport = metadataTransport(officialVersionResponse(), metadata);
                assertThrows(FabricExecutionException.class,
                        () -> new FabricExecutionMetadataLoader(transport).loadExact(MINECRAFT_VERSION, LOADER_VERSION));
                assertEquals(List.of(OFFICIAL_MANIFEST, OFFICIAL_VERSION_JSON, FABRIC_META), transport.requests());
            }
        }

        @Test
        @DisplayName("元数据拒绝重复字段、尾随 JSON、截断与超限响应")
        void rejectsInvalidMetadataResponseLengthAndJson() {
            for (String manifest : List.of(manifestResponse() + "{}",
                    manifestResponse().replace("\"versions\":[", "\"versions\":[],\"versions\":["))) {
                InMemoryFabricTransport transport = new InMemoryFabricTransport().respond(OFFICIAL_MANIFEST, manifest);
                assertEquals("AICL-FABRIC-METADATA-FORMAT", assertThrows(FabricExecutionException.class,
                        () -> new FabricExecutionMetadataLoader(transport).loadExact(MINECRAFT_VERSION, LOADER_VERSION)).code());
                assertEquals(List.of(OFFICIAL_MANIFEST), transport.requests());
            }
            for (long length : List.of(manifestResponse().length() + 1L, 16L * 1024 * 1024 + 1)) {
                InMemoryFabricTransport transport = new InMemoryFabricTransport().respondWithLength(
                        OFFICIAL_MANIFEST, manifestResponse().getBytes(StandardCharsets.UTF_8), length);
                assertEquals("AICL-FABRIC-METADATA-SOURCE", assertThrows(FabricExecutionException.class,
                        () -> new FabricExecutionMetadataLoader(transport).loadExact(MINECRAFT_VERSION, LOADER_VERSION)).code());
                assertEquals(List.of(OFFICIAL_MANIFEST), transport.requests());
            }
        }

        @Test
        @DisplayName("配置输入校验必须是纯边界，不得触发网络、文件或进程")
        void configurationInputDoesNotUseNetworkFilesOrProcesses(@TempDir Path temporaryDirectory) {
            SideEffectProbe probe = new SideEffectProbe();
            FabricExecutionConfiguration configuration = new FabricExecutionConfiguration(
                    MINECRAFT_VERSION, LOADER_VERSION, Set.of("CLIENT_RUN"));

            FabricExecutionPlan plan = FabricExecutionPlan.fromConfiguration(configuration, probe);

            assertEquals(MINECRAFT_VERSION, plan.minecraftVersion(), "计划应保留精确版本");
            assertEquals(0, probe.networkCalls(), "配置阶段不得访问网络");
            assertEquals(0, probe.fileReads(), "配置阶段不得读取文件");
            assertEquals(0, probe.processStarts(), "配置阶段不得启动进程");
            assertTrue(FabricExecutionPlan.boundaryTypes().stream().noneMatch(type ->
                    type.getName().startsWith("java.net")
                            || type.getName().equals("java.nio.file.Path")
                            || type.getName().equals("java.lang.ProcessBuilder")),
                    "纯配置边界不得暴露网络、文件和进程类型");
            assertTrue(Files.exists(temporaryDirectory), "临时目录仅用于证明测试没有隐式读写");
        }
    }

    @Nested
    @DisplayName("调用级下载与实际字节校验")
    class ArtifactDownloadBoundary {
        @Test
        @DisplayName("可下载经审查的 Mojang Java 库，拒绝非标准来源和越界跳转")
        void allowsMojangLibraryAndRejectsUnreviewedArtifactOrigins() {
            InMemoryFabricTransport transport = new InMemoryFabricTransport().respond(MOJANG_LIBRARY, VALID_JAR);
            assertArrayEquals(VALID_JAR, new FabricArtifactDownloader(transport).download(request(MOJANG_LIBRARY.toString())));
            for (String url : List.of(
                    "https://libraries.minecraft.net:8443/library.jar",
                    "https://libraries.minecraft.net/library.jar?view=full",
                    "https://libraries.minecraft.net/library.jar#release")) {
                assertEquals("AICL-FABRIC-ARTIFACT-SOURCE", assertThrows(FabricArtifactDownloadException.class,
                        () -> new FabricArtifactDownloader(transport).download(URI.create(url))).code());
            }
            assertEquals(List.of(MOJANG_LIBRARY), transport.requests());

            InMemoryFabricTransport redirected = new InMemoryFabricTransport()
                    .redirect(MOJANG_LIBRARY, URI.create("https://maven.fabricmc.net/library.jar"));
            assertEquals("AICL-FABRIC-ARTIFACT-SOURCE", assertThrows(FabricArtifactDownloadException.class,
                    () -> new FabricArtifactDownloader(redirected).download(MOJANG_LIBRARY)).code());
            assertEquals(List.of(MOJANG_LIBRARY), redirected.requests());
        }

        @Test
        @DisplayName("响应大小超过上限时应在落盘前失败")
        void rejectsResponseLargerThanLimit() {
            byte[] oversized = new byte[1025];
            InMemoryFabricTransport transport = new InMemoryFabricTransport()
                    .respond(URI.create("https://piston-data.mojang.com/object.jar"), oversized);

            FabricArtifactDownloadException exception = assertThrows(
                    FabricArtifactDownloadException.class,
                    () -> new FabricArtifactDownloader(transport)
                            .download(new FabricArtifactDownloadRequest(
                                    URI.create("https://piston-data.mojang.com/object.jar"),
                                    1024,
                                    null,
                                    null)));

            assertEquals("AICL-FABRIC-ARTIFACT-SIZE", exception.code(), "大小上限必须有稳定诊断");
        }

        @Test
        @DisplayName("非成功状态码和响应截断均不得产生可用构件")
        void rejectsStatusCodeAndTruncatedResponse() {
            InMemoryFabricTransport statusTransport = new InMemoryFabricTransport()
                    .status(URI.create("https://piston-data.mojang.com/status.jar"), 503);
            FabricArtifactDownloadException statusException = assertThrows(
                    FabricArtifactDownloadException.class,
                    () -> new FabricArtifactDownloader(statusTransport)
                            .download(request("https://piston-data.mojang.com/status.jar")));
            assertEquals("AICL-FABRIC-ARTIFACT-HTTP", statusException.code(), "状态码失败必须稳定");

            InMemoryFabricTransport truncatedTransport = new InMemoryFabricTransport()
                    .respondWithLength(URI.create("https://piston-data.mojang.com/truncated.jar"), VALID_JAR, VALID_JAR.length + 1L);
            FabricArtifactDownloadException truncatedException = assertThrows(
                    FabricArtifactDownloadException.class,
                    () -> new FabricArtifactDownloader(truncatedTransport)
                            .download(request("https://piston-data.mojang.com/truncated.jar")));
            assertEquals("AICL-FABRIC-ARTIFACT-LENGTH", truncatedException.code(), "截断响应必须稳定失败");
        }

        @Test
        @DisplayName("长度、SHA-1 和 SHA-256 任一失配都必须拒绝")
        void rejectsLengthSha1AndSha256Mismatch() {
            FabricArtifactDownloader downloader = new FabricArtifactDownloader(
                    new InMemoryFabricTransport().respond(
                            URI.create("https://piston-data.mojang.com/object.jar"), VALID_JAR));

            FabricArtifactDownloadException lengthException = assertThrows(
                    FabricArtifactDownloadException.class,
                    () -> downloader.download(new FabricArtifactDownloadRequest(
                            URI.create("https://piston-data.mojang.com/object.jar"),
                            VALID_JAR.length + 1L,
                            VALID_SHA1,
                            VALID_SHA256)));
            assertEquals("AICL-FABRIC-ARTIFACT-LENGTH", lengthException.code());

            FabricArtifactDownloadException sha1Exception = assertThrows(
                    FabricArtifactDownloadException.class,
                    () -> downloader.download(new FabricArtifactDownloadRequest(
                            URI.create("https://piston-data.mojang.com/object.jar"),
                            VALID_JAR.length,
                            "0".repeat(40),
                            VALID_SHA256)));
            assertEquals("AICL-FABRIC-ARTIFACT-SHA1", sha1Exception.code());

            FabricArtifactDownloadException sha256Exception = assertThrows(
                    FabricArtifactDownloadException.class,
                    () -> downloader.download(new FabricArtifactDownloadRequest(
                            URI.create("https://piston-data.mojang.com/object.jar"),
                            VALID_JAR.length,
                            VALID_SHA1,
                            "0".repeat(64))));
            assertEquals("AICL-FABRIC-ARTIFACT-SHA256", sha256Exception.code());
        }

        @Test
        @DisplayName("损坏 ZIP/JAR、目录和符号链接均不得作为已验证构件")
        void rejectsCorruptArchiveAndNonRegularFiles(@TempDir Path temporaryDirectory) throws IOException {
            FabricArtifactVerifier verifier = new FabricArtifactVerifier();
            Path corrupt = temporaryDirectory.resolve("corrupt.jar");
            Files.write(corrupt, "not-a-zip".getBytes(StandardCharsets.UTF_8));
            FabricArtifactDownloadException corruptException = assertThrows(
                    FabricArtifactDownloadException.class,
                    () -> verifier.verify(corrupt, VALID_JAR.length, VALID_SHA1, VALID_SHA256));
            assertEquals("AICL-FABRIC-ARTIFACT-FORMAT", corruptException.code());

            Path directory = temporaryDirectory.resolve("directory.jar");
            Files.createDirectory(directory);
            FabricArtifactDownloadException directoryException = assertThrows(
                    FabricArtifactDownloadException.class,
                    () -> verifier.verify(directory, 0, null, null));
            assertEquals("AICL-FABRIC-ARTIFACT-PATH", directoryException.code());

            if (supportsSymlinks()) {
                Path outside = temporaryDirectory.resolve("outside.jar");
                Files.write(outside, VALID_JAR);
                Path link = temporaryDirectory.resolve("link.jar");
                Files.createSymbolicLink(link, outside);
                FabricArtifactDownloadException linkException = assertThrows(
                        FabricArtifactDownloadException.class,
                        () -> verifier.verify(link, VALID_JAR.length, VALID_SHA1, VALID_SHA256));
                assertEquals("AICL-FABRIC-ARTIFACT-PATH", linkException.code());
                assertArrayEquals(VALID_JAR, Files.readAllBytes(outside), "拒绝符号链接不得修改外部文件");
            }
        }
    }

    @Nested
    @DisplayName("调用工作区、不可变对象与 provenance")
    class WorkspaceAndProvenanceBoundary {
        @Test
        @DisplayName("每次调用和目标都应分配唯一工作区且不得覆盖既有对象")
        void allocatesUniqueWorkspaceAndNeverOverwritesObject(@TempDir Path storageRoot) throws IOException {
            FabricInvocationWorkspace first = FabricInvocationWorkspace.create(storageRoot, "invocation-a", "target");
            FabricInvocationWorkspace second = FabricInvocationWorkspace.create(storageRoot, "invocation-b", "target");
            assertNotEquals(first.workDirectory(), second.workDirectory(), "不同调用不得共享暂存目录");

            FabricImmutableObjectStore store = new FabricImmutableObjectStore(storageRoot);
            Path object = store.publish(first, VALID_JAR, VALID_SHA256);
            byte[] original = Files.readAllBytes(object);
            FabricArtifactDownloadException conflict = assertThrows(
                    FabricArtifactDownloadException.class,
                    () -> store.publish(second, "另一个构件".getBytes(StandardCharsets.UTF_8), VALID_SHA256));

            assertEquals("AICL-FABRIC-ARTIFACT-CONFLICT", conflict.code(), "既有对象冲突必须拒绝覆盖");
            assertArrayEquals(original, Files.readAllBytes(object), "不可变对象字节不得被覆盖");
        }

        @Test
        @DisplayName("失败时只清理本次暂存，不得删除其他调用或已发布对象")
        void failureCleansOnlyCurrentStaging(@TempDir Path storageRoot) throws IOException {
            FabricInvocationWorkspace first = FabricInvocationWorkspace.create(storageRoot, "invocation-clean", "target");
            FabricInvocationWorkspace other = FabricInvocationWorkspace.create(storageRoot, "invocation-keep", "target");
            Path published = new FabricImmutableObjectStore(storageRoot).publish(first, VALID_JAR, VALID_SHA256);
            Path otherStaging = other.stage("keep.jar", VALID_JAR);
            Path failedStaging = first.stage("failed.jar", "bad".getBytes(StandardCharsets.UTF_8));

            assertThrows(
                    FabricArtifactDownloadException.class,
                    () -> new FabricArtifactExecution(storageRoot).verifyAndPublish(
                            first, failedStaging, VALID_JAR.length, VALID_SHA1, VALID_SHA256));

            assertFalse(Files.exists(failedStaging, LinkOption.NOFOLLOW_LINKS), "失败只应清理本次暂存");
            assertTrue(Files.exists(otherStaging, LinkOption.NOFOLLOW_LINKS), "其他调用暂存必须保留");
            assertTrue(Files.exists(published, LinkOption.NOFOLLOW_LINKS), "既有对象必须保留");
        }

        @Test
        @DisplayName("provenance 必须同时保留声明摘要、实际摘要和验证阶段")
        void provenanceRetainsDeclaredAndActualDigestsAndVerificationStage() {
            FabricProvenanceRecord provenance = new FabricProvenanceRecord(
                    OFFICIAL_VERSION_JSON,
                    "declared-version-digest",
                    VALID_SHA256,
                    "execution-download-close-verify",
                    "fabric-execution-parser-v1");

            assertEquals(OFFICIAL_VERSION_JSON, provenance.sourceUri(), "来源 URI 必须保留");
            assertEquals("declared-version-digest", provenance.declaredDigest(), "声明摘要必须保留");
            assertEquals(VALID_SHA256, provenance.actualDigest(), "实际摘要必须保留");
            assertEquals("execution-download-close-verify", provenance.verificationStage(), "验证阶段必须稳定");
            assertFalse(provenance.toDiagnostic().contains(storagePathMarker()), "诊断不得泄露机器路径");
        }

        @Test
        @DisplayName("来源、摘要、验证阶段失配应输出稳定 AICL-FABRIC 诊断")
        void provenanceMismatchUsesStableFabricDiagnostic() {
            FabricExecutionException exception = assertThrows(
                    FabricExecutionException.class,
                    () -> FabricProvenanceVerifier.verify(new FabricProvenanceRecord(
                            FABRIC_META,
                            "declared",
                            "actual",
                            "metadata-parse",
                            "fabric-execution-parser-v1")));

            assertEquals("AICL-FABRIC-PROVENANCE", exception.code(), "provenance 失败必须使用稳定诊断");
            assertTrue(exception.getMessage().contains("declaredDigest"), "诊断应定位声明摘要字段");
            assertTrue(exception.getMessage().contains("actualDigest"), "诊断应定位实际摘要字段");
            assertTrue(exception.getMessage().contains("verificationStage"), "诊断应定位验证阶段字段");
        }
    }

    private static FabricArtifactDownloadRequest request(String url) {
        return new FabricArtifactDownloadRequest(URI.create(url), VALID_JAR.length, VALID_SHA1, VALID_SHA256);
    }

    private static String manifestResponse() {
        return manifestResponse(OFFICIAL_VERSION_JSON.toString());
    }

    private static String manifestResponse(String versionUrl) {
        return manifestResponse(versionUrl, officialVersionResponse());
    }

    private static String manifestResponse(String versionUrl, String versionJson) {
        return "{\"latest\":{\"release\":\"1.21.11\",\"snapshot\":\"1.21.11\"},\"versions\":[{"
                + "\"id\":\"1.21.11\",\"type\":\"release\",\"url\":\"" + versionUrl + "\",\"sha1\":\""
                + digest("SHA-1", versionJson.getBytes(StandardCharsets.UTF_8)) + "\"}]}";
    }

    private static InMemoryFabricTransport metadataTransport(String versionJson, String fabricJson) {
        return new InMemoryFabricTransport()
                .respond(OFFICIAL_MANIFEST, manifestResponse(OFFICIAL_VERSION_JSON.toString(), versionJson))
                .respond(OFFICIAL_VERSION_JSON, versionJson)
                .respond(FABRIC_META, fabricJson);
    }

    private static String officialVersionResponse() {
        String library = "{\"name\":\"example.java:java:1.0\",\"downloads\":{\"artifact\":"
                + mojangArtifact(MOJANG_LIBRARY.toString()) + "}}";
        return "{\"id\":\"1.21.11\",\"type\":\"release\",\"releaseTime\":\"2025-12-09T00:00:00+00:00\","
                + "\"javaVersion\":{\"majorVersion\":21},\"downloads\":{"
                + "\"client\":" + mojangArtifact("https://piston-data.mojang.com/client.jar")
                + ",\"server\":" + mojangArtifact("https://piston-data.mojang.com/server.jar")
                + "},\"libraries\":[" + library + "," + library + ","
                + "{\"name\":\"platform:rules:1.0\",\"rules\":[{\"action\":\"allow\",\"os\":{\"name\":\"linux\"}}]},"
                + "{\"name\":\"platform:native:1.0:natives-linux\",\"downloads\":{\"artifact\":"
                + mojangArtifact("https://libraries.minecraft.net/platform/native/1.0/native-1.0-natives-linux.jar")
                + "}}]}";
    }

    private static String mojangArtifact(String url) {
        return "{\"url\":\"" + url + "\",\"size\":" + VALID_JAR.length + ",\"sha1\":\"" + VALID_SHA1 + "\"}";
    }

    private static String fabricMetaResponse() {
        return "{\"loader\":{\"version\":\"0.20.1\",\"stable\":true,"
                + "\"maven\":\"net.fabricmc:fabric-loader:0.20.1\"},"
                + "\"intermediary\":{\"version\":\"1.21.11\",\"stable\":true,"
                + "\"maven\":\"net.fabricmc:intermediary:1.21.11\"},"
                + "\"launcherMeta\":{\"version\":2,\"libraries\":{\"common\":["
                + fabricLibrary("z.example:api:1.0") + "," + fabricLibrary("a.example:api:1.0")
                + "],\"client\":[" + fabricLibrary("platform:client:1.0") + "],\"server\":["
                + fabricLibrary("platform:server:1.0") + "]},"
                + "\"mainClass\":{\"client\":\"net.fabricmc.loader.impl.launch.knot.KnotClient\","
                + "\"server\":\"net.fabricmc.loader.impl.launch.knot.KnotServer\"}}}";
    }

    private static String fabricLibrary(String coordinate) {
        return "{\"name\":\"" + coordinate + "\",\"url\":\"https://maven.fabricmc.net/\",\"sha1\":\""
                + VALID_SHA1 + "\",\"sha256\":\"" + VALID_SHA256 + "\",\"size\":" + VALID_JAR.length + "}";
    }

    private static byte[] validJar() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
                zip.write("Manifest-Version: 1.0\n\n".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new AssertionError("测试 JAR fixture 生成失败", exception);
        }
    }

    private static String digest(String algorithm, byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance(algorithm).digest(bytes);
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                result.append(String.format("%02x", value));
            }
            return result.toString();
        } catch (Exception exception) {
            throw new AssertionError("测试摘要生成失败", exception);
        }
    }

    private static boolean supportsSymlinks() {
        try {
            Path directory = Files.createTempDirectory("aicl-symlink-probe-");
            Path target = directory.resolve("target");
            Path link = directory.resolve("link");
            Files.write(target, new byte[] {1});
            Files.createSymbolicLink(link, target);
            Files.deleteIfExists(link);
            Files.deleteIfExists(target);
            Files.deleteIfExists(directory);
            return true;
        } catch (IOException | UnsupportedOperationException exception) {
            return false;
        }
    }

    private static String storagePathMarker() {
        return "/home/";
    }

    private static final class InMemoryFabricTransport implements FabricExecutionTransport {
        private final Map<URI, FabricTransportResponse> responses = new java.util.LinkedHashMap<>();
        private final java.util.ArrayList<URI> requestLog = new java.util.ArrayList<>();

        InMemoryFabricTransport respond(URI uri, String body) {
            responses.put(uri, FabricTransportResponse.ok(body.getBytes(StandardCharsets.UTF_8)));
            return this;
        }

        InMemoryFabricTransport respond(URI uri, byte[] body) {
            responses.put(uri, FabricTransportResponse.ok(body));
            return this;
        }

        InMemoryFabricTransport respondWithLength(URI uri, byte[] body, long declaredLength) {
            responses.put(uri, FabricTransportResponse.withLength(200, body, declaredLength));
            return this;
        }

        InMemoryFabricTransport status(URI uri, int status) {
            responses.put(uri, FabricTransportResponse.status(status));
            return this;
        }

        InMemoryFabricTransport redirect(URI uri, URI location) {
            responses.put(uri, FabricTransportResponse.redirect(location));
            return this;
        }

        @Override
        public FabricTransportResponse execute(URI uri) {
            requestLog.add(uri);
            FabricTransportResponse response = responses.get(uri);
            if (response == null) {
                throw new AssertionError("测试传输层收到未声明请求: " + uri);
            }
            return response;
        }

        List<URI> requests() {
            return List.copyOf(requestLog);
        }
    }

    private static final class SideEffectProbe implements FabricConfigurationProbe {
        @Override
        public int networkCalls() {
            return 0;
        }

        @Override
        public int fileReads() {
            return 0;
        }

        @Override
        public int processStarts() {
            return 0;
        }
    }
}
