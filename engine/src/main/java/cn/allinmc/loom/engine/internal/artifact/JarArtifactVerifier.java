package cn.allinmc.loom.engine.internal.artifact;

import cn.allinmc.loom.engine.ArtifactPublicationException;
import cn.allinmc.loom.engine.ArtifactPublicationRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.function.BiFunction;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 负责暂存和已发布 JAR 的只读检查，不认领路径，也不发布或清理文件。 */
public final class JarArtifactVerifier {
    public static final String MANIFEST_ENTRY = "META-INF/MANIFEST.MF";

    private JarArtifactVerifier() {
    }

    public record Facts(long length, String digest) {
    }

    public static Facts inspect(Path file, ArtifactPublicationRequest.Limits limits, String fieldPath,
            BiFunction<Path, String, BasicFileAttributes> readAttributes) {
        BasicFileAttributes attributes = readAttributes.apply(file, fieldPath);
        if (attributes == null || attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            throw formatFailure(fieldPath, "构件必须是普通文件且不得为符号链接", null);
        }
        long initialSize;
        try {
            initialSize = Files.size(file);
        } catch (IOException | SecurityException exception) {
            throw publishFailure(fieldPath, "无法读取构件长度", exception);
        }
        if (initialSize > limits.maxBytes()) {
            throw formatFailure(fieldPath, "构件超过最大字节限制", null);
        }
        String digest = digest(file, limits.maxBytes(), fieldPath);
        validateZip(file, limits, fieldPath);
        long finalSize;
        try {
            finalSize = Files.size(file);
        } catch (IOException | SecurityException exception) {
            throw publishFailure(fieldPath, "无法复验构件长度", exception);
        }
        if (finalSize > limits.maxBytes() || finalSize != initialSize) {
            throw formatFailure(fieldPath, "构件在验证过程中发生长度变化", null);
        }
        return new Facts(finalSize, digest);
    }

    public static Facts verifyPublished(Path path, long expectedLength, String expectedDigest,
            ArtifactPublicationRequest.Limits limits, String fieldPath,
            BiFunction<Path, String, BasicFileAttributes> readAttributes) {
        BasicFileAttributes attributes = readAttributes.apply(path, fieldPath);
        if (attributes == null) {
            throw conflictFailure(fieldPath, "已发布对象在复验前消失", null);
        }
        if (attributes.isSymbolicLink()) {
            throw new ArtifactPublicationException(
                    ArtifactPublicationException.PATH_CODE, fieldPath, "已发布对象不得是符号链接", null);
        }
        if (!attributes.isRegularFile()) {
            throw conflictFailure(fieldPath, "已发布对象必须是普通文件", null);
        }
        Facts actual;
        try {
            actual = inspect(path, limits, fieldPath, readAttributes);
        } catch (ArtifactPublicationException exception) {
            throw conflictFailure(fieldPath, "已发布对象格式或摘要复验失败", exception);
        }
        if (actual.length() != expectedLength || !actual.digest().equals(expectedDigest)) {
            throw conflictFailure(fieldPath, "已发布对象长度或摘要不匹配", null);
        }
        return actual;
    }

    private static String digest(Path file, long maxBytes, String fieldPath) {
        MessageDigest messageDigest;
        try {
            messageDigest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw publishFailure(fieldPath, "运行时缺少 SHA-256", exception);
        }
        long count = 0L;
        byte[] buffer = new byte[8192];
        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read == 0) {
                    continue;
                }
                count += read;
                if (count > maxBytes) {
                    throw formatFailure(fieldPath, "构件超过最大字节限制", null);
                }
                messageDigest.update(buffer, 0, read);
            }
        } catch (ArtifactPublicationException exception) {
            throw exception;
        } catch (IOException | SecurityException exception) {
            throw publishFailure(fieldPath, "无法读取构件字节", exception);
        }
        return HexFormat.of().formatHex(messageDigest.digest());
    }

    private static void validateZip(Path file, ArtifactPublicationRequest.Limits limits, String fieldPath) {
        boolean manifest = false;
        try (ZipFile zip = new ZipFile(file.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int count = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                count++;
                if (count > limits.maxEntries()) {
                    throw formatFailure(fieldPath, "构件条目数量超过限制", null);
                }
                if (entry.getName().length() > limits.maxEntryNameLength()) {
                    throw formatFailure(fieldPath, "构件条目名称超过限制", null);
                }
                if (MANIFEST_ENTRY.equals(entry.getName())) {
                    manifest = true;
                }
            }
            if (!manifest) {
                throw formatFailure(fieldPath, "构件必须包含 META-INF/MANIFEST.MF", null);
            }
        } catch (ArtifactPublicationException exception) {
            throw exception;
        } catch (IOException | SecurityException exception) {
            throw formatFailure(fieldPath, "构件不是可读的 ZIP/JAR", exception);
        }
    }

    private static ArtifactPublicationException formatFailure(String fieldPath, String detail, Throwable cause) {
        return new ArtifactPublicationException(ArtifactPublicationException.FORMAT_CODE, fieldPath, detail, cause);
    }

    private static ArtifactPublicationException publishFailure(String fieldPath, String detail, Throwable cause) {
        return new ArtifactPublicationException(ArtifactPublicationException.PUBLISH_CODE, fieldPath, detail, cause);
    }

    private static ArtifactPublicationException conflictFailure(String fieldPath, String detail, Throwable cause) {
        return new ArtifactPublicationException(ArtifactPublicationException.CONFLICT_CODE, fieldPath, detail, cause);
    }
}
