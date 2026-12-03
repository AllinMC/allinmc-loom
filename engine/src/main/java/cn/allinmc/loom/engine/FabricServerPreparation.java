package cn.allinmc.loom.engine;

import static cn.allinmc.loom.engine.FabricServerFiles.failure;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipFile;

/** 仅为精确 Fabric 服务端目标物化本次调用已验证的运行输入。 */
public final class FabricServerPreparation {
    private static final String TARGET = "fabric-1-21-11";
    private static final int MAX_EULA_BYTES = 65_536;
    private static final int MAX_LOCK_BYTES = 16 * 1024;
    private static final int MAX_TINY_BYTES = 16 * 1024 * 1024;
    private static final int MAX_ARCHIVE_BYTES = (int) FabricSourceFacts.MAX_ARTIFACT_BYTES;
    private static final long MAX_RUNTIME_BYTES = FabricSourceFacts.MAX_CLASSPATH_BYTES;
    private static final byte[] TINY_HEADER = "tiny\t2\t0\tofficial\tintermediary".getBytes(StandardCharsets.US_ASCII);
    private final FabricExecutionTransport transport;
    private final FabricArtifactVerifier verifier = new FabricArtifactVerifier();

    public FabricServerPreparation(FabricExecutionTransport transport) {
        if (transport == null) {
            throw failure("METADATA", "transport", "缺少受控传输层");
        }
        this.transport = transport;
    }

    public FabricServerInputs prepare(Request request) {
        if (request == null || !TARGET.equals(request.targetToken())) {
            throw failure("TARGET", "targetToken", "仅支持 Minecraft 1.21.11 与 Fabric Loader 0.20.1 的精确服务端目标");
        }
        try {
            ArtifactPathRules.token(request.invocationId(), "invocationId");
        } catch (ArtifactManifestException exception) {
            throw failure("TARGET", "invocationId", "调用标识必须是受控的单段路径标识");
        }
        byte[] eula = acceptedEula(request.eulaFile());
        Path workspace = FabricServerFiles.path(request.runDirectory(), "WORKSPACE", "runDirectory");
        FabricServerFiles.requireDirectory(workspace.getParent(), "WORKSPACE", "runDirectory");
        if (Files.exists(workspace, LinkOption.NOFOLLOW_LINKS)) {
            throw failure("WORKSPACE", "runDirectory", "服务端运行目录已存在，不能复用或覆盖");
        }
        Path sources = FabricServerFiles.path(request.sourcesDirectory(), "METADATA", "sources.json");
        FabricSourceFacts facts = sourceFacts(sources);
        try {
            FabricServerFiles.createDirectory(workspace);
            Path game = FabricServerFiles.createDirectory(workspace.resolve("game"));
            Path mods = FabricServerFiles.createDirectory(game.resolve("mods"));
            Path inputs = FabricServerFiles.createDirectory(workspace.resolve("inputs"));
            Path mappings = copyLockedTiny(request, sources, facts, inputs);
            FabricServerPublication.Mod mod = new FabricServerPublication().verify(request, facts, inputs);
            var metadata = loadMetadata(facts);
            var budget = new RuntimeBudget();
            String loaderSha256 = loadLoaderChecksum(facts.loaderChecksumSource());
            byte[] loaderBytes = loadPreparedLoader(sources, facts, metadata, loaderSha256, budget);
            Path loader = inputs.resolve("loader.jar");
            FabricServerFiles.write(loader, loaderBytes);
            verifyJar(loader, loaderBytes.length, null, loaderSha256, "LOADER", "loader");
            requireMainClass(loader, metadata.mainClass());
            var runtime = new ArrayList<Path>();
            runtime.add(loader);
            var runtimeFacts = new ArrayList<Map<String, Object>>();
            addPreparedLibraries(sources, facts, metadata.common(), inputs, budget, runtime, runtimeFacts);
            var server = metadata.serverArtifact();
            Path serverJar = inputs.resolve("server.jar");
            Map<String, Object> serverFact = downloadJar(server, serverJar, budget, "serverJar");
            FabricServerArchives.verifyBundler(serverJar);
            addServerLibraries(metadata.serverOnly(), inputs, budget, runtime, runtimeFacts);
            FabricServerFiles.write(mods.resolve("mod.jar"), mod.bytes());
            FabricServerFiles.write(game.resolve("eula.txt"), eula);
            return new FabricServerInputs(game, serverJar, mappings, runtime, metadata.mainClass(), mod.id(),
                    provenance(facts, metadata, serverFact, loaderSha256, loaderBytes.length, runtimeFacts, mod));
        } catch (IOException | SecurityException exception) {
            throw failure("WORKSPACE", "runDirectory", "无法创建或写入调用独占的服务端运行目录");
        }
    }

    private static byte[] acceptedEula(Path file) {
        byte[] bytes = FabricServerFiles.read(file, MAX_EULA_BYTES, "EULA", "eulaFile");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException exception) {
            throw failure("EULA", "eulaFile", "EULA 必须是合法 UTF-8 普通文件");
        }
        int accepted = 0;
        for (String line : text.split("\r\n|\r|\n", -1)) {
            int first = 0;
            while (first < line.length() && (line.charAt(first) == ' ' || line.charAt(first) == '\t')) {
                first++;
            }
            if (line.codePoints().anyMatch(character -> character != '\t' && Character.isISOControl(character))) {
                throw failure("EULA", "eulaFile", "EULA 不允许隐藏控制字符");
            }
            if ("eula=true".equals(line)) {
                accepted++;
            } else if (first != line.length() && line.charAt(first) != '#' && line.charAt(first) != '!') {
                throw failure("EULA", "eulaFile", "EULA 只能包含一个明确的 eula=true 以及注释或空行");
            }
        }
        if (accepted != 1) {
            throw failure("EULA", "eulaFile", "EULA 必须且只能明确同意一次");
        }
        return bytes;
    }

    private static FabricSourceFacts sourceFacts(Path sources) {
        byte[] bytes = FabricServerFiles.read(sources.resolve("sources.json"), FabricSourceFacts.MAX_FACTS_BYTES,
                "METADATA", "sources.json");
        try {
            return FabricSourceFacts.decode(bytes);
        } catch (IOException | FabricExecutionException exception) {
            throw failure("METADATA", "sources.json", "无法解码本次编译准备的规范来源事实");
        }
    }

    private static Path copyLockedTiny(Request request, Path sources, FabricSourceFacts facts, Path inputs) throws IOException {
        byte[] lockBytes = FabricServerFiles.read(request.mappingLock(), MAX_LOCK_BYTES, "MAPPING", "mappingLock");
        Path lockSnapshot = inputs.resolve("mapping.lock");
        FabricServerFiles.write(lockSnapshot, lockBytes);
        FabricMappingLock lock;
        try {
            lock = FabricMappingLockCodec.read(lockSnapshot);
        } catch (FabricExecutionException exception) {
            throw failure("MAPPING", "mappingLock", "正式 v2 映射锁格式、来源或目标不一致");
        }
        byte[] tiny = FabricServerFiles.read(sources.resolve("mappings.tiny"), MAX_TINY_BYTES, "MAPPING", "mappings.tiny");
        int header = TINY_HEADER.length;
        boolean namespace = tiny.length > header && Arrays.equals(tiny, 0, header, TINY_HEADER, 0, header)
                && (tiny[header] == '\n' || (tiny.length > header + 1 && tiny[header] == '\r' && tiny[header + 1] == '\n'));
        if (!namespace || !lock.coordinate().equals(facts.mappingCoordinate())
                || !lock.mappingSha256().equals(facts.mappingSha256()) || !lock.mappingSha256().equals(ChecksumVerifier.sha256(tiny))) {
            throw failure("MAPPING", "mappings.tiny", "运行 Tiny 必须与同次准备、锁摘要和 official 到 intermediary 命名空间一致");
        }
        Path destination = inputs.resolve("mappings.tiny");
        FabricServerFiles.write(destination, tiny);
        return destination;
    }

    private FabricExecutionMetadataLoader.ServerMetadata loadMetadata(FabricSourceFacts facts) {
        FabricExecutionMetadataLoader.ServerMetadata metadata;
        try {
            metadata = new FabricExecutionMetadataLoader(transport).loadServerExact();
        } catch (FabricExecutionException | FabricArtifactDownloadException exception) {
            throw failure("METADATA", "metadata", "无法验证精确服务端及其运行库的官方元数据");
        }
        var server = metadata.serverArtifact();
        if (!facts.manifestSource().equals(metadata.manifestUri().toString())
                || !facts.versionMetadata().equals(new FabricSourceFacts.MetadataDocument(metadata.versionUri().toString(), metadata.versionSha256()))
                || !facts.fabricMetadata().equals(new FabricSourceFacts.MetadataDocument(metadata.fabricUri().toString(), metadata.fabricSha256()))
                || !facts.server().equals(new FabricSourceFacts.ServerArtifact(server.uri().toString(), server.expectedSha1(), server.expectedLength()))
                || !facts.loaderChecksumSource().equals(metadata.loaderUri() + ".sha256")) {
            throw failure("METADATA", "sources.json", "服务端官方元数据或构件声明与同次准备事实不一致");
        }
        if (metadata.common().size() + metadata.serverOnly().size() + 1 > FabricSourceFacts.MAX_ARTIFACT_COUNT) {
            throw failure("METADATA", "metadata", "运行构件数量超过上限");
        }
        return metadata;
    }

    private String loadLoaderChecksum(String sidecar) {
        try {
            byte[] bytes = new FabricArtifactDownloader(transport, 256).download(URI.create(sidecar));
            String hash = new String(bytes, StandardCharsets.US_ASCII).strip();
            if (hash.matches("[0-9a-fA-F]{64}")) {
                return hash.toLowerCase(Locale.ROOT);
            }
        } catch (FabricArtifactDownloadException exception) {
            throw failure("LOADER", "loader", "无法获取正式 Loader 的 SHA-256 旁车");
        }
        throw failure("LOADER", "loader", "正式 Loader 旁车不是有效的 SHA-256");
    }

    private static byte[] loadPreparedLoader(Path sources, FabricSourceFacts facts,
            FabricExecutionMetadataLoader.ServerMetadata metadata, String digest, RuntimeBudget budget) {
        var declared = facts.artifacts().get(1);
        if (!declared.source().equals(metadata.loaderUri().toString()) || !declared.sha256().equals(digest)) {
            throw failure("LOADER", "loader", "准备的 Loader 来源或摘要与正式旁车不一致");
        }
        return readPreparedJar(sources, declared, budget, "LOADER", "loader");
    }

    private static byte[] readPreparedJar(Path sources, FabricSourceFacts.ClasspathArtifact declared, RuntimeBudget budget,
            String code, String field) {
        budget.consume(declared.length(), field);
        byte[] bytes = FabricServerFiles.read(sources.resolve("classpath").resolve(declared.fileName()),
                (int) declared.length(), code, field);
        if (declared.length() != bytes.length || !declared.sha256().equals(ChecksumVerifier.sha256(bytes))) {
            throw failure(code, field, "准备的运行构件实际长度或 SHA-256 不一致");
        }
        return bytes;
    }

    private static void requireMainClass(Path loader, String mainClass) {
        try (var zip = new ZipFile(loader.toFile())) {
            var entry = zip.getEntry(mainClass.replace('.', '/') + ".class");
            if (entry == null || entry.isDirectory() || entry.getSize() <= 0) {
                throw failure("LOADER", "mainClass", "已校验的 Loader 不含正式服务端入口类");
            }
        } catch (IOException exception) {
            throw failure("LOADER", "mainClass", "无法读取已校验 Loader 的服务端入口类");
        }
    }

    private void addPreparedLibraries(Path sources, FabricSourceFacts facts,
            List<FabricExecutionMetadata.Library> common, Path inputs, RuntimeBudget budget,
            List<Path> runtime, List<Map<String, Object>> runtimeFacts) throws IOException {
        var prepared = new HashMap<String, FabricSourceFacts.ClasspathArtifact>();
        for (var artifact : facts.artifacts()) {
            prepared.put(artifact.coordinate(), artifact);
        }
        for (var library : common) {
            var declared = prepared.get(library.coordinate());
            var expected = library.artifact();
            if (declared == null || !declared.source().equals(expected.uri().toString())
                    || !declared.sha256().equals(expected.expectedSha256()) || declared.length() != expected.expectedLength()) {
                throw failure("ARTIFACT", "libraries", "准备的公共库与精确官方运行库声明不一致");
            }
            byte[] bytes = readPreparedJar(sources, declared, budget, "ARTIFACT", "libraries");
            Path jar = inputs.resolve(FabricSourceFacts.fileName(runtime.size()));
            FabricServerFiles.write(jar, bytes);
            verifyJar(jar, bytes.length, expected.expectedSha1(), declared.sha256(), "ARTIFACT", "libraries");
            runtime.add(jar);
            runtimeFacts.add(libraryFact(library.coordinate(), "common", expected, bytes.length, declared.sha256()));
        }
    }

    private void addServerLibraries(List<FabricExecutionMetadata.Library> serverOnly, Path inputs, RuntimeBudget budget,
            List<Path> runtime, List<Map<String, Object>> runtimeFacts) throws IOException {
        for (var library : serverOnly) {
            Path jar = inputs.resolve(FabricSourceFacts.fileName(runtime.size()));
            var result = new HashMap<>(downloadJar(library.artifact(), jar, budget, "libraries"));
            result.put("coordinate", library.coordinate());
            result.put("scope", "server");
            runtimeFacts.add(Map.copyOf(result));
            runtime.add(jar);
        }
    }

    private Map<String, Object> downloadJar(FabricArtifactDownloadRequest request, Path destination, RuntimeBudget budget,
            String field) throws IOException {
        long limit = Math.min(MAX_ARCHIVE_BYTES, budget.remaining);
        if (limit == 0 || request.expectedLength() > limit) {
            throw failure("ARTIFACT", field, "运行构件单件或总字节数超过上限");
        }
        byte[] bytes;
        try {
            var downloader = new FabricArtifactDownloader(transport, limit);
            bytes = request.expectedLength() == 0 ? downloader.download(request.uri()) : downloader.download(request);
        } catch (FabricArtifactDownloadException exception) {
            throw failure("ARTIFACT", field, "无法按正式声明完整下载并验证构件");
        }
        budget.consume(bytes.length, field);
        String sha256 = ChecksumVerifier.sha256(bytes);
        if (request.expectedSha256() != null && !request.expectedSha256().equals(sha256)) {
            throw failure("ARTIFACT", field, "实际运行构件与官方 SHA-256 不一致");
        }
        FabricServerFiles.write(destination, bytes);
        verifyJar(destination, bytes.length, request.expectedSha1(), sha256, "ARTIFACT", field);
        return Map.of("source", request.uri().toString(), "length", bytes.length, "sha1", request.expectedSha1(), "sha256", sha256);
    }

    private void verifyJar(Path jar, long length, String sha1, String sha256, String code, String field) {
        try {
            verifier.verify(jar, length, sha1, sha256);
        } catch (FabricArtifactDownloadException exception) {
            throw failure(code, field, "运行构件归档格式、长度或摘要不一致");
        }
    }

    private static Map<String, Object> libraryFact(String coordinate, String scope, FabricArtifactDownloadRequest request,
            long length, String sha256) {
        return Map.of("coordinate", coordinate, "scope", scope, "source", request.uri().toString(), "length", length,
                "sha1", request.expectedSha1(), "sha256", sha256);
    }

    private static Map<String, Object> provenance(FabricSourceFacts facts, FabricExecutionMetadataLoader.ServerMetadata metadata,
            Map<String, Object> server, String loaderSha256, long loaderLength, List<Map<String, Object>> libraries,
            FabricServerPublication.Mod mod) {
        return Map.of(
                "preparedSourcesSha256", facts.identity(), "manifestSource", facts.manifestSource(),
                "mojangMetadata", Map.of("source", facts.versionMetadata().source(), "sha256", facts.versionMetadata().sha256()),
                "fabricMetadata", Map.of("source", facts.fabricMetadata().source(), "sha256", facts.fabricMetadata().sha256()),
                "server", server,
                "loader", Map.of("coordinate", FabricSourceFacts.LOADER_COORDINATE, "source", metadata.loaderUri().toString(),
                        "checksumSource", facts.loaderChecksumSource(), "length", loaderLength, "sha256", loaderSha256),
                "runtimeLibraries", List.copyOf(libraries),
                "mappings", Map.of("coordinate", facts.mappingCoordinate(), "source", FabricMappingLock.ARCHIVE_URI.toString(),
                        "sha256", facts.mappingSha256(), "sourceNamespace", "official", "targetNamespace", "intermediary"),
                "mod", Map.of("id", mod.id(), "length", mod.bytes().length, "sha256", mod.sha256(),
                        "entrypoints", mod.entrypoints(), "source", mod.relativeSource(), "namespace", "intermediary"));
    }

    private static final class RuntimeBudget {
        private long remaining = MAX_RUNTIME_BYTES;

        void consume(long length, String field) {
            if (length <= 0 || length > remaining || length > MAX_ARCHIVE_BYTES) {
                throw failure("ARTIFACT", field, "运行构件单件或总字节数超过上限");
            }
            remaining -= length;
        }
    }

    /** 同一调用的用户许可文件、编译准备、映射锁、发布与工作区输入。 */
    public record Request(Path runDirectory, Path eulaFile, Path sourcesDirectory, Path mappingLock, Path packageJar,
                          Path publishResult, Path publicationRoot, String invocationId, String targetToken) {
    }
}
