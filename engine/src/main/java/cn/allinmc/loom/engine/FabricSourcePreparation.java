package cn.allinmc.loom.engine;

import static cn.allinmc.loom.engine.FabricSourceFacts.CLIENT_COORDINATE;
import static cn.allinmc.loom.engine.FabricSourceFacts.LOADER_COORDINATE;
import static cn.allinmc.loom.engine.FabricSourceFacts.MAX_ARTIFACT_BYTES;
import static cn.allinmc.loom.engine.FabricSourceFacts.MAX_ARTIFACT_COUNT;
import static cn.allinmc.loom.engine.FabricSourceFacts.MAX_CLASSPATH_BYTES;
import static cn.allinmc.loom.engine.FabricSourceFacts.MAX_FACTS_BYTES;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.ZipException;

/** 为本次编译准备精确版本的官方 classpath 与锁定映射，不执行 Minecraft。 */
public final class FabricSourcePreparation {
    private static final String CLASSPATH_DIRECTORY = "classpath";
    private static final String MAPPINGS_FILE = "mappings.tiny";
    private static final String FACTS_FILE = "sources.json";
    private static final long LOADER_CHECKSUM_BYTES = 1024L;

    private final FabricExecutionTransport transport;
    private final FabricArtifactVerifier verifier = new FabricArtifactVerifier();

    public FabricSourcePreparation(FabricExecutionTransport transport) {
        if (transport == null) {
            throw failure("transport", "传输层不能为空");
        }
        this.transport = transport;
    }

    /** 成功时最后写入 sources.json；现有非空输出不覆盖。 */
    public FabricSourceFacts prepare(Path mappingLock, Path outputDirectory) {
        return prepare(mappingLock, outputDirectory, null, null, null);
    }

    /** 供 Gradle 适配器使用；两个位置均为空引用时不尝试外部缓存。 */
    public FabricSourceFacts prepare(Path mappingLock, Path outputDirectory, String wcpeCacheDirectory,
            String wcpeGradleUserHome, Consumer<String> report) {
        Path input = checkedPath(mappingLock);
        Path output = checkedPath(outputDirectory);
        requireRegularFile(input);
        try {
            existingEmptyOutput(output);
            FabricMappingLock lock = FabricMappingLockCodec.read(input);
            byte[] tiny = new FabricMappingLockWorkflow(transport).replay(lock);
            var cache = new FabricWcpeClientCache(wcpeCacheDirectory, wcpeGradleUserHome, report);
            FabricExecutionMetadata metadata = new FabricExecutionMetadataLoader(transport)
                    .loadExact(FabricSourceFacts.MINECRAFT, FabricSourceFacts.LOADER, cache.enabled());
            try (Workspace workspace = new Workspace(output.getParent())) {
                return prepareWorkspace(workspace, output, lock, tiny, metadata, cache);
            }
        } catch (IOException exception) {
            throw failure("output", "无法准备或发布编译输入", exception);
        }
    }

    private FabricSourceFacts prepareWorkspace(Workspace workspace, Path output, FabricMappingLock lock, byte[] tiny,
            FabricExecutionMetadata metadata, FabricWcpeClientCache cache) throws IOException {
        List<FabricExecutionMetadata.Library> libraries = metadata.compileLibraries().stream()
                .sorted(Comparator.comparing(FabricExecutionMetadata.Library::coordinate))
                .toList();
        long knownBytes = validateDownloads(metadata.clientArtifact(), libraries);
        URI loaderUri = metadata.loaderArtifactUri();
        URI loaderSidecar = URI.create(loaderUri + ".sha256");
        String loaderSha256 = readLoaderSha256(loaderSidecar);
        Path classpath = Files.createDirectory(workspace.path().resolve(CLASSPATH_DIRECTORY));
        FabricArtifactDownloader downloader = new FabricArtifactDownloader(transport, MAX_ARTIFACT_BYTES);
        List<FabricSourceFacts.ClasspathArtifact> artifacts = new ArrayList<>();
        FabricArtifactDownloadRequest client = metadata.clientArtifact();
        if (!cache.enabled() || !stageCachedClient(classpath, artifacts, client, cache)) {
            downloadKnown(classpath, artifacts, CLIENT_COORDINATE, client, downloader);
        }
        byte[] loaderBytes = new FabricArtifactDownloader(
                transport, Math.min(MAX_ARTIFACT_BYTES, MAX_CLASSPATH_BYTES - knownBytes)).download(loaderUri);
        publishStagedArtifact(classpath, artifacts, LOADER_COORDINATE, loaderUri, loaderBytes, null, loaderSha256);
        for (FabricExecutionMetadata.Library library : libraries) {
            downloadKnown(classpath, artifacts, library.coordinate(), library.artifact(), downloader);
        }
        Files.write(workspace.path().resolve(MAPPINGS_FILE), tiny, StandardOpenOption.CREATE_NEW);
        FabricSourceFacts facts = facts(metadata, lock, loaderSidecar, artifacts);
        publish(workspace, output, facts);
        return facts;
    }

    private static long validateDownloads(
            FabricArtifactDownloadRequest client, List<FabricExecutionMetadata.Library> libraries) {
        if (libraries.size() > MAX_ARTIFACT_COUNT - 2) {
            throw failure("classpath", "编译构件数量超过上限");
        }
        long total = requireKnownArtifact(client);
        Set<String> coordinates = new HashSet<>(Set.of(CLIENT_COORDINATE, LOADER_COORDINATE));
        for (FabricExecutionMetadata.Library library : libraries) {
            if (!coordinates.add(library.coordinate())) {
                throw failure("classpath", "编译构件坐标重复");
            }
            total += requireKnownArtifact(library.artifact());
        }
        if (total >= MAX_CLASSPATH_BYTES) {
            throw failure("classpath", "编译构件总大小超过上限或未为 Loader 留出空间");
        }
        return total;
    }

    private static long requireKnownArtifact(FabricArtifactDownloadRequest artifact) {
        if (artifact.expectedLength() <= 0 || artifact.expectedLength() > MAX_ARTIFACT_BYTES
                || (artifact.expectedSha1() == null && artifact.expectedSha256() == null)) {
            throw failure("classpath", "编译构件缺少受限长度或官方摘要");
        }
        return artifact.expectedLength();
    }

    private String readLoaderSha256(URI sidecar) {
        byte[] bytes = new FabricArtifactDownloader(transport, LOADER_CHECKSUM_BYTES).download(sidecar);
        String digest = new String(bytes, StandardCharsets.US_ASCII).strip();
        if (!digest.matches("[0-9a-fA-F]{64}")) {
            throw failure("loader.sha256", "官方 Loader 旁车必须提供 64 位十六进制 SHA-256");
        }
        return digest.toLowerCase(Locale.ROOT);
    }

    private boolean stageCachedClient(Path classpath, List<FabricSourceFacts.ClasspathArtifact> artifacts,
            FabricArtifactDownloadRequest client, FabricWcpeClientCache cache) throws IOException {
        byte[] snapshot = cache.read(classpath, client.expectedLength());
        if (snapshot == null) {
            return false;
        }
        if (client.expectedSha1() != null && !client.expectedSha1().equals(sha1(snapshot))) {
            cache.miss("客户端候选 SHA-1 与官方声明不一致");
            return false;
        }
        String sha256 = ChecksumVerifier.sha256(snapshot);
        if (client.expectedSha256() != null && !client.expectedSha256().equals(sha256)) {
            cache.miss("客户端候选 SHA-256 与官方声明不一致");
            return false;
        }
        String name = FabricSourceFacts.fileName(artifacts.size());
        Path staged = classpath.resolve(name);
        Files.write(staged, snapshot, StandardOpenOption.CREATE_NEW);
        try {
            verifier.verify(staged, client.expectedLength(), client.expectedSha1(), sha256);
        } catch (FabricArtifactDownloadException exception) {
            // 确认归档解析错误来自候选本身；暂存读取、写入或清理失败应继续报错。
            Throwable cause = exception.getCause();
            if (!"AICL-FABRIC-ARTIFACT-FORMAT".equals(exception.code())
                    || !(cause instanceof ZipException || cause instanceof IllegalArgumentException)
                    || !sha256.equals(FabricArtifactVerifier.sha256(staged))) {
                throw exception;
            }
            Files.delete(staged);
            cache.miss("客户端候选不是有效的 ZIP 或 JAR");
            return false;
        }
        artifacts.add(new FabricSourceFacts.ClasspathArtifact(name, CLIENT_COORDINATE, client.uri().toString(),
                sha256, client.expectedLength()));
        cache.hit();
        return true;
    }

    private static String sha1(byte[] bytes) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IOException("运行时不支持 SHA-1", exception);
        }
    }

    private void downloadKnown(
            Path directory, List<FabricSourceFacts.ClasspathArtifact> artifacts, String coordinate,
            FabricArtifactDownloadRequest request, FabricArtifactDownloader downloader) throws IOException {
        byte[] bytes = downloader.download(request);
        publishStagedArtifact(directory, artifacts, coordinate, request.uri(), bytes,
                request.expectedSha1(), request.expectedSha256());
    }

    private void publishStagedArtifact(
            Path directory, List<FabricSourceFacts.ClasspathArtifact> artifacts, String coordinate,
            URI source, byte[] bytes, String expectedSha1, String expectedSha256) throws IOException {
        String sha256 = ChecksumVerifier.sha256(bytes);
        if (expectedSha256 != null && !expectedSha256.equals(sha256)) {
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-SHA256", "sha256", "构件 SHA-256 与官方声明不一致");
        }
        String fileName = FabricSourceFacts.fileName(artifacts.size());
        Path file = directory.resolve(fileName);
        Files.write(file, bytes, StandardOpenOption.CREATE_NEW);
        verifier.verify(file, bytes.length, expectedSha1, sha256);
        artifacts.add(new FabricSourceFacts.ClasspathArtifact(fileName, coordinate, source.toString(),
                sha256, bytes.length));
    }

    private static FabricSourceFacts facts(
            FabricExecutionMetadata metadata, FabricMappingLock lock, URI loaderSidecar,
            List<FabricSourceFacts.ClasspathArtifact> artifacts) {
        FabricArtifactDownloadRequest server = metadata.serverArtifact();
        return new FabricSourceFacts(1, metadata.minecraftVersion(), metadata.loaderVersion(),
                metadata.manifestUri().toString(),
                new FabricSourceFacts.MetadataDocument(metadata.versionUri().toString(), metadata.versionSha256()),
                new FabricSourceFacts.MetadataDocument(metadata.fabricMetaUri().toString(), metadata.fabricMetaSha256()),
                lock.coordinate(), lock.mappingSha256(), loaderSidecar.toString(),
                new FabricSourceFacts.ServerArtifact(server.uri().toString(), server.expectedSha1(),
                        server.expectedLength()), artifacts);
    }

    /** 读取有大小上限的规范事实，并重算 identity。 */
    public static FabricSourceFacts readFacts(Path sourcesJson) {
        Path path = checkedPath(sourcesJson);
        requireRegularFile(path);
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_FACTS_BYTES + 1);
            if (bytes.length > MAX_FACTS_BYTES) {
                throw failure("sources.json", "源码事实超过大小上限");
            }
            return FabricSourceFacts.decode(bytes);
        } catch (IOException exception) {
            throw failure("sources.json", "无法读取或验证源码事实", exception);
        }
    }

    /** 枚举已完成的 classpath 目录，拒绝报告以外的条目，并按规范事实返回顺序。 */
    public static List<Path> verifyClasspathDirectory(Path sourcesJson, Path classpathDirectory) {
        Path factsPath = checkedPath(sourcesJson);
        Path directory = checkedPath(classpathDirectory);
        if (!factsPath.resolveSibling(CLASSPATH_DIRECTORY).equals(directory)) {
            throw failure("classpath", "classpath 目录必须和源码事实同级");
        }
        requireDirectory(directory);
        List<Path> children = new ArrayList<>();
        try (var entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                if (children.size() == MAX_ARTIFACT_COUNT) {
                    throw failure("classpath", "classpath 目录条目超过数量上限");
                }
                children.add(entry);
            }
        } catch (IOException | DirectoryIteratorException exception) {
            throw failure("classpath", "无法读取 classpath 目录", exception);
        }
        return verifyClasspath(factsPath, children);
    }

    /** 核对提供的完整 classpath，并按规范事实返回编译顺序。 */
    public static List<Path> verifyClasspath(Path sourcesJson, List<Path> actualClasspath) {
        Path factsPath = checkedPath(sourcesJson);
        List<FabricSourceFacts.ClasspathArtifact> artifacts = readFacts(factsPath).artifacts();
        if (actualClasspath == null || actualClasspath.size() != artifacts.size()) {
            throw failure("classpath", "classpath 文件数量与源码事实不一致");
        }
        Set<Path> actual = new HashSet<>();
        for (Path path : actualClasspath) {
            if (!actual.add(checkedPath(path))) {
                throw failure("classpath", "classpath 文件不得重复");
            }
        }
        Path directory = factsPath.resolveSibling(CLASSPATH_DIRECTORY);
        List<Path> ordered = new ArrayList<>();
        FabricArtifactVerifier fileVerifier = new FabricArtifactVerifier();
        for (FabricSourceFacts.ClasspathArtifact artifact : artifacts) {
            Path expected = directory.resolve(artifact.fileName());
            if (!actual.remove(expected)) {
                throw failure("classpath", "classpath 文件名或位置与源码事实不一致");
            }
            requireRegularFile(expected);
            fileVerifier.verify(expected, artifact.length(), null, artifact.sha256());
            ordered.add(expected);
        }
        return List.copyOf(ordered);
    }

    private static void publish(Workspace workspace, Path output, FabricSourceFacts facts) throws IOException {
        byte[] contents = FabricSourceFacts.encode(facts);
        List<Path> owned = new ArrayList<>();
        try {
            if (!existingEmptyOutput(output)) {
                owned.add(Files.createDirectory(output));
            }
            Path classpath = output.resolve(CLASSPATH_DIRECTORY);
            owned.add(Files.createDirectory(classpath));
            Path workspaceClasspath = workspace.path().resolve(CLASSPATH_DIRECTORY);
            for (FabricSourceFacts.ClasspathArtifact artifact : facts.artifacts()) {
                copyExclusive(workspaceClasspath.resolve(artifact.fileName()), classpath.resolve(artifact.fileName()), owned);
            }
            copyExclusive(workspace.path().resolve(MAPPINGS_FILE), output.resolve(MAPPINGS_FILE), owned);
            workspace.close();
            Path factsFile = output.resolve(FACTS_FILE);
            try (var out = Files.newOutputStream(factsFile, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                owned.add(factsFile);
                out.write(contents);
            }
        } catch (IOException | RuntimeException exception) {
            for (int index = owned.size() - 1; index >= 0; index--) {
                try {
                    Files.deleteIfExists(owned.get(index));
                } catch (IOException cleanupError) {
                    exception.addSuppressed(cleanupError);
                }
            }
            throw exception;
        }
    }

    private static void copyExclusive(Path from, Path to, List<Path> owned) throws IOException {
        try (var out = Files.newOutputStream(to, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            owned.add(to);
            Files.copy(from, out);
        }
    }

    private static boolean existingEmptyOutput(Path directory) throws IOException {
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        requireDirectory(directory);
        try (var children = Files.newDirectoryStream(directory)) {
            if (children.iterator().hasNext()) {
                throw failure("output", "输出目录已包含内容，拒绝覆盖");
            }
        }
        return true;
    }

    private static Path checkedPath(Path path) {
        if (path == null) {
            throw failure("path", "路径不能为空");
        }
        Path absolute = path.toAbsolutePath();
        if (absolute.getParent() == null || !absolute.equals(absolute.normalize())) {
            throw failure("path", "路径必须明确且不能指向文件系统根");
        }
        for (Path parent = absolute.getParent(); parent != null; parent = parent.getParent()) {
            requireDirectory(parent);
        }
        return absolute;
    }

    private static void requireDirectory(Path directory) {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw failure("path", "路径祖先或输出目录必须是普通目录，不得为符号链接");
        }
    }

    private static void requireRegularFile(Path path) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw failure("path", "输入必须是普通文件，不得为符号链接");
        }
    }

    private static FabricExecutionException failure(String path, String message) {
        return failure(path, message, null);
    }

    private static FabricExecutionException failure(String path, String message, Throwable cause) {
        return new FabricExecutionException("AICL-FABRIC-SOURCE-PREPARATION", path, message, cause);
    }

    private static final class Workspace implements AutoCloseable {
        private final Path path;
        private boolean closed;

        private Workspace(Path parent) throws IOException {
            path = Files.createTempDirectory(parent, ".fabric-prepare-");
        }

        private Path path() {
            return path;
        }

        @Override
        public void close() throws IOException {
            if (!closed) {
                List<Path> entries;
                try (var files = Files.walk(path)) {
                    entries = files.sorted(Comparator.reverseOrder()).toList();
                }
                for (Path entry : entries) {
                    Files.deleteIfExists(entry);
                }
                closed = true;
            }
        }
    }
}
