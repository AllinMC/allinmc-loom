package cn.allinmc.loom.engine;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** 校验 package 产出的 JAR 字节、结构、长度和 SHA-256。 */
public final class FabricPackageVerifier {
    public void verify(byte[] bytes, long expectedLength, String sha256) {
        if (bytes == null) {
            throw failure(FabricPackageException.FORMAT_CODE, "bytes", "JAR 字节不能为空");
        }
        if (expectedLength != bytes.length) {
            throw failure(FabricPackageException.LENGTH_CODE, "length", "JAR 长度与声明不一致");
        }
        if (sha256 == null || !sha256.equalsIgnoreCase(ChecksumVerifier.sha256(bytes))) {
            throw failure(FabricPackageException.SHA256_CODE, "sha256", "JAR SHA-256 与声明不一致");
        }
        structure(bytes);
    }

    static Facts structure(byte[] bytes) {
        Set<String> names = new HashSet<>();
        List<String> orderedNames = new ArrayList<>();
        Map<String, Long> timestamps = new LinkedHashMap<>();
        byte[] manifest = null;
        try (InputStream input = new ByteArrayInputStream(bytes);
                ZipInputStream zip = new ZipInputStream(input, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                String name = FabricPackageEntry.normalizeName(entry.getName());
                if (!names.add(name)) {
                    throw failure(FabricPackageException.DUPLICATE_ENTRY_CODE, name, "JAR 包含重复 entry");
                }
                orderedNames.add(name);
                timestamps.put(name, entry.getTime());
                if (entry.getMethod() != ZipEntry.DEFLATED) {
                    throw failure(FabricPackageException.FORMAT_CODE, name, "JAR 压缩策略不是 DEFLATED");
                }
                java.io.ByteArrayOutputStream content = new java.io.ByteArrayOutputStream();
                int count;
                while ((count = zip.read(buffer)) >= 0) {
                    if (count > 0) {
                        content.write(buffer, 0, count);
                    }
                }
                if ("META-INF/MANIFEST.MF".equals(name)) {
                    manifest = content.toByteArray();
                }
                zip.closeEntry();
            }
        } catch (FabricPackageException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw failure(FabricPackageException.FORMAT_CODE, "bytes", "JAR 不是有效 ZIP/JAR", exception);
        }
        if (manifest == null) {
            throw failure(FabricPackageException.FORMAT_CODE, "META-INF/MANIFEST.MF", "JAR 缺少 manifest");
        }
        return new Facts(orderedNames, manifest, timestamps, "DEFLATED");
    }

    private static FabricPackageException failure(String code, String field, String message) {
        return new FabricPackageException(code, field, message);
    }

    private static FabricPackageException failure(
            String code, String field, String message, Throwable cause) {
        return new FabricPackageException(code, field, message, cause, false);
    }

    static final class Facts {
        private final List<String> names;
        private final byte[] manifest;
        private final Map<String, Long> timestamps;
        private final String compressionMethod;

        Facts(List<String> names, byte[] manifest, Map<String, Long> timestamps, String compressionMethod) {
            this.names = names;
            this.manifest = manifest;
            this.timestamps = timestamps;
            this.compressionMethod = compressionMethod;
        }

        List<String> names() {
            return names;
        }

        byte[] manifest() {
            return manifest;
        }

        Map<String, Long> timestamps() {
            return timestamps;
        }

        String compressionMethod() {
            return compressionMethod;
        }
    }
}
