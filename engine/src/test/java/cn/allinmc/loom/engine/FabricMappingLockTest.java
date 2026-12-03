package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FabricMappingLockTest {
    private static final URI META = URI.create("https://meta.fabricmc.net/v2/versions/intermediary/1.21.11");
    private static final URI ARCHIVE = URI.create(
            "https://maven.fabricmc.net/net/fabricmc/intermediary/1.21.11/intermediary-1.21.11-v2.jar");
    private static final URI SIDECAR = URI.create(ARCHIVE + ".sha256");
    private static final String META_JSON = """
            [{"maven":"net.fabricmc:intermediary:1.21.11","version":"1.21.11","stable":true}]
            """;
    private static final String ENTRY = "mappings/mappings.tiny";
    private static final byte[] TINY = utf8("tiny\t2\t0\tofficial\tintermediary\nc\ta\tnet/minecraft/class_1\n");

    @TempDir
    Path temporary;

    @Test
    @DisplayName("正式锁固定精确元数据及 classifier 归档，重复 pin 字节一致，重放不访问 Meta")
    void pinsDeterministicallyAndReplaysOnlyLockedSources() throws IOException {
        byte[] archive = archive(ENTRY, TINY);
        var transport = remote(archive);
        var workflow = new FabricMappingLockWorkflow(transport);
        Path lockPath = temporary.resolve("gradle/allinmc-loom.fabric-mapping.lock");
        FabricMappingLock lock = workflow.resolveAndWrite(lockPath);
        assertEquals(List.of(META, SIDECAR, ARCHIVE), transport.requests);
        assertEquals("net.fabricmc:intermediary:1.21.11", lock.coordinate());
        assertEquals(sha256(TINY), lock.mappingSha256());
        assertEquals(sha256(archive), lock.archiveSha256());
        assertEquals(archive.length, lock.archiveLength());
        assertEquals(lock, FabricMappingLockCodec.read(lockPath));
        byte[] first = Files.readAllBytes(lockPath);
        workflow.resolveAndWrite(lockPath);
        assertArrayEquals(first, Files.readAllBytes(lockPath));

        var replayTransport = new TestTransport(Map.of(SIDECAR, sidecar(archive), ARCHIVE,
                FabricTransportResponse.ok(archive)));
        var replay = new FabricMappingLockWorkflow(replayTransport);
        assertArrayEquals(TINY, replay.replay(FabricMappingLockCodec.read(lockPath)));
        assertEquals(List.of(SIDECAR, ARCHIVE), replayTransport.requests);
    }

    @Test
    @DisplayName("锁解析拒绝替代来源、路径、浮动版本、未知字段、重复键与尾随内容")
    void rejectsNonCanonicalSourcesAndStrictJsonViolations() throws IOException {
        byte[] archive = archive(ENTRY, TINY);
        Path lockPath = temporary.resolve("fabric-mapping.lock");
        new FabricMappingLockWorkflow(remote(archive)).resolveAndWrite(lockPath);
        String json = Files.readString(lockPath);
        for (String invalid : List.of(
                json.replace(META.toString(), "https://meta.fabricmc.net/v2/versions/intermediary/latest"),
                json.replace(ARCHIVE.toString(), "https://maven.fabricmc.net:443/elsewhere.jar"),
                json.replace(ARCHIVE.toString(), "https://example.invalid/elsewhere.jar"),
                json.replace(META.toString(), "file:///tmp/meta.json"),
                json.replace(SIDECAR.toString(), "/tmp/archive.jar.sha256"),
                json.replace("0.20.1", "latest"),
                json.replace("\"official\"", "\"named\""),
                json.replace(sha256(archive), "not-a-digest"),
                json.replace("[ \"official\", \"intermediary\" ]", "[ \"official\" ]"),
                json.replace("\"schemaVersion\" : 2", "\"schemaVersion\" : 1"),
                "{\"unexpected\":true," + json.substring(1),
                "{\"schemaVersion\":2," + json.substring(1),
                json + "{}")) {
            Files.writeString(lockPath, invalid);
            assertThrows(FabricExecutionException.class, () -> FabricMappingLockCodec.read(lockPath));
        }
    }

    @Test
    @DisplayName("Meta 只接受精确单一 stable 条目，不再要求不存在的 gameVersion，也不会回退选版")
    void rejectsOtherMetadataShapesBeforeFetchingArtifacts() {
        for (String json : List.of(
                "[]", "{}", META_JSON.strip() + "{}",
                META_JSON.replace("true", "false"),
                META_JSON.replace("true", "\"true\""),
                META_JSON.replace("1.21.11", "latest"),
                META_JSON.replace("\"stable\"", "\"stable\":true,\"stable\""),
                META_JSON.replace("\"stable\"", "\"extra\":true,\"stable\""),
                META_JSON.strip().replace("]", ",{}]"))) {
            var transport = new TestTransport(Map.of(META, FabricTransportResponse.ok(utf8(json))));
            assertThrows(FabricExecutionException.class, () -> new FabricMappingLockWorkflow(transport).resolve());
            assertEquals(List.of(META), transport.requests);
        }
    }

    @Test
    @DisplayName("SHA-256 旁车及真实长度须匹配，禁止跟随重定向")
    void rejectsMissingChecksumsRedirectsAndFalseLengths() throws IOException {
        byte[] archive = archive(ENTRY, TINY);
        for (FabricTransportResponse response : List.of(
                FabricTransportResponse.status(404),
                FabricTransportResponse.ok(utf8("0".repeat(63))),
                FabricTransportResponse.ok(utf8("0".repeat(64))),
                FabricTransportResponse.redirect(URI.create("https://example.invalid/archive.jar.sha256")))) {
            var transport = new TestTransport(Map.of(META, FabricTransportResponse.ok(utf8(META_JSON)),
                    SIDECAR, response, ARCHIVE, FabricTransportResponse.ok(archive)));
            assertThrows(FabricExecutionException.class, () -> new FabricMappingLockWorkflow(transport).resolve());
            assertFalse(transport.requests.contains(URI.create("https://example.invalid/archive.jar.sha256")));
        }
        var transport = new TestTransport(Map.of(META, FabricTransportResponse.ok(utf8(META_JSON)),
                SIDECAR, sidecar(archive), ARCHIVE,
                FabricTransportResponse.withLength(200, archive, archive.length + 1)));
        assertThrows(FabricExecutionException.class, () -> new FabricMappingLockWorkflow(transport).resolve());
    }

    @Test
    @DisplayName("归档必须完整且映射条目唯一、命名安全、大小受限并使用精确 Tiny v2 头")
    void refusesMalformedOverlimitAndDuplicateZipEntries() throws IOException {
        byte[] valid = archive(ENTRY, TINY);
        byte[] duplicate = archive(ENTRY, TINY, "xappings/mappings.tiny", TINY);
        replaceZipEntryName(duplicate, "xappings/mappings.tiny", ENTRY);
        byte[] mismatchedName = valid.clone();
        mismatchedName[30] = 'x';
        byte[] excessTail = Arrays.copyOf(valid, valid.length + 1);
        for (byte[] rejected : List.of(
                utf8("not a ZIP"), Arrays.copyOf(valid, valid.length - 22), duplicate, mismatchedName, excessTail,
                archive("elsewhere.tiny", TINY),
                archive(ENTRY, TINY, "../other", new byte[0]),
                archive(ENTRY, utf8("tiny\t2\t0\tintermediary\tofficial\nc\ta\tb\n")),
                archive(ENTRY, utf8("v1\tofficial\tintermediary\nCLASS\ta\tb\n")),
                archive(ENTRY, new byte[16 * 1024 * 1024 + 1]))) {
            assertThrows(FabricExecutionException.class, () -> new FabricMappingLockWorkflow(remote(rejected)).resolve());
        }
    }

    @Test
    @DisplayName("内容漂移使重放失败，失败 pin 保留原锁且不留临时输出")
    void neverReplacesExistingLockOnFailedPin() throws IOException {
        byte[] archive = archive(ENTRY, TINY);
        Path lockPath = temporary.resolve("fabric-mapping.lock");
        new FabricMappingLockWorkflow(remote(archive)).resolveAndWrite(lockPath);
        FabricMappingLock lock = FabricMappingLockCodec.read(lockPath);
        byte[] original = Files.readAllBytes(lockPath);
        byte[] changed = archive(ENTRY, utf8("tiny\t2\t0\tofficial\tintermediary\nc\ta\tb\n"));
        var changedWorkflow = new FabricMappingLockWorkflow(remote(changed));
        assertThrows(FabricExecutionException.class, () -> changedWorkflow.replay(lock));
        String wrongTiny = Files.readString(lockPath).replace(sha256(TINY), "0".repeat(64));
        Files.writeString(lockPath, wrongTiny);
        FabricMappingLock wrongTinyLock = FabricMappingLockCodec.read(lockPath);
        assertThrows(FabricExecutionException.class, () -> new FabricMappingLockWorkflow(remote(archive)).replay(wrongTinyLock));
        Files.write(lockPath, original);
        byte[] malformed = archive(ENTRY, utf8("bad tiny"));
        assertThrows(FabricExecutionException.class,
                () -> new FabricMappingLockWorkflow(remote(malformed)).resolveAndWrite(lockPath));
        assertArrayEquals(original, Files.readAllBytes(lockPath));
        try (var files = Files.list(temporary)) {
            assertEquals(List.of(lockPath), files.toList());
        }
    }

    private static TestTransport remote(byte[] archive) {
        return new TestTransport(Map.of(META, FabricTransportResponse.ok(utf8(META_JSON)),
                SIDECAR, sidecar(archive), ARCHIVE, FabricTransportResponse.ok(archive)));
    }

    private static FabricTransportResponse sidecar(byte[] archive) {
        return FabricTransportResponse.ok(utf8(sha256(archive) + "\n"));
    }

    private static byte[] archive(String entry, byte[] bytes, Object... more) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
            addEntry(zip, entry, bytes);
            for (int i = 0; i < more.length; i += 2) {
                addEntry(zip, (String) more[i], (byte[]) more[i + 1]);
            }
        }
        return buffer.toByteArray();
    }

    private static void addEntry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        var entry = new ZipEntry(name);
        entry.setTime(0);
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    private static void replaceZipEntryName(byte[] zip, String original, String replacement) {
        byte[] match = utf8(original);
        byte[] changed = utf8(replacement);
        for (int i = 0; i <= zip.length - match.length; i++) {
            if (Arrays.equals(zip, i, i + match.length, match, 0, match.length)) {
                System.arraycopy(changed, 0, zip, i, changed.length);
            }
        }
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }

    private static final class TestTransport implements FabricExecutionTransport {
        private final Map<URI, FabricTransportResponse> responses;
        private final List<URI> requests = new ArrayList<>();

        TestTransport(Map<URI, FabricTransportResponse> responses) {
            this.responses = responses;
        }

        @Override
        public FabricTransportResponse execute(URI uri) {
            throw new AssertionError("正式映射请求必须明确指定读取上限");
        }

        @Override
        public FabricTransportResponse execute(URI uri, long limit) {
            requests.add(uri);
            FabricTransportResponse response = responses.get(uri);
            if (response == null || limit <= 0 || limit > 16 * 1024 * 1024) {
                throw new AssertionError("请求使用了未批准的地址或无效上限: " + uri);
            }
            return response;
        }
    }
}
