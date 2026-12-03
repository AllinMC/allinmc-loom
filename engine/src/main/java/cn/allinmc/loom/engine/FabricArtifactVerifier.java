package cn.allinmc.loom.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.zip.ZipFile;

/** 校验本地 Fabric 构件的路径、归档格式、长度和摘要。 */
public final class FabricArtifactVerifier {
    public void verify(Path path, long expectedLength, String sha1, String sha256) {
        if (path == null || expectedLength < 0 || !isRegular(path)) {
            throw failure("AICL-FABRIC-ARTIFACT-PATH", "path", "构件必须是普通文件且不得为符号链接");
        }
        try (ZipFile ignored = new ZipFile(path.toFile())) {
            ignored.entries().asIterator().forEachRemaining(entry -> { });
        } catch (IOException | RuntimeException exception) {
            throw failure("AICL-FABRIC-ARTIFACT-FORMAT", "path", "构件不是有效 ZIP/JAR", exception);
        }
        try {
            long actualLength = Files.size(path);
            if (actualLength != expectedLength) {
                throw failure("AICL-FABRIC-ARTIFACT-LENGTH", "expectedLength", "构件长度与声明不一致");
            }
            if (sha1 != null && !sha1.equalsIgnoreCase(digest(path, "SHA-1"))) {
                throw failure("AICL-FABRIC-ARTIFACT-SHA1", "sha1", "构件 SHA-1 与声明不一致");
            }
            if (sha256 != null && !sha256.equalsIgnoreCase(sha256(path))) {
                throw failure("AICL-FABRIC-ARTIFACT-SHA256", "sha256", "构件 SHA-256 与声明不一致");
            }
        } catch (IOException exception) {
            throw failure("AICL-FABRIC-ARTIFACT-PATH", "path", "构件无法读取", exception);
        }
    }

    private static boolean isRegular(Path path) {
        try {
            return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(path);
        } catch (SecurityException exception) {
            return false;
        }
    }

    /** 流式计算普通输入的 SHA-256，不跟随最后一级符号链接。 */
    public static String sha256(Path path) throws IOException {
        return digest(path, "SHA-256");
    }

    private static String digest(Path path, String algorithm) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) >= 0) {
                    if (count > 0) {
                        digest.update(buffer, 0, count);
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IOException("运行时不支持摘要算法", exception);
        }
    }

    private static FabricArtifactDownloadException failure(String code, String path, String message) {
        return new FabricArtifactDownloadException(code, path, message);
    }

    private static FabricArtifactDownloadException failure(
            String code, String path, String message, Throwable cause) {
        return new FabricArtifactDownloadException(code, path, message, cause);
    }
}
