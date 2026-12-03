package cn.allinmc.loom.engine;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** 正式 Fabric 单目标映射锁的执行期解析与锁定重放。 */
public final class FabricMappingLockWorkflow {
    private static final int MAX_META_BYTES = 16 * 1024;
    private static final int MAX_SIDECAR_BYTES = 128;
    private static final Pattern SIDECAR_DIGEST = Pattern.compile("[0-9A-Fa-f]{64}(?:\\r?\\n)?");
    private static final String META_FIELD = "/metaUri";
    private static final String SIDECAR_FIELD = "/sidecarUri";
    private static final String ARCHIVE_FIELD = "/archiveUri";
    private final FabricExecutionTransport transport;

    public FabricMappingLockWorkflow(FabricExecutionTransport transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public FabricMappingLock resolve() {
        verifyMeta();
        String expectedSha256 = readSidecar(FabricMappingLock.SIDECAR_URI);
        byte[] archive = get(FabricMappingLock.ARCHIVE_URI, FabricMappingLock.MAX_ARCHIVE_BYTES, ARCHIVE_FIELD);
        String archiveSha256 = archiveSha256(archive, expectedSha256);
        byte[] tiny = FabricMappingArchive.readTiny(archive);
        return new FabricMappingLock(archive.length, archiveSha256, ChecksumVerifier.sha256(tiny));
    }

    public FabricMappingLock resolveAndWrite(Path path) {
        FabricMappingLock lock = resolve();
        FabricMappingLockCodec.write(path, lock);
        return lock;
    }

    public byte[] replay(FabricMappingLock lock) {
        if (lock == null) {
            throw FabricMappingLock.invalid("/lock", "重放正式映射必须提供锁");
        }
        String expectedSha256 = readSidecar(lock.sidecarUri());
        if (!lock.archiveSha256().equals(expectedSha256)) {
            throw FabricMappingLock.invalid("/archiveSha256", "映射归档旁车摘要与锁不一致");
        }
        byte[] archive = get(lock.archiveUri(), lock.archiveLength(), ARCHIVE_FIELD);
        if (archive.length != lock.archiveLength()) {
            throw FabricMappingLock.invalid("/archiveLength", "映射归档长度与锁不一致");
        }
        archiveSha256(archive, expectedSha256);
        byte[] tiny = FabricMappingArchive.readTiny(archive);
        if (!lock.mappingSha256().equals(ChecksumVerifier.sha256(tiny))) {
            throw FabricMappingLock.invalid("/mappingSha256", "Tiny 映射摘要与锁不一致");
        }
        return tiny;
    }

    private void verifyMeta() {
        var root = FabricMappingLockCodec.strictJson(get(FabricMappingLock.META_URI, MAX_META_BYTES, META_FIELD),
                META_FIELD);
        if (root == null || !root.isArray() || root.size() != 1) {
            throw FabricMappingLock.invalid(META_FIELD, "正式 Intermediary 元数据必须恰好包含一个版本条目");
        }
        var entry = root.get(0);
        if (!entry.isObject() || entry.size() != 3
                || !FabricMappingLock.COORDINATE.equals(entry.path("maven").textValue())
                || !FabricMappingLock.MINECRAFT_VERSION.equals(entry.path("version").textValue())
                || !entry.path("stable").isBoolean() || !entry.path("stable").booleanValue()) {
            throw FabricMappingLock.invalid(META_FIELD, "Intermediary 元数据与精确版本、坐标或稳定性不符");
        }
    }

    private String readSidecar(URI uri) {
        String value = new String(get(uri, MAX_SIDECAR_BYTES, SIDECAR_FIELD), StandardCharsets.US_ASCII);
        if (!SIDECAR_DIGEST.matcher(value).matches()) {
            throw FabricMappingLock.invalid(SIDECAR_FIELD, "映射归档旁车必须只包含一个 SHA-256 摘要");
        }
        return value.substring(0, 64).toLowerCase(Locale.ROOT);
    }

    private byte[] get(URI uri, long limit, String field) {
        FabricTransportResponse response = transport.execute(uri, limit);
        if (response == null || response.statusCode() != 200 || response.redirectLocation() != null) {
            throw FabricMappingLock.invalid(field, "正式映射来源必须直接返回 HTTP 200，不接受重定向");
        }
        long declared = response.declaredLength();
        if (declared <= 0 || declared > limit) {
            throw FabricMappingLock.invalid(field, "正式映射响应声明长度不合法或超过上限");
        }
        byte[] bytes = response.bytes();
        if (bytes.length != declared) {
            throw FabricMappingLock.invalid(field, "正式映射响应长度与声明不一致");
        }
        return bytes;
    }

    private static String archiveSha256(byte[] archive, String expected) {
        String actual = ChecksumVerifier.sha256(archive);
        if (!actual.equals(expected)) {
            throw FabricMappingLock.invalid("/archiveSha256", "映射归档实际 SHA-256 与旁车不一致");
        }
        return actual;
    }
}
