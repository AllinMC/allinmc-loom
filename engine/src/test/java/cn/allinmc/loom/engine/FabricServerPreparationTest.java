package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FabricServerPreparationTest {
    private static final String INVOCATION = "invocation-current";
    private static final String TARGET = "fabric-1-21-11";
    private static final String MAIN = "net.fabricmc.loader.impl.launch.knot.KnotServer";
    private static final URI MANIFEST = URI.create("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    private static final URI VERSION = URI.create("https://piston-meta.mojang.com/v1/packages/test/1.21.11.json");
    private static final URI META = URI.create("https://meta.fabricmc.net/v2/versions/loader/1.21.11/0.20.1");
    private static final URI GAME = URI.create("https://piston-data.mojang.com/v1/objects/test/server.jar");
    private static final URI CLIENT = URI.create("https://piston-data.mojang.com/v1/objects/test/client.jar");
    private static final URI MOJANG_LIBRARY = URI.create("https://libraries.minecraft.net/test/mojang/1.0/mojang-1.0.jar");
    private static final URI LOADER = URI.create("https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar");
    private static final URI SIDECAR = URI.create(LOADER + ".sha256");
    private static final URI SERVER_LIBRARY = URI.create("https://maven.fabricmc.net/example/server/1.0/server-1.0.jar");
    private static final byte[] MAPPINGS = utf8("tiny\t2\t0\tofficial\tintermediary\nc\ta\tnet/minecraft/class_1\n");
    private static final byte[] EULA = utf8("# 用户自己接受\r\n\r\neula=true\r\n");
    private static final byte[] LIBRARY = jar(Map.of("lib/Example.class", utf8("合成库")));
    private static final byte[] LOADER_JAR = jar(Map.of(MAIN.replace('.', '/') + ".class", utf8("合成入口")));

    @TempDir
    Path root;

    @Test
    @DisplayName("只复用 Loader 和公共库，另取服务端库与 bundler，保持 EULA 和发布包原始字节")
    void preparesOnlyRuntimeInputs() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        FabricServerInputs inputs = fixture.prepare();

        assertEquals(MAIN, inputs.mainClass(), "启动类应来自服务端元数据");
        assertEquals("fixture_mod", inputs.modId(), "模组 ID 应来自实际发布包");
        assertArrayEquals(EULA, Files.readAllBytes(inputs.gameDirectory().resolve("eula.txt")), "原样复制 EULA");
        assertArrayEquals(EULA, Files.readAllBytes(fixture.request().eulaFile()), "原 EULA 不修改");
        assertArrayEquals(MAPPINGS, Files.readAllBytes(inputs.mappings()), "运行使用同一 Tiny 字节");
        assertArrayEquals(fixture.game(), Files.readAllBytes(inputs.serverJar()), "运行使用已校验 bundler");
        assertEquals(3, inputs.classpath().size(), "同声明公共库应去重，只含 Loader、公共库与服务端库");
        assertArrayEquals(LOADER_JAR, Files.readAllBytes(inputs.classpath().get(0)), "Loader 应先于运行库");
        for (Path library : inputs.classpath().subList(1, 3)) {
            assertArrayEquals(LIBRARY, Files.readAllBytes(library), "运行库字节应由声明验证");
        }
        try (var files = Files.list(inputs.gameDirectory().resolve("mods"))) {
            List<Path> jars = files.toList();
            assertEquals(1, jars.size(), "游戏目录只含一个已复验模组");
            assertArrayEquals(Files.readAllBytes(fixture.request().packageJar()), Files.readAllBytes(jars.get(0)),
                    "服务端运行使用同次发布的实际包字节");
        }
        assertEquals(List.of(MANIFEST, VERSION, META, SIDECAR, GAME, SERVER_LIBRARY), fixture.transport().requests,
                "不得请求客户端头寸、普通编译库、Loader 或映射归档");
        assertFalse(inputs.provenance().toString().contains(root.toString()), "来源事实不能含用户机器路径");
    }

    @Test
    @DisplayName("后续准备期间替换输入路径时仍只写入已校验的 EULA、Tiny 和发布包快照")
    void copiesValidatedSnapshotsInsteadOfReopeningSources() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        byte[] packageBytes = Files.readAllBytes(fixture.publishedJar());
        fixture.transport().beforeResponse = uri -> {
            if (MANIFEST.equals(uri)) {
                try {
                    Files.writeString(fixture.request().eulaFile(), "eula=false\n");
                    Files.writeString(fixture.request().sourcesDirectory().resolve("mappings.tiny"), "未校验映射");
                    Files.writeString(fixture.publishedJar(), "未校验发布构件");
                } catch (IOException exception) {
                    throw new AssertionError("无法替换合成输入", exception);
                }
            }
        };
        var inputs = fixture.prepare();
        assertArrayEquals(EULA, Files.readAllBytes(inputs.gameDirectory().resolve("eula.txt")), "不能重读已验证 EULA 路径");
        assertArrayEquals(MAPPINGS, Files.readAllBytes(inputs.mappings()), "不能重读已验证的映射路径");
        assertArrayEquals(packageBytes, Files.readAllBytes(inputs.gameDirectory().resolve("mods/mod.jar")), "不能重读已验证的发布路径");
    }

    @Test
    @DisplayName("缺少长度声明的服务端专用库仍按官方双摘要和实际长度核验")
    void verifiesServerOnlyLibraryWithoutDeclaredLength() throws IOException {
        String complete = fabricLibrary("example:server:1.0");
        String omitted = complete.replace("\"size\":" + LIBRARY.length + ",", "");
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", json -> json.replace(complete, omitted), bundler("1.21.11"));
        assertArrayEquals(LIBRARY, Files.readAllBytes(fixture.prepare().classpath().get(2)), "未声明长度时也只能使用正确字节");
    }

    @Test
    @DisplayName("准备的 Loader 摘要与再次获取的官方旁车不同时拒绝运行")
    void rejectsChangedLoaderChecksum() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        fixture.transport().responses.put(SIDECAR, utf8(sha256(LIBRARY)));
        assertFailure(fixture, "LOADER", "loader");
        assertFalse(fixture.transport().requests.contains(GAME), "Loader 旁车漂移不能继续下载服务器");
    }

    @Test
    @DisplayName("拒绝重复、转义、冲突、非法编码或超过上限的 EULA，且不请求官方输入")
    void rejectsAmbiguousEulaBeforeNetwork() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        for (byte[] invalid : List.of(utf8("eula=true\neula=false\n"), utf8("eula=true\neula=true\n"),
                utf8("eula=tr\\ue\n"), utf8("eula=true\\\nfalse\n"), utf8("eula: true\n"),
                utf8("\ufeffeula=true\n"), new byte[]{(byte) 0xff}, new byte[65_537])) {
            Files.write(fixture.request().eulaFile(), invalid);
            assertFailure(fixture, "EULA", "eulaFile");
        }
        assertTrue(fixture.transport().requests.isEmpty(), "无效 EULA 不应查询元数据或构件");
        assertFalse(Files.exists(fixture.request().runDirectory()), "无效 EULA 不应创建运行目录");
    }

    @Test
    @DisplayName("依次拒绝错误目标、链接 EULA 和已存在的运行目录，不覆盖残留")
    void rejectsUnsafeRunInputsBeforeNetwork() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        var r = fixture.request();
        var wrongTarget = new FabricServerPreparation.Request(r.runDirectory(), r.eulaFile(), r.sourcesDirectory(),
                r.mappingLock(), r.packageJar(), r.publishResult(), r.publicationRoot(), INVOCATION, "another-target");
        FabricServerException wrong = assertThrows(FabricServerException.class,
                () -> new FabricServerPreparation(fixture.transport()).prepare(wrongTarget));
        assertEquals("AICL-FABRIC-SERVER-TARGET", wrong.code(), "目标必须是固定精确目标");
        Path original = Files.move(r.eulaFile(), root.resolve("original.txt"));
        Files.createSymbolicLink(r.eulaFile(), original);
        assertFailure(fixture, "EULA", "eulaFile");
        Files.delete(r.eulaFile());
        Files.move(original, r.eulaFile());
        Files.createDirectory(r.runDirectory());
        Path sentinel = Files.writeString(r.runDirectory().resolve("sentinel"), "保留残留");
        assertFailure(fixture, "WORKSPACE", "runDirectory");
        assertEquals("保留残留", Files.readString(sentinel), "不得打开、复用或清理旧运行目录");
        assertTrue(fixture.transport().requests.isEmpty(), "前置拒绝不访问官方来源");
    }

    @Test
    @DisplayName("服务端元数据漂移时拒绝，不请求服务器 JAR")
    void rejectsMetadataDrift() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        byte[] updated = utf8(fabricJson(MAIN) + "\n");
        fixture.transport().responses.put(META, updated);
        assertFailure(fixture, "METADATA", "sources.json");
        assertFalse(fixture.transport().requests.contains(GAME), "运行不能接受与编译事实不一致的远程声明");
    }

    @Test
    @DisplayName("拒绝 Fabric 公共和服务端同模块的冲突版本")
    void rejectsConflictingServerLibraries() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"",
                json -> json.replace("\"server\":[" + fabricLibrary("example:common:1.0"),
                        "\"server\":[" + fabricLibrary("example:common:2.0")), bundler("1.21.11"));
        assertFailure(fixture, "METADATA", "metadata");
        assertFalse(fixture.transport().requests.contains(GAME), "冲突声明不进入服务器下载");
    }

    @Test
    @DisplayName("服务端入口类不在完整性已验证的 Loader 内时拒绝")
    void rejectsMainClassAbsentFromVerifiedLoader() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"",
                json -> json.replace(MAIN, "fixture.MissingMain"), bundler("1.21.11"));
        assertFailure(fixture, "LOADER", "mainClass");
        assertFalse(fixture.transport().requests.contains(GAME), "没有 Loader 入口不得下载游戏");
    }

    @Test
    @DisplayName("服务端描述与响应截断不一致时拒绝")
    void rejectsTruncatedServerArtifact() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        fixture.transport().responses.put(GAME, utf8("不完整"));
        assertFailure(fixture, "ARTIFACT", "serverJar");
    }

    @Test
    @DisplayName("服务器字节即便匹配描述仍必须是含精确目标的 bundler")
    void rejectsBundlerWithWrongNestedVersion() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.10"));
        assertFailure(fixture, "ARTIFACT", "serverJar");
    }

    @Test
    @DisplayName("映射字节偏离同次严格 v2 锁时在网络前拒绝")
    void rejectsMappingDigestMismatch() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        Files.writeString(fixture.request().sourcesDirectory().resolve("mappings.tiny"), "tiny\t2\t0\tofficial\tintermediary\n");
        assertFailure(fixture, "MAPPING", "mappings.tiny");
        assertTrue(fixture.transport().requests.isEmpty(), "不得使用替换映射发起运行准备");
    }

    @Test
    @DisplayName("拒绝已发布模组被链接替换，即使被指向的仍是原始字节")
    void rejectsLinkedPublishedArtifact() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        Path original = Files.move(fixture.publishedJar(), root.resolve("published-copy.jar"));
        Files.createSymbolicLink(fixture.publishedJar(), original);
        assertFailure(fixture, "PUBLICATION", "artifact");
        assertTrue(fixture.transport().requests.isEmpty(), "链接发布构件应在远程请求前拒绝");
    }

    @Test
    @DisplayName("拒绝旧调用清单和越界的发布结果提示路径")
    void rejectsOldInvocationAndUntrustedManifestHint() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        byte[] current = Files.readAllBytes(fixture.manifest());
        ArtifactInvocationManifest committed = ArtifactManifestCodec.read(current);
        var stale = new ArtifactInvocationManifest(1, "invocation-old", TARGET, committed.status(),
                committed.artifact(), committed.inputs(), null);
        Files.write(fixture.manifest(), ArtifactManifestCodec.write(stale));
        assertFailure(fixture, "PUBLICATION", "manifest");
        Files.write(fixture.manifest(), current);
        var request = fixture.request();
        Files.writeString(request.publishResult(), publishResult(committed.artifact().sha256(), root.resolve("elsewhere.json")));
        var withFreshWorkspace = new FabricServerPreparation.Request(root.resolve("server-other"), request.eulaFile(),
                request.sourcesDirectory(), request.mappingLock(), request.packageJar(), request.publishResult(), request.publicationRoot(),
                request.invocationId(), request.targetToken());
        assertFailure(new Fixture(withFreshWorkspace, fixture.manifest(), fixture.publishedJar(), fixture.transport(), fixture.game()),
                "PUBLICATION", "publish.json");
        assertTrue(fixture.transport().requests.isEmpty(), "不得使用旧调用或外部清单");
    }

    @Test
    @DisplayName("拒绝同调用 package 字节偏离已发布摘要")
    void rejectsMismatchedPackageDigest() throws IOException {
        Fixture fixture = fixture("intermediary", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        byte[] bytes = Files.readAllBytes(fixture.request().packageJar());
        bytes[0] ^= 1;
        Files.write(fixture.request().packageJar(), bytes);
        assertFailure(fixture, "PUBLICATION", "package.jar");
    }

    @Test
    @DisplayName("字节摘要正确也不能运行未声明为 intermediary 的模组")
    void rejectsWrongPackageNamespace() throws IOException {
        Fixture fixture = fixture("official", "\"fixture.ServerInit\"", UnaryOperator.identity(), bundler("1.21.11"));
        assertFailure(fixture, "MOD", "manifest");
    }

    @Test
    @DisplayName("空的服务端入口不得通过已发布模组复验")
    void rejectsMissingServerEntrypoint() throws IOException {
        Fixture fixture = fixture("intermediary", "", UnaryOperator.identity(), bundler("1.21.11"));
        assertFailure(fixture, "MOD", "fabric.mod.json");
        assertTrue(fixture.transport().requests.isEmpty(), "无服务端入口不会继续请求官方构件");
    }

    private Fixture fixture(String namespace, String entrypoint, UnaryOperator<String> fabric, byte[] game) throws IOException {
        Path sources = root.resolve("prepared");
        Path lock = root.resolve("mapping.lock");
        byte[] mappingJar = jar(Map.of("mappings/mappings.tiny", MAPPINGS));
        FabricMappingLockCodec.write(lock, new FabricMappingLock(mappingJar.length, sha256(mappingJar), sha256(MAPPINGS)));
        byte[] version = utf8("""
                {"id":"1.21.11","type":"release","releaseTime":"2025-12-09T00:00:00Z","javaVersion":{"majorVersion":21},
                 "downloads":{"client":%s,"server":%s},
                 "libraries":[{"name":"example:mojang:1.0","downloads":{"artifact":%s}}]}
                """.formatted(mojang(CLIENT, LIBRARY), mojang(GAME, game), mojang(MOJANG_LIBRARY, LIBRARY)));
        byte[] manifest = utf8("""
                {"versions":[{"id":"1.21.11","type":"release","url":"%s","sha1":"%s"}]}
                """.formatted(VERSION, sha1(version)));
        var transport = new FixtureTransport();
        transport.responses.putAll(Map.ofEntries(
                Map.entry(MANIFEST, manifest), Map.entry(VERSION, version), Map.entry(META, utf8(fabric.apply(fabricJson(MAIN)))),
                Map.entry(FabricMappingLock.ARCHIVE_URI, mappingJar), Map.entry(FabricMappingLock.SIDECAR_URI, utf8(sha256(mappingJar))),
                Map.entry(SIDECAR, utf8(sha256(LOADER_JAR) + "\n")), Map.entry(LOADER, LOADER_JAR),
                Map.entry(CLIENT, LIBRARY), Map.entry(MOJANG_LIBRARY, LIBRARY), Map.entry(GAME, game),
                Map.entry(URI.create("https://maven.fabricmc.net/example/common/1.0/common-1.0.jar"), LIBRARY),
                Map.entry(SERVER_LIBRARY, LIBRARY)));
        FabricSourceFacts facts = new FabricSourcePreparation(transport).prepare(lock, sources);
        transport.requests.clear();
        Path pkg = root.resolve("package.jar");
        Path publish = root.resolve("publish.json");
        Path publication = root.resolve("publication");
        var result = publishMod(namespace, entrypoint, facts, pkg, publication);
        Files.writeString(publish, publishResult(result.artifact().sha256(), result.finalManifest()));
        var request = new FabricServerPreparation.Request(root.resolve("server-smoke"), Files.write(root.resolve("eula.txt"), EULA),
                sources, lock, pkg, publish, publication, INVOCATION, TARGET);
        return new Fixture(request, result.finalManifest(), publication.resolve(result.artifact().relativePath()), transport, game);
    }

    private static FabricPublicationWorkflowResult publishMod(
            String namespace, String entrypoint, FabricSourceFacts facts, Path pkg, Path publication) throws IOException {
        String mappingIdentity = "tiny-v2-sha256:" + facts.mappingSha256();
        Map<String, String> fields = Map.of(
                "AllinMC-Target", TARGET, "AllinMC-Namespace", namespace, "AllinMC-Minecraft-Version", "1.21.11",
                "AllinMC-Fabric-Loader-Version", "0.20.1", "AllinMC-Prepared-Sources-Sha256", facts.identity());
        String mod = """
                {"schemaVersion":1,"id":"fixture_mod","version":"1.0.0","entrypoints":{"server":[%s]}}
                """.formatted(entrypoint);
        var packageResult = new FabricPackageContract().packageJar(FabricPackageRequest.builder()
                .stagingRoot(pkg.resolveSibling("staging")).outputRoot(pkg.resolveSibling("candidates"))
                .entry(new FabricPackageEntry("fabric.mod.json", utf8(mod))).manifest(fields)
                .compileIdentity("compile-fixture").remapIdentity("remap-fixture").mappingIdentity(mappingIdentity)
                .overlayIdentity("overlay-fixture").toolchainIdentity("toolchain-fixture").build());
        Files.write(pkg, packageResult.bytes());
        return new FabricPublicationWorkflow().publish(new FabricPublicationRequest(
                publication, INVOCATION, TARGET, packageResult, TARGET, sha256(utf8("input")), sha256(utf8("plan")),
                "compile-fixture", "remap-fixture", mappingIdentity, "overlay-fixture", "toolchain-fixture",
                "official-pinned-sources-sha256:" + facts.identity(), ArtifactPublicationRequest.Mode.SHARED,
                new ArtifactPublicationRequest.Limits(1_048_576, 100, 512)));
    }

    private static String publishResult(String digest, Path manifest) {
        return "{\"status\":\"COMMITTED\",\"artifactSha256\":\"%s\",\"manifest\":\"%s\"}"
                .formatted(digest, manifest);
    }

    private static String fabricJson(String main) {
        return """
                {"loader":{"version":"0.20.1","stable":true,"maven":"net.fabricmc:fabric-loader:0.20.1"},
                 "intermediary":{"version":"1.21.11","stable":true,"maven":"net.fabricmc:intermediary:1.21.11"},
                 "launcherMeta":{"libraries":{"common":[%s],"server":[%s,%s],"client":[%s],"development":[%s]},
                   "mainClass":{"client":"example.ClientMain","server":"%s"}}}
                """.formatted(fabricLibrary("example:common:1.0"), fabricLibrary("example:common:1.0"),
                fabricLibrary("example:server:1.0"), fabricLibrary("example:client:1.0"), fabricLibrary("example:dev:1.0"), main);
    }

    private static String fabricLibrary(String coordinate) {
        return "{\"name\":\"%s\",\"url\":\"https://maven.fabricmc.net/\",\"size\":%d,\"sha1\":\"%s\",\"sha256\":\"%s\"}"
                .formatted(coordinate, LIBRARY.length, sha1(LIBRARY), sha256(LIBRARY));
    }

    private static String mojang(URI uri, byte[] bytes) {
        return "{\"url\":\"%s\",\"size\":%d,\"sha1\":\"%s\"}".formatted(uri, bytes.length, sha1(bytes));
    }

    private static byte[] bundler(String version) {
        String entry = version + "/server-" + version + ".jar";
        return jar(Map.of("META-INF/MANIFEST.MF", utf8("Manifest-Version: 1.0\r\nMain-Class: net.minecraft.bundler.Main\r\n\r\n"),
                "net/minecraft/bundler/Main.class", utf8("bundler"), "META-INF/versions.list",
                utf8(sha256(LIBRARY) + "\t" + version + "\t" + entry + "\n"),
                "META-INF/versions/" + entry, LIBRARY, "META-INF/libraries.list", new byte[0]));
    }

    private static void assertFailure(Fixture fixture, String code, String field) {
        var failure = assertThrows(FabricServerException.class, fixture::prepare, "不合格输入必须拒绝");
        assertEquals("AICL-FABRIC-SERVER-" + code, failure.code(), "返回稳定的服务端诊断");
        assertEquals(field, failure.field(), "诊断应定位失败输入");
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String sha256(byte[] value) {
        return ChecksumVerifier.sha256(value);
    }

    private static String sha1(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("运行环境不支持 SHA-1", exception);
        }
    }

    private static byte[] jar(Map<String, byte[]> entries) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var zip = new ZipOutputStream(bytes)) {
                for (var item : new java.util.TreeMap<>(entries).entrySet()) {
                    zip.putNextEntry(new ZipEntry(item.getKey()));
                    zip.write(item.getValue());
                    zip.closeEntry();
                }
            }
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new AssertionError("无法写入合成 JAR", exception);
        }
    }

    private record Fixture(FabricServerPreparation.Request request, Path manifest, Path publishedJar,
                           FixtureTransport transport, byte[] game) {
        FabricServerInputs prepare() {
            return new FabricServerPreparation(transport).prepare(request);
        }
    }

    private static final class FixtureTransport implements FabricExecutionTransport {
        private final Map<URI, byte[]> responses = new java.util.HashMap<>();
        private final List<URI> requests = new ArrayList<>();
        private Consumer<URI> beforeResponse = uri -> { };

        @Override
        public FabricTransportResponse execute(URI uri) {
            requests.add(uri);
            beforeResponse.accept(uri);
            byte[] response = responses.get(uri);
            if (response == null) {
                throw new AssertionError("出现意外的离线合成请求：" + uri);
            }
            return FabricTransportResponse.ok(response);
        }
    }
}
