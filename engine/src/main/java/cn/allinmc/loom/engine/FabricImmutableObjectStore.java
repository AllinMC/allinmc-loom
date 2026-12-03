package cn.allinmc.loom.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Fabric 内容寻址不可变对象存储。 */
public final class FabricImmutableObjectStore {
    private final Path root;

    public FabricImmutableObjectStore(Path root) {
        if (root == null) {
            throw failure("root", "对象根路径不能为空");
        }
        this.root = root.toAbsolutePath().normalize();
    }

    public Path publish(FabricInvocationWorkspace workspace, byte[] bytes, String digest) {
        if (workspace == null || bytes == null || digest == null
                || !digest.matches("[0-9a-fA-F]{64}")) {
            throw failure("publish", "对象发布参数非法");
        }
        String expected = digest.toLowerCase(Locale.ROOT);
        if (!expected.equals(sha256(bytes))) {
            throw conflict("digest", "对象字节与声明摘要不一致");
        }
        Path object = root.resolve("objects").resolve("sha256").resolve(expected);
        try {
            Files.createDirectories(object.getParent());
            if (Files.exists(object)) {
                if (Files.isRegularFile(object) && expected.equals(sha256(Files.readAllBytes(object)))) {
                    return object;
                }
                throw conflict("digest", "既有对象与声明摘要冲突");
            }
            Path staged = workspace.stage("publish-" + expected + ".tmp", bytes);
            try {
                Files.move(staged, object, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.FileAlreadyExistsException exception) {
                if (Files.isRegularFile(object) && expected.equals(sha256(Files.readAllBytes(object)))) {
                    Files.deleteIfExists(staged);
                    return object;
                }
                throw conflict("digest", "既有对象与声明摘要冲突");
            }
            return object;
        } catch (FabricArtifactDownloadException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-PUBLISH", "object", "无法发布不可变对象", exception);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder result = new StringBuilder(64);
            for (byte item : digest) {
                result.append(String.format(Locale.ROOT, "%02x", item));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行时不支持 SHA-256", exception);
        }
    }

    private static FabricArtifactDownloadException failure(String path, String message) {
        return new FabricArtifactDownloadException("AICL-FABRIC-ARTIFACT-PATH", path, message);
    }

    private static FabricArtifactDownloadException conflict(String path, String message) {
        return new FabricArtifactDownloadException("AICL-FABRIC-ARTIFACT-CONFLICT", path, message);
    }
}
