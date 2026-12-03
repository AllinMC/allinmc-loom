package cn.allinmc.loom.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Fabric 构件校验与不可变对象发布边界。 */
public final class FabricArtifactExecution {
    private final Path root;

    public FabricArtifactExecution(Path root) {
        this.root = root;
    }

    public Path verifyAndPublish(
            FabricInvocationWorkspace workspace,
            Path staged,
            long expectedLength,
            String sha1,
            String sha256) {
        try {
            new FabricArtifactVerifier().verify(staged, expectedLength, sha1, sha256);
            return new FabricImmutableObjectStore(root).publish(
                    workspace, Files.readAllBytes(staged), sha256);
        } catch (RuntimeException | IOException exception) {
            deleteQuietly(staged);
            if (exception instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-PUBLISH", "staged", "无法读取暂存构件", exception);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException | RuntimeException ignored) {
            // 清理失败不影响原始稳定诊断。
        }
    }
}
