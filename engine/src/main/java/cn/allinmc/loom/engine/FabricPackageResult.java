package cn.allinmc.loom.engine;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** 已关闭并复验的 Fabric JAR 候选结果。 */
public final class FabricPackageResult {
    private final byte[] bytes;
    private final String sha256;
    private final long length;
    private final List<String> entryNames;
    private final String manifestBytes;
    private final Map<String, Long> entryTimestamps;
    private final String compressionMethod;
    private final FabricPackageStatus status;

    FabricPackageResult(
            byte[] bytes,
            String sha256,
            List<String> entryNames,
            byte[] manifestBytes,
            Map<String, Long> entryTimestamps,
            String compressionMethod,
            FabricPackageStatus status) {
        this.bytes = Arrays.copyOf(Objects.requireNonNull(bytes, "bytes"), bytes.length);
        this.sha256 = Objects.requireNonNull(sha256, "sha256");
        this.length = bytes.length;
        this.entryNames = List.copyOf(entryNames);
        this.manifestBytes = new String(
                Objects.requireNonNull(manifestBytes, "manifestBytes"), StandardCharsets.UTF_8);
        this.entryTimestamps = Collections.unmodifiableMap(new LinkedHashMap<>(entryTimestamps));
        this.compressionMethod = Objects.requireNonNull(compressionMethod, "compressionMethod");
        this.status = Objects.requireNonNull(status, "status");
    }

    public byte[] bytes() {
        return Arrays.copyOf(bytes, bytes.length);
    }

    public byte[] jarBytes() {
        return bytes();
    }

    public String sha256() {
        return sha256;
    }

    public String digest() {
        return sha256;
    }

    public long length() {
        return length;
    }

    public long size() {
        return length;
    }

    public List<String> entryNames() {
        return entryNames;
    }

    public String manifestBytes() {
        return manifestBytes;
    }

    public Map<String, Long> entryTimestamps() {
        return entryTimestamps;
    }

    public String compressionMethod() {
        return compressionMethod;
    }

    public FabricPackageStatus status() {
        return status;
    }

    public boolean isVerifiable() {
        return status == FabricPackageStatus.VERIFIED;
    }

    public Optional<byte[]> committedManifest() {
        return Optional.empty();
    }

    public boolean formalPublicationAttempted() {
        return false;
    }

    public String stepIdentity() {
        return "package";
    }

    public String serializedText() {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }
}
