package cn.allinmc.loom.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/** Fabric 调用级唯一暂存工作区。 */
public final class FabricInvocationWorkspace {
    private final Path workDirectory;

    private FabricInvocationWorkspace(Path workDirectory) {
        this.workDirectory = workDirectory;
    }

    public static FabricInvocationWorkspace create(Path root, String invocationId, String target) {
        if (root == null || invocationId == null || invocationId.isBlank()
                || target == null || target.isBlank()) {
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-PATH", "workspace", "工作区参数不能为空");
        }
        try {
            Path work = root.toAbsolutePath().normalize()
                    .resolve("invocations")
                    .resolve(invocationId + "-" + UUID.randomUUID())
                    .resolve("targets")
                    .resolve(target)
                    .resolve("work");
            Files.createDirectories(work);
            return new FabricInvocationWorkspace(work);
        } catch (IOException | RuntimeException exception) {
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-PATH", "workspace", "无法创建调用工作区", exception);
        }
    }

    public Path workDirectory() {
        return workDirectory;
    }

    public Path stage(String name, byte[] bytes) {
        if (name == null || name.isBlank() || name.contains("/") || name.contains("\\")
                || name.equals(".") || name.equals("..") || bytes == null) {
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-PATH", "stage", "暂存名称或字节非法");
        }
        Path staged = workDirectory.resolve(name).normalize();
        if (!staged.getParent().equals(workDirectory)) {
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-PATH", "stage", "暂存路径必须位于当前工作区");
        }
        try {
            return Files.write(staged, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException | RuntimeException exception) {
            throw new FabricArtifactDownloadException(
                    "AICL-FABRIC-ARTIFACT-PATH", "stage", "无法创建暂存文件", exception);
        }
    }
}
