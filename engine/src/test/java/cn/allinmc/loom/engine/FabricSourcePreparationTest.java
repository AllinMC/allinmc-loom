package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class FabricSourcePreparationTest {
    private static final URI MANIFEST = URI.create("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    private static final URI VERSION = URI.create("https://piston-meta.mojang.com/1.21.11.json");
    private static final URI META = URI.create("https://meta.fabricmc.net/v2/versions/loader/1.21.11/0.20.1");
    private static final URI CLIENT = URI.create("https://piston-data.mojang.com/client.jar");
    private static final URI SERVER = URI.create("https://piston-data.mojang.com/server.jar");
    private static final URI LOADER = URI.create(
            "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar");
    private static final URI LOADER_CHECKSUM = URI.create(LOADER + ".sha256");
    private static final URI MOJANG_LIBRARY = URI.create("https://libraries.minecraft.net/b/example/1.0/example-1.0.jar");
    private static final URI FABRIC_LIBRARY = URI.create("https://maven.fabricmc.net/a/example/1.0/example-1.0.jar");
    private static final byte[] MAPPINGS = utf8("tiny\t2\t0\tofficial\tintermediary\nc\ta\tnet/minecraft/class_1\n");
    private static final byte[] MAPPING_JAR = jar("mappings/mappings.tiny", MAPPINGS);
    private static final byte[] JAR = jar("module.txt", utf8("sample"));

    @TempDir
    Path root;

    @Test
    @DisplayName("只准备锁定映射、官方客户端、Loader 和有序编译库，事实可复现")
    void preparesVerifiedCompileClasspathAndReproducibleFacts() throws IOException {
        Path lock = writeLock();
        byte[] originalLock = Files.readAllBytes(lock);
        Path output = Files.createDirectory(root.resolve("prepared"));
        FixtureTransport transport = fixture();
        var facts = new FabricSourcePreparation(transport).prepare(lock, output);
        Path factsFile = output.resolve("sources.json");

        assertEquals(facts, FabricSourcePreparation.readFacts(factsFile), "应能无损、严格读回事实");
        assertTrue(facts.identity().matches("[0-9a-f]{64}"), "身份应为实际 SHA-256");
        assertEquals(ChecksumVerifier.sha256(MAPPINGS), facts.mappingSha256(), "事实应该绑定重放 Tiny");
        assertEquals(ChecksumVerifier.sha256(versionJson()), facts.versionMetadata().sha256(), "应绑定版本元数据");
        assertEquals(ChecksumVerifier.sha256(fabricJson()), facts.fabricMetadata().sha256(), "应绑定 Fabric 元数据");
        assertEquals(SERVER.toString(), facts.server().source(), "只记录服务器官方来源");
        assertEquals(List.of(FabricSourceFacts.CLIENT_COORDINATE, FabricSourceFacts.LOADER_COORDINATE,
                        "a:example:1.0", "b:example:1.0"),
                facts.artifacts().stream().map(FabricSourceFacts.ClasspathArtifact::coordinate).toList(),
                "classpath 应以 client、Loader 开头，编译库按坐标排序");
        assertEquals(List.of(FabricMappingLock.SIDECAR_URI, FabricMappingLock.ARCHIVE_URI, MANIFEST, VERSION, META,
                        LOADER_CHECKSUM, CLIENT, LOADER, FABRIC_LIBRARY, MOJANG_LIBRARY),
                transport.requests, "不应下载服务器游戏包或 launcher-only 库");
        assertArrayEquals(MAPPINGS, Files.readAllBytes(output.resolve("mappings.tiny")), "应输出核验后 Tiny 原字节");
        assertArrayEquals(originalLock, Files.readAllBytes(lock), "不得修改用户的锁");
        for (Path path : classpath(output)) {
            assertArrayEquals(JAR, Files.readAllBytes(path), "应保留已验证的官方 JAR 字节");
        }
        Path second = root.resolve("other-invocation");
        var repeated = new FabricSourcePreparation(fixture()).prepare(lock, second);
        assertEquals(facts.identity(), repeated.identity(), "不同目录和调用不影响编译输入身份");
        assertArrayEquals(Files.readAllBytes(factsFile), Files.readAllBytes(second.resolve("sources.json")),
                "编译输入的规范 JSON 应逐字节一致");
        assertFalse(Files.readString(factsFile).contains(root.toString()), "事实不能泄漏绝对路径");
    }

    @Test
    @DisplayName("命中 WCPE 原始客户端时只省去 client GET，私有准备结果与官方下载一致")
    void reusesVerifiedWcpeClientWithoutChangingPreparedSources() throws IOException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path version = createCacheVersion(cache, "1.21.11");
        Path candidate = Files.write(version.resolve("minecraft-client.jar"), JAR);
        assumeSecureCacheFileSystem(version);
        var cacheTime = Files.getLastModifiedTime(cache);
        var versionTime = Files.getLastModifiedTime(version);
        var candidateTime = Files.getLastModifiedTime(candidate);

        Path directOutput = root.resolve("direct");
        FixtureTransport direct = fixture();
        var directFacts = new FabricSourcePreparation(direct).prepare(lock, directOutput);
        Path cachedOutput = root.resolve("cached");
        FixtureTransport cached = fixture();
        cached.responses.put(CLIENT, FabricTransportResponse.status(503));
        List<String> reports = new ArrayList<>();
        var cachedFacts = new FabricSourcePreparation(cached).prepare(lock, cachedOutput, cache.toString(), null,
                reports::add);

        assertEquals(direct.requests.stream().filter(uri -> !uri.equals(CLIENT)).toList(), cached.requests,
                "除 client GET 外，受控官方请求的顺序和内容必须相同");
        assertEquals(directFacts, cachedFacts, "包括官方来源和构件实际摘要在内的事实必须相同");
        assertEquals(directFacts.identity(), cachedFacts.identity(), "下游来源身份必须相同");
        assertArrayEquals(Files.readAllBytes(directOutput.resolve("sources.json")),
                Files.readAllBytes(cachedOutput.resolve("sources.json")), "规范 JSON 必须逐字节一致");
        assertArrayEquals(Files.readAllBytes(directOutput.resolve("mappings.tiny")),
                Files.readAllBytes(cachedOutput.resolve("mappings.tiny")), "Tiny 必须逐字节一致");
        List<Path> directClasspath = classpath(directOutput);
        List<Path> cachedClasspath = classpath(cachedOutput);
        assertEquals(directClasspath.size(), cachedClasspath.size(), "classpath 文件数必须相同");
        for (int index = 0; index < directClasspath.size(); index++) {
            assertEquals(FabricArtifactVerifier.sha256(directClasspath.get(index)),
                    FabricArtifactVerifier.sha256(cachedClasspath.get(index)), "私有构件实际 SHA-256 必须相同");
        }
        assertFalse(Files.isSameFile(candidate, cachedClasspath.get(0)), "私有客户端不能与 WCPE 文件共用对象");
        assertEquals(1, reports.size(), "只报告一次候选结果");
        assertTrue(reports.get(0).startsWith("AICL-FABRIC-WCPE-CACHE-HIT "), "应报告稳定命中码");
        assertFalse(reports.get(0).contains(cache.toString()), "命中报告不得泄漏缓存路径");
        assertArrayEquals(JAR, Files.readAllBytes(candidate), "不得修改 WCPE 客户端字节");
        assertEquals(candidateTime, Files.getLastModifiedTime(candidate), "不得更新 WCPE 客户端修改时间");
        assertEquals(versionTime, Files.getLastModifiedTime(version), "不得写入 WCPE 版本目录");
        assertEquals(cacheTime, Files.getLastModifiedTime(cache), "不得写入 WCPE 缓存根");
        try (var files = Files.walk(cache)) {
            assertEquals(List.of(cache, version, candidate), files.sorted().toList(), "不得在 WCPE 中增删文件");
        }
    }

    @Test
    @DisplayName("官方客户端 SHA-256 与 SHA-1 均匹配时仍只省去 client GET")
    void reusesClientWhenOfficialSha256Matches() throws IOException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path version = createCacheVersion(cache, "1.21.11");
        Files.write(version.resolve("minecraft-client.jar"), JAR);
        assumeSecureCacheFileSystem(version);
        String sha256Json = "\"" + ChecksumVerifier.sha256(JAR) + "\"";
        FixtureTransport direct = fixtureWithClientSha256(sha256Json);
        var directFacts = new FabricSourcePreparation(direct).prepare(lock, root.resolve("direct"));
        FixtureTransport cached = fixtureWithClientSha256(sha256Json);
        cached.responses.put(CLIENT, FabricTransportResponse.status(503));
        List<String> reports = new ArrayList<>();

        var facts = new FabricSourcePreparation(cached)
                .prepare(lock, root.resolve("prepared"), cache.toString(), null, reports::add);

        assertEquals(direct.requests.stream().filter(uri -> !uri.equals(CLIENT)).toList(), cached.requests,
                "匹配两种官方摘要时也只能省去 client GET");
        assertEquals(directFacts.identity(), facts.identity(), "校验可选摘要不得改变同一官方元数据的来源身份");
        assertCacheReport(reports, true, "官方客户端");
    }

    @Test
    @DisplayName("SHA-1 相同但官方 SHA-256 不符时拒绝候选，且同字节的官方下载也必须失败")
    void rejectsClientWhenOfficialSha256DisagreesDespiteMatchingSha1() throws IOException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path version = createCacheVersion(cache, "1.21.11");
        Files.write(version.resolve("minecraft-client.jar"), JAR);
        assumeSecureCacheFileSystem(version);
        FixtureTransport transport = fixtureWithClientSha256("\"" + "f".repeat(64) + "\"");
        List<String> reports = new ArrayList<>();

        var failure = assertThrows(FabricArtifactDownloadException.class, () -> new FabricSourcePreparation(transport)
                .prepare(lock, root.resolve("prepared"), cache.toString(), null, reports::add),
                "不能只靠 SHA-1 接受与官方 SHA-256 不符的同一候选或下载");

        assertEquals("AICL-FABRIC-ARTIFACT-SHA256", failure.code(), "回退下载也必须核对官方 SHA-256");
        assertEquals(1L, transport.requests.stream().filter(CLIENT::equals).count(), "未命中后只尝试一次官方 GET");
        assertCacheReport(reports, false, "SHA-256");
        assertOnlyRootPaths(lock, cache);
    }

    @Test
    @DisplayName("未启用缓存时仍沿用旧语义，不解析原先忽略的可选客户端 SHA-256")
    void ignoresOptionalClientSha256WhenCacheIsDisabled() throws IOException {
        Path lock = writeLock();
        FixtureTransport transport = fixtureWithClientSha256("null");
        List<String> reports = new ArrayList<>();
        Path output = root.resolve("prepared");

        new FabricSourcePreparation(transport).prepare(lock, output, null, null, reports::add);

        assertTrue(reports.isEmpty(), "旧行为不报告缓存结果");
        assertTrue(transport.requests.contains(CLIENT), "旧行为仍走官方下载");
        assertArrayEquals(JAR, Files.readAllBytes(classpath(output).get(0)), "继续使用既有合法 SHA-1 校验的字节");
    }

    @Test
    @DisplayName("classpath 重放拒绝遗漏、重复、替代和同长度篡改，并恢复稳定顺序")
    void verifiesOnlyExactClasspathInCanonicalOrder() throws IOException {
        Path lock = writeLock();
        Path output = root.resolve("prepared");
        new FabricSourcePreparation(fixture()).prepare(lock, output);
        Path facts = output.resolve("sources.json");
        List<Path> files = classpath(output);
        assertEquals(files, FabricSourcePreparation.verifyClasspath(facts,
                List.of(files.get(3), files.get(2), files.get(1), files.get(0))), "返回顺序应该来自规范事实");
        assertThrows(FabricExecutionException.class,
                () -> FabricSourcePreparation.verifyClasspath(facts, files.subList(1, 4)), "拒绝遗漏");
        assertThrows(FabricExecutionException.class,
                () -> FabricSourcePreparation.verifyClasspath(facts,
                        List.of(files.get(0), files.get(0), files.get(2), files.get(3))), "拒绝重复");
        Path foreign = Files.write(root.resolve(files.get(0).getFileName()), JAR);
        assertThrows(FabricExecutionException.class,
                () -> FabricSourcePreparation.verifyClasspath(facts,
                        List.of(foreign, files.get(1), files.get(2), files.get(3))), "拒绝位置替代");
        byte[] modified = jar("module.txt", utf8("tamper"));
        assertEquals(JAR.length, modified.length, "测试必须模拟与原构件长度相同的有效 JAR");
        Files.write(files.get(0), modified);
        var error = assertThrows(FabricArtifactDownloadException.class,
                () -> FabricSourcePreparation.verifyClasspath(facts, files), "必须阻断内容篡改");
        assertEquals("AICL-FABRIC-ARTIFACT-SHA256", error.code(), "应检查实际内容摘要");
        Files.writeString(facts, "\n", StandardOpenOption.APPEND);
        assertThrows(FabricExecutionException.class, () -> FabricSourcePreparation.readFacts(facts),
                "不能将非规范事实作为已完成的准备结果");
    }

    @Test
    @DisplayName("Loader SHA-256 失配时保留预建空输出，清理本次私有暂存")
    void rejectsWrongLoaderDigestAndCleansStagedFiles() throws IOException {
        Path lock = writeLock();
        Path empty = Files.createDirectory(root.resolve("prepared"));
        FixtureTransport fixture = fixture();
        fixture.responses.put(LOADER_CHECKSUM, FabricTransportResponse.ok(utf8("a".repeat(64))));
        var error = assertThrows(FabricArtifactDownloadException.class,
                () -> new FabricSourcePreparation(fixture).prepare(lock, empty), "必须核对 Loader 的实际摘要");
        assertEquals("AICL-FABRIC-ARTIFACT-SHA256", error.code(), "摘要失配应该给出稳定诊断");
        assertTrue(fixture.requests.contains(CLIENT), "客户端已暂存，覆盖对非空私有区的清理");
        assertTrue(fixture.requests.contains(LOADER), "失配来自收到的 Loader 实际字节");
        try (var files = Files.list(empty)) {
            assertEquals(0, files.count(), "不应发布部分结果或标记成功");
        }
        assertOnlyRootPaths(lock, empty);
    }

    @Test
    @DisplayName("官方 Loader 旁车缺失时失败闭锁，不下载客户端或 Loader")
    void rejectsMissingLoaderChecksumWithoutDownloadingCompileArtifacts() throws IOException {
        Path lock = writeLock();
        Path output = root.resolve("prepared");
        FixtureTransport fixture = fixture();
        fixture.responses.put(LOADER_CHECKSUM, FabricTransportResponse.status(404));
        var error = assertThrows(FabricArtifactDownloadException.class,
                () -> new FabricSourcePreparation(fixture).prepare(lock, output), "旁车缺失不得降级");
        assertEquals("AICL-FABRIC-ARTIFACT-HTTP", error.code(), "缺失旁车应准确反映 HTTP 失败");
        assertFalse(fixture.requests.contains(LOADER), "不得下载尚无官方摘要的 Loader");
        assertFalse(fixture.requests.contains(CLIENT), "旁车预检失败应停止构件阶段");
        assertOnlyRootPaths(lock);
    }

    @Test
    @DisplayName("核对 Mojang 客户端摘要，也拒绝具有匹配摘要的非归档构件")
    void rejectsClientDigestMismatchAndInvalidArchives() throws IOException {
        Path lock = writeLock();
        Path output = root.resolve("prepared");
        FixtureTransport clientMismatch = fixture();
        clientMismatch.responses.put(CLIENT, FabricTransportResponse.ok(jar("module.txt", utf8("tamper"))));
        var hash = assertThrows(FabricArtifactDownloadException.class,
                () -> new FabricSourcePreparation(clientMismatch).prepare(lock, output), "必须核对官方客户端摘要");
        assertEquals("AICL-FABRIC-ARTIFACT-SHA1", hash.code(), "不能将 Mojang 的 SHA-1 当作可选项");
        assertOnlyRootPaths(lock);
        FixtureTransport invalidLoader = fixture();
        byte[] notZip = utf8("非归档");
        invalidLoader.responses.put(LOADER_CHECKSUM, FabricTransportResponse.ok(utf8(ChecksumVerifier.sha256(notZip))));
        invalidLoader.responses.put(LOADER, FabricTransportResponse.ok(notZip));
        var archive = assertThrows(FabricArtifactDownloadException.class,
                () -> new FabricSourcePreparation(invalidLoader).prepare(lock, output), "匹配摘要但不是 JAR 也应拒绝");
        assertEquals("AICL-FABRIC-ARTIFACT-FORMAT", archive.code(), "应经过独立归档校验");
        assertOnlyRootPaths(lock);
    }

    @Test
    @DisplayName("拒绝覆盖已有输出，且不修改输入或发出请求")
    void refusesAnExistingNonemptyOutputWithoutContactingTransport() throws IOException {
        Path input = Files.writeString(root.resolve("mapping.lock"), "unchanged input");
        Path output = Files.createDirectory(root.resolve("prepared"));
        Path existing = Files.writeString(output.resolve("sources.json"), "unchanged output");
        assertThrows(FabricExecutionException.class, () -> noTransport().prepare(input, output), "已存在结果必须保留");
        assertEquals("unchanged input", Files.readString(input), "锁不得改写");
        assertEquals("unchanged output", Files.readString(existing), "结果不得覆盖");
        assertFalse(Files.exists(output.resolve("classpath")), "不应创建额外 classpath");
        assertFalse(Files.exists(output.resolve("mappings.tiny")), "不应创建额外映射");
        assertOnlyRootPaths(input, output);
    }

    @Test
    @DisplayName("畸形锁在网络前失败且不产生结果")
    void refusesMalformedInputWithoutPublishingResults() throws IOException {
        Path input = Files.writeString(root.resolve("mapping.lock"), "not JSON");
        Path output = root.resolve("prepared");
        assertThrows(FabricExecutionException.class, () -> noTransport().prepare(input, output), "锁格式错误应闭锁");
        assertTrue(Files.isRegularFile(input), "不应删除用户输入");
        assertOnlyRootPaths(input);
    }

    @Test
    @DisplayName("拒绝通过符号链接读取输入、写入输出或替换 classpath 构件")
    void refusesSymlinksInInputOutputAndClasspath() throws IOException {
        Path lock = writeLock();
        Path realOutput = Files.createDirectory(root.resolve("real"));
        Path link;
        try {
            link = Files.createSymbolicLink(root.resolve("link"), lock);
        } catch (UnsupportedOperationException | IOException exception) {
            assumeTrue(false, "文件系统不支持测试符号链接");
            return;
        }
        assertThrows(FabricExecutionException.class, () -> noTransport().prepare(link, realOutput), "锁不能是符号链接");
        Path outputLink = Files.createSymbolicLink(root.resolve("output-link"), realOutput);
        assertThrows(FabricExecutionException.class, () -> noTransport().prepare(lock, outputLink), "输出不能是符号链接");
        assertThrows(FabricExecutionException.class, () -> noTransport().prepare(lock, outputLink.resolve("sub")),
                "输出祖先不能是符号链接");
        new FabricSourcePreparation(fixture()).prepare(lock, realOutput);
        List<Path> files = classpath(realOutput);
        Path copy = Files.move(files.get(0), root.resolve("copy.jar"));
        Files.createSymbolicLink(files.get(0), copy);
        assertThrows(FabricExecutionException.class,
                () -> FabricSourcePreparation.verifyClasspath(realOutput.resolve("sources.json"), files),
                "即使目标 JAR 内容相同也不能替代为符号链接");
    }

    @Test
    @DisplayName("使用真实 Gradle 用户目录，仅允许选定根本身通过符号链接解析")
    void reusesClientFromResolvedGradleUserHome() throws IOException {
        Path lock = writeLock();
        Path home = root.resolve("actual-home");
        Path cache = defaultCache(home);
        Path version = createCacheVersion(cache, "1.21.11");
        Files.write(version.resolve("minecraft-client.jar"), JAR);
        assumeSecureCacheFileSystem(version);
        Path homeAlias = Files.createSymbolicLink(root.resolve("home-alias"), home);
        FixtureTransport transport = fixture();
        transport.responses.put(CLIENT, FabricTransportResponse.status(503));
        List<String> reports = new ArrayList<>();
        Path output = root.resolve("prepared");

        new FabricSourcePreparation(transport).prepare(lock, output, null, homeAlias.toString(), reports::add);

        assertFalse(transport.requests.contains(CLIENT), "应从实际用户目录命中并跳过下载");
        assertArrayEquals(JAR, Files.readAllBytes(classpath(output).get(0)), "应输出一致的官方客户端原字节");
        assertCacheReport(reports, true, "官方客户端");
    }

    @Test
    @DisplayName("两个同时准备的调用只读同一缓存，结果各自发布")
    void concurrentPreparationsUseIndependentVerifiedCopies() throws Exception {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path version = createCacheVersion(cache, "1.21.11");
        Path client = Files.write(version.resolve("minecraft-client.jar"), JAR);
        assumeSecureCacheFileSystem(version);
        Path alias = Files.createSymbolicLink(root.resolve("cache-alias"), cache);
        Path firstOutput = root.resolve("first");
        Path secondOutput = root.resolve("second");
        var start = new CountDownLatch(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> prepareConcurrently(start, lock, firstOutput, cache));
            var second = pool.submit(() -> prepareConcurrently(start, lock, secondOutput, alias));
            assertEquals(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS), "并行调用的事实应相同");
        } finally {
            pool.shutdownNow();
        }
        Path firstClient = classpath(firstOutput).get(0);
        Path secondClient = classpath(secondOutput).get(0);
        assertFalse(Files.isSameFile(firstClient, secondClient), "并行调用不得共享或硬链接输出文件");
        assertArrayEquals(JAR, Files.readAllBytes(firstClient), "首个调用应持有正确字节");
        assertArrayEquals(JAR, Files.readAllBytes(secondClient), "第二个调用应持有正确字节");
        assertArrayEquals(JAR, Files.readAllBytes(client), "同一共享候选的内容不得改变");
    }

    @Test
    @DisplayName("未启用时不尝试缓存或报告命中，仍发出 client GET")
    void leavesWcpeCacheDisabledByDefault() throws IOException {
        Path lock = writeLock();
        Path home = root.resolve("home");
        Files.write(createCacheVersion(defaultCache(home), "1.21.11").resolve("minecraft-client.jar"), JAR);
        FixtureTransport fixture = fixture();
        List<String> reports = new ArrayList<>();

        new FabricSourcePreparation(fixture).prepare(lock, root.resolve("prepared"), null, null, reports::add);

        assertTrue(reports.isEmpty(), "默认关闭时不得报告候选结果");
        assertTrue(fixture.requests.contains(CLIENT), "默认关闭时应使用官方 GET");
    }

    @ParameterizedTest(name = "[{index}] {0} 应拒绝并回退官方")
    @EnumSource(CacheMiss.class)
    @DisplayName("缓存只读取精确版本、安全父级中长度和摘要都合格的普通文件")
    void fallsBackToOfficialClientForInvalidCacheCandidate(CacheMiss miss) throws IOException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path version = createCacheVersion(cache, miss == CacheMiss.OTHER_VERSION ? "1.21.1" : "1.21.11");
        assumeSecureCacheFileSystem(version);
        Path candidate = version.resolve("minecraft-client.jar");
        switch (miss) {
            case MISSING -> { }
            case OTHER_VERSION -> Files.write(candidate, JAR);
            case LENGTH -> Files.write(candidate, utf8("长度与官方不同"));
            case SHA1 -> {
                byte[] wrong = jar("module.txt", utf8("tamper"));
                assertEquals(JAR.length, wrong.length, "摘要反例必须具有相同长度");
                Files.write(candidate, wrong);
            }
            case SIZE -> {
                try (var channel = Files.newByteChannel(candidate,
                        Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SPARSE))) {
                    channel.position(FabricSourceFacts.MAX_ARTIFACT_BYTES);
                    channel.write(ByteBuffer.wrap(new byte[]{0}));
                }
            }
            case DIRECTORY -> Files.createDirectory(candidate);
            case INNER_LINK -> Files.createSymbolicLink(candidate, Files.write(version.resolve("other.jar"), JAR));
            case OUTER_LINK -> Files.createSymbolicLink(candidate, Files.write(root.resolve("other.jar"), JAR));
            case UNSAFE_PARENT -> {
                Files.write(candidate, JAR);
                Files.setPosixFilePermissions(version, PosixFilePermissions.fromString("rwxrwx---"));
            }
        }

        assertOfficialFallback(lock, cache.toString(), null, miss.reason);
    }

    @ParameterizedTest(name = "[{index}] 子目录 {0} 为符号链接时应回退")
    @ValueSource(strings = {"caches", "fabric-loom", "1.21.11"})
    @DisplayName("拒绝跟随实际 Gradle 用户目录下的各级符号链接")
    void rejectsSymlinksBeneathActualGradleUserHome(String linkedSegment) throws IOException {
        Path lock = writeLock();
        Path home = root.resolve("home");
        Path version = createCacheVersion(defaultCache(home), "1.21.11");
        Files.write(version.resolve("minecraft-client.jar"), JAR);
        assumeSecureCacheFileSystem(version);
        Path segment = switch (linkedSegment) {
            case "caches" -> home.resolve("caches");
            case "fabric-loom" -> defaultCache(home);
            default -> version;
        };
        Path relocated = Files.move(segment, root.resolve("relocated"));
        Files.createSymbolicLink(segment, relocated);

        assertOfficialFallback(lock, null, home.toString(), "安全打开");
    }

    @Test
    @DisplayName("明确选定的缓存根允许组写入时，不能经过该根打开版本目录")
    void rejectsGroupWritableSelectedCacheRoot() throws IOException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path version = createCacheVersion(cache, "1.21.11");
        Files.write(version.resolve("minecraft-client.jar"), JAR);
        assumeSecureCacheFileSystem(version);
        Files.setPosixFilePermissions(cache, PosixFilePermissions.fromString("rwxrwx---"));

        assertOfficialFallback(lock, cache.toString(), null, "父目录");
    }

    @ParameterizedTest(name = "[{index}] 默认位置的 {0} 允许组写入时应回退")
    @ValueSource(strings = {"home", "caches", "fabric-loom"})
    @DisplayName("实际 Gradle 用户目录及其下每级缓存父目录都不能由组写入")
    void rejectsGroupWritableDefaultCacheParents(String writableSegment) throws IOException {
        Path lock = writeLock();
        Path home = root.resolve("home");
        Path version = createCacheVersion(defaultCache(home), "1.21.11");
        Files.write(version.resolve("minecraft-client.jar"), JAR);
        assumeSecureCacheFileSystem(version);
        Path writable = switch (writableSegment) {
            case "home" -> home;
            case "caches" -> home.resolve("caches");
            default -> defaultCache(home);
        };
        Files.setPosixFilePermissions(writable, PosixFilePermissions.fromString("rwxrwx---"));

        assertOfficialFallback(lock, null, home.toString(), "父目录");
    }

    @ParameterizedTest(name = "[{index}] 无效的明确位置不得再选默认目录：{0}")
    @ValueSource(strings = {"", "relative-cache"})
    @DisplayName("明确传入的缓存位置无效时不换用默认位置")
    void doesNotTryDefaultCacheAfterExplicitRootIsRejected(String invalid) throws IOException {
        Path lock = writeLock();
        Path home = root.resolve("home");
        Files.write(createCacheVersion(defaultCache(home), "1.21.11").resolve("minecraft-client.jar"), JAR);

        assertOfficialFallback(lock, invalid, home.toString(), "绝对目录");
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @Timeout(value = 15, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @DisplayName("候选为命名管道时在打开前拒绝，避免阻塞正式下载")
    void rejectsNamedPipeBeforeOpeningCandidate() throws IOException, InterruptedException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path version = createCacheVersion(cache, "1.21.11");
        assumeSecureCacheFileSystem(version);
        createNamedPipe(version.resolve("minecraft-client.jar"));

        assertOfficialFallback(lock, cache.toString(), null, "普通文件");
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @Timeout(value = 15, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @DisplayName("版本路径为命名管道时在打开目录前拒绝，不阻塞官方下载")
    void rejectsNamedPipeInVersionPathBeforeOpeningDirectory() throws IOException, InterruptedException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path version = createCacheVersion(cache, "1.21.11");
        assumeSecureCacheFileSystem(version);
        Files.delete(version);
        createNamedPipe(version);

        assertOfficialFallback(lock, cache.toString(), null, "普通目录");
    }

    private static void createNamedPipe(Path path) throws InterruptedException {
        Process mkfifo;
        try {
            mkfifo = new ProcessBuilder("mkfifo", path.toString()).start();
        } catch (IOException exception) {
            assumeTrue(false, "测试环境没有可执行的 mkfifo");
            return;
        }
        try {
            assertTrue(mkfifo.waitFor(5, TimeUnit.SECONDS), "合成命名管道应及时创建");
            assertEquals(0, mkfifo.exitValue(), "合成命名管道应创建成功");
        } finally {
            mkfifo.destroyForcibly();
        }
    }

    @Test
    @DisplayName("确实无法打开候选文件时回退，不将文件权限异常暴露到报告中")
    void fallsBackWhenCandidateCannotBeRead() throws IOException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path version = createCacheVersion(cache, "1.21.11");
        assumeSecureCacheFileSystem(version);
        Path client = Files.write(version.resolve("minecraft-client.jar"), JAR);
        var permissions = Files.getPosixFilePermissions(client);
        Files.setPosixFilePermissions(client, Set.of());
        try {
            assumeTrue(!Files.isReadable(client), "当前用户可绕过普通文件读权限，无法可靠模拟不可读");
            assertOfficialFallback(lock, cache.toString(), null, "安全打开");
        } finally {
            Files.setPosixFilePermissions(client, permissions);
        }
    }

    @Test
    @DisplayName("匹配官方长度和摘要的非 ZIP 仍不能命中，且客户端下载仍检查归档")
    void rejectsNonZipCandidateEvenWhenOfficialDigestMatches() throws IOException {
        assertMalformedClientJarFallsBack(utf8("非归档客户端"));
    }

    @Test
    @DisplayName("ZIP 条目备注无法解码时放弃候选，仍以同样的归档校验处理官方下载")
    void rejectsClientWhenZipEntryCommentCannotBeDecoded() throws IOException {
        String comment = "fr45-test-entry-comment";
        byte[] invalidJar = jar("module.txt", utf8("sample"), comment);
        byte[] marker = utf8(comment);
        int offset = 0;
        while (offset <= invalidJar.length - marker.length
                && !Arrays.equals(invalidJar, offset, offset + marker.length, marker, 0, marker.length)) {
            offset++;
        }
        assertTrue(offset <= invalidJar.length - marker.length, "归档夹具必须包含条目备注");
        invalidJar[offset] = (byte) 0xff;

        assertMalformedClientJarFallsBack(invalidJar);
    }

    private void assertMalformedClientJarFallsBack(byte[] invalidJar) throws IOException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path version = createCacheVersion(cache, "1.21.11");
        assumeSecureCacheFileSystem(version);
        Files.write(version.resolve("minecraft-client.jar"), invalidJar);
        FixtureTransport transport = fixture(versionJson(mojangArtifact(CLIENT, invalidJar.length, sha1(invalidJar)),
                mojangLibrary("b:example:1.0", mojangArtifact(MOJANG_LIBRARY))));
        transport.responses.put(CLIENT, FabricTransportResponse.ok(invalidJar));
        List<String> reports = new ArrayList<>();
        Path output = root.resolve("prepared");

        var error = assertThrows(FabricArtifactDownloadException.class, () -> new FabricSourcePreparation(transport)
                .prepare(lock, output, cache.toString(), null, reports::add), "非法候选不能削弱官方下载的归档检查");

        assertEquals("AICL-FABRIC-ARTIFACT-FORMAT", error.code(), "官方归档非法应保留原始错误码");
        assertTrue(transport.requests.contains(CLIENT), "候选非归档应回退一次官方 GET");
        assertCacheReport(reports, false, "ZIP");
        assertOnlyRootPaths(lock, cache);
    }

    @Test
    @DisplayName("候选缺失且官方 client GET 同样失败时不留下成功结果")
    void doesNotPublishIfFallbackClientGetFails() throws IOException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Path existingOutput = Files.createDirectory(root.resolve("existing-empty-output"));
        FixtureTransport transport = fixture();
        transport.responses.put(CLIENT, FabricTransportResponse.status(503));
        List<String> reports = new ArrayList<>();

        var error = assertThrows(FabricArtifactDownloadException.class, () -> new FabricSourcePreparation(transport)
                .prepare(lock, existingOutput, cache.toString(), null, reports::add), "官方构件失败不能发布成功清单");

        assertEquals("AICL-FABRIC-ARTIFACT-HTTP", error.code(), "应保留官方下载的失败诊断");
        assertEquals(CLIENT, transport.requests.get(transport.requests.size() - 1), "应回退且失败于 client GET");
        assertCacheReport(reports, false, "不存在");
        try (var files = Files.list(existingOutput)) {
            assertEquals(0, files.count(), "已存在的空输出不得出现临时文件或成功清单");
        }
        assertOnlyRootPaths(lock, existingOutput);
    }

    @ParameterizedTest(name = "[{index}] {0} 应阻止任何缓存尝试")
    @EnumSource(OfficialFailure.class)
    @DisplayName("映射锁在线重放、官方声明和预算必须先通过，不为无效输入报告缓存结果")
    void doesNotConsiderCacheBeforeOfficialPreconditions(OfficialFailure failure) throws IOException {
        Path lock = writeLock();
        Path cache = root.resolve("wcpe-cache");
        Files.write(createCacheVersion(cache, "1.21.11").resolve("minecraft-client.jar"), JAR);
        FixtureTransport transport = fixture();
        switch (failure) {
            case MAPPING_REPLAY -> transport.responses.put(FabricMappingLock.SIDECAR_URI,
                    FabricTransportResponse.ok(utf8("f".repeat(64))));
            case VERSION_DIGEST -> transport.responses.put(VERSION, FabricTransportResponse.ok(utf8("{}")));
            case CLIENT_DIGEST -> transport = fixture(versionJson(mojangArtifact(CLIENT, JAR.length, "bad"),
                    mojangLibrary("b:example:1.0", mojangArtifact(MOJANG_LIBRARY))));
            case CLIENT_SHA256_FORMAT -> transport = fixtureWithClientSha256("\"bad\"");
            case CLIENT_SHA256_NULL -> transport = fixtureWithClientSha256("null");
            case CLIENT_BUDGET -> transport = fixture(versionJson(
                    mojangArtifact(CLIENT, FabricSourceFacts.MAX_ARTIFACT_BYTES + 1, sha1(JAR)),
                    mojangLibrary("b:example:1.0", mojangArtifact(MOJANG_LIBRARY))));
            case TOTAL_BUDGET -> {
                long limit = FabricSourceFacts.MAX_ARTIFACT_BYTES;
                String library = mojangArtifact(MOJANG_LIBRARY, limit, sha1(JAR));
                transport = fixture(versionJson(mojangArtifact(CLIENT, limit, sha1(JAR)), String.join(",",
                        mojangLibrary("b:example:1.0", library), mojangLibrary("b:extra:1.0", library),
                        mojangLibrary("b:more:1.0", library))));
            }
            case LOADER_SIDECAR -> transport.responses.put(LOADER_CHECKSUM, FabricTransportResponse.status(404));
        }
        var preparation = new FabricSourcePreparation(transport);
        Path output = root.resolve("prepared");
        List<String> reports = new ArrayList<>();

        var error = assertThrows(failure.exceptionType,
                () -> preparation.prepare(lock, output, cache.toString(), null, reports::add), "应先拒绝不合格的官方输入");

        String code = error instanceof FabricExecutionException execution ? execution.code()
                : ((FabricArtifactDownloadException) error).code();
        assertEquals(failure.code, code, "不得改变既有失败诊断");
        assertTrue(reports.isEmpty(), "不得报告或尝试候选缓存");
        assertFalse(transport.requests.contains(CLIENT), "预检失败不得发送 client GET");
        assertOnlyRootPaths(lock, cache);
    }

    private FabricSourceFacts prepareConcurrently(CountDownLatch start, Path lock, Path output, Path cache)
            throws InterruptedException {
        FixtureTransport transport = fixture();
        transport.responses.put(CLIENT, FabricTransportResponse.status(503));
        List<String> reports = new ArrayList<>();
        start.countDown();
        assertTrue(start.await(10, TimeUnit.SECONDS), "两个调用应在开始前会合");
        var result = new FabricSourcePreparation(transport).prepare(lock, output, cache.toString(), null, reports::add);
        assertFalse(transport.requests.contains(CLIENT), "并行调用都应从同一缓存命中");
        assertCacheReport(reports, true, "官方客户端");
        return result;
    }

    private void assertOfficialFallback(Path lock, String cache, String home, String reason) throws IOException {
        Path output = root.resolve("prepared");
        FixtureTransport transport = fixture();
        List<String> reports = new ArrayList<>();
        new FabricSourcePreparation(transport).prepare(lock, output, cache, home, reports::add);
        assertEquals(1L, transport.requests.stream().filter(CLIENT::equals).count(), "未命中后只下载一次官方客户端");
        assertArrayEquals(JAR, Files.readAllBytes(classpath(output).get(0)), "只能使用官方下载的正确字节");
        assertCacheReport(reports, false, reason);
    }

    private void assertCacheReport(List<String> reports, boolean hit, String reason) {
        assertEquals(1, reports.size(), "一次缓存尝试只有一条报告");
        String code = hit ? "AICL-FABRIC-WCPE-CACHE-HIT " : "AICL-FABRIC-WCPE-CACHE-MISS ";
        assertTrue(reports.get(0).startsWith(code), "报告应提供稳定命中或未命中码");
        assertTrue(reports.get(0).contains(reason), "报告应提供明确的中文原因");
        assertFalse(reports.get(0).contains(root.toString()), "报告不得泄漏主机路径");
    }

    private static Path defaultCache(Path home) {
        return home.resolve("caches").resolve("fabric-loom");
    }

    private static Path createCacheVersion(Path cache, String version) throws IOException {
        Path directory = cache.resolve(version);
        if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return Files.createDirectories(directory,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        }
        return Files.createDirectories(directory);
    }

    private static void assumeSecureCacheFileSystem(Path version) throws IOException {
        try (var directory = Files.newDirectoryStream(version)) {
            assumeTrue(directory instanceof SecureDirectoryStream<Path> secure
                            && secure.getFileAttributeView(PosixFileAttributeView.class) != null,
                    "文件系统须支持安全目录句柄和 POSIX 权限才能命中");
        }
    }

    private Path writeLock() {
        Path lockPath = root.resolve("mapping.lock");
        FabricMappingLockCodec.write(lockPath, new FabricMappingLock(MAPPING_JAR.length,
                ChecksumVerifier.sha256(MAPPING_JAR), ChecksumVerifier.sha256(MAPPINGS)));
        return lockPath;
    }

    private static FixtureTransport fixture() {
        return fixture(versionJson());
    }

    private static FixtureTransport fixtureWithClientSha256(String sha256Json) {
        String client = "{\"url\":\"%s\",\"size\":%d,\"sha1\":\"%s\",\"sha256\":%s}"
                .formatted(CLIENT, JAR.length, sha1(JAR), sha256Json);
        return fixture(versionJson(client, mojangLibrary("b:example:1.0", mojangArtifact(MOJANG_LIBRARY))));
    }

    private static FixtureTransport fixture(byte[] version) {
        byte[] manifest = utf8("""
                {"versions":[{"id":"1.21.11","type":"release","url":"%s","sha1":"%s"}]}
                """.formatted(VERSION, sha1(version)));
        return new FixtureTransport(Map.of(
                FabricMappingLock.SIDECAR_URI, utf8(ChecksumVerifier.sha256(MAPPING_JAR)),
                FabricMappingLock.ARCHIVE_URI, MAPPING_JAR, MANIFEST, manifest, VERSION, version, META, fabricJson(),
                CLIENT, JAR, LOADER, JAR, LOADER_CHECKSUM, utf8(ChecksumVerifier.sha256(JAR) + "\n"),
                FABRIC_LIBRARY, JAR, MOJANG_LIBRARY, JAR));
    }

    private static byte[] versionJson() {
        return versionJson(mojangArtifact(CLIENT), mojangLibrary("b:example:1.0", mojangArtifact(MOJANG_LIBRARY)));
    }

    private static byte[] versionJson(String client, String libraries) {
        return utf8("""
                {"id":"1.21.11","type":"release","releaseTime":"2025-12-09T00:00:00+00:00",
                 "javaVersion":{"majorVersion":21},"downloads":{"client":%s,"server":%s},
                 "libraries":[%s]}
                """.formatted(client, mojangArtifact(SERVER), libraries));
    }

    private static String mojangLibrary(String coordinate, String artifact) {
        return "{\"name\":\"%s\",\"downloads\":{\"artifact\":%s}}".formatted(coordinate, artifact);
    }

    private static String mojangArtifact(URI uri) {
        return mojangArtifact(uri, JAR.length, sha1(JAR));
    }

    private static String mojangArtifact(URI uri, long length, String digest) {
        return "{\"url\":\"%s\",\"size\":%d,\"sha1\":\"%s\"}".formatted(uri, length, digest);
    }

    private static byte[] fabricJson() {
        return utf8("""
                {"loader":{"version":"0.20.1","stable":true,"maven":"net.fabricmc:fabric-loader:0.20.1"},
                 "intermediary":{"version":"1.21.11","stable":true,"maven":"net.fabricmc:intermediary:1.21.11"},
                 "launcherMeta":{"version":2,"libraries":{"common":[{"name":"a:example:1.0",
                   "url":"https://maven.fabricmc.net/","size":%d,"sha1":"%s","sha256":"%s"}],"client":[],"server":[]},
                  "mainClass":{"client":"net.fabricmc.loader.impl.launch.knot.KnotClient",
                               "server":"net.fabricmc.loader.impl.launch.knot.KnotServer"}}}
                """.formatted(JAR.length, sha1(JAR), ChecksumVerifier.sha256(JAR)));
    }

    private static FabricSourcePreparation noTransport() {
        return new FabricSourcePreparation(uri -> {
            throw new AssertionError("不应请求远程构件：" + uri);
        });
    }

    private void assertOnlyRootPaths(Path... expected) throws IOException {
        try (var files = Files.list(root)) {
            assertEquals(List.of(expected).stream().sorted().toList(), files.sorted().toList(), "不得遗留部分结果或暂存");
        }
    }

    private static List<Path> classpath(Path output) throws IOException {
        try (var files = Files.list(output.resolve("classpath"))) {
            return files.sorted().toList();
        }
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String sha1(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("测试环境不支持 SHA-1", exception);
        }
    }

    private static byte[] jar(String name, byte[] content) {
        return jar(name, content, null);
    }

    private static byte[] jar(String name, byte[] content, String comment) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var zip = new ZipOutputStream(bytes)) {
                var entry = new ZipEntry(name);
                entry.setTime(0);
                entry.setComment(comment);
                zip.putNextEntry(entry);
                zip.write(content);
                zip.closeEntry();
            }
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new AssertionError("无法生成离线测试 JAR", exception);
        }
    }

    private enum CacheMiss {
        MISSING("不存在"),
        OTHER_VERSION("不存在"),
        LENGTH("长度"),
        SHA1("SHA-1"),
        SIZE("大小上限"),
        DIRECTORY("普通文件"),
        INNER_LINK("普通文件"),
        OUTER_LINK("普通文件"),
        UNSAFE_PARENT("版本目录");

        private final String reason;

        CacheMiss(String reason) {
            this.reason = reason;
        }
    }

    private enum OfficialFailure {
        MAPPING_REPLAY(FabricExecutionException.class, "AICL-FABRIC-MAPPING-LOCK"),
        VERSION_DIGEST(FabricExecutionException.class, "AICL-FABRIC-METADATA-DIGEST"),
        CLIENT_DIGEST(FabricExecutionException.class, "AICL-FABRIC-METADATA-FORMAT"),
        CLIENT_SHA256_FORMAT(FabricExecutionException.class, "AICL-FABRIC-METADATA-FORMAT"),
        CLIENT_SHA256_NULL(FabricExecutionException.class, "AICL-FABRIC-METADATA-FORMAT"),
        CLIENT_BUDGET(FabricExecutionException.class, "AICL-FABRIC-SOURCE-PREPARATION"),
        TOTAL_BUDGET(FabricExecutionException.class, "AICL-FABRIC-SOURCE-PREPARATION"),
        LOADER_SIDECAR(FabricArtifactDownloadException.class, "AICL-FABRIC-ARTIFACT-HTTP");

        private final Class<? extends RuntimeException> exceptionType;
        private final String code;

        OfficialFailure(Class<? extends RuntimeException> exceptionType, String code) {
            this.exceptionType = exceptionType;
            this.code = code;
        }
    }

    private static final class FixtureTransport implements FabricExecutionTransport {
        private final List<URI> requests = new ArrayList<>();
        private final Map<URI, FabricTransportResponse> responses = new HashMap<>();

        private FixtureTransport(Map<URI, byte[]> fixtures) {
            fixtures.forEach((uri, bytes) -> responses.put(uri, FabricTransportResponse.ok(bytes)));
        }

        @Override
        public FabricTransportResponse execute(URI uri) {
            throw new AssertionError("准备阶段应为每个请求规定响应上限：" + uri);
        }

        @Override
        public FabricTransportResponse execute(URI uri, long maxBytes) {
            requests.add(uri);
            FabricTransportResponse response = responses.get(uri);
            if (response == null || response.bytes().length > maxBytes) {
                throw new AssertionError("出现未预期地址或限长不符：" + uri);
            }
            return response;
        }
    }
}
