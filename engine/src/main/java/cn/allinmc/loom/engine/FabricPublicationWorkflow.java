package cn.allinmc.loom.engine;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.UUID;

/** 编排已验证 Fabric package 候选到不可变 artifact 和 COMMITTED 清单。 */
public final class FabricPublicationWorkflow {
    private static final int MAX_SUMMARY_BYTES = 65_536;

    public FabricPublicationWorkflowResult publish(FabricPublicationRequest request) {
        if (request == null) {
            throw failure(FabricPublicationException.REQUEST_CODE, "request", "发布请求不能为空", null);
        }
        FabricPackageResult packageResult = request.packageResult();
        byte[] packageBytes = validatePackage(packageResult);
        Path storageRoot = request.storageRoot().toAbsolutePath().normalize();
        ArtifactPublicationResult artifact = publishArtifact(request, packageResult, packageBytes);
        ArtifactInvocationManifest verifiedManifest = verifiedManifest(request, artifact);
        Path pending = writePending(storageRoot, verifiedManifest);
        FabricPublicationSummary summary = summary(request, artifact);
        byte[] summaryBytes = FabricPublicationSummaryCodec.write(summary);
        Path summaryPath = pending.getParent().resolve(request.targetToken() + ".fabric-summary.json").normalize();
        writeSummary(summaryPath, summaryBytes);

        try {
            ArtifactManifestPublisher.RecoveryStatus status = ArtifactManifestPublisher.finalizeManifest(
                    storageRoot,
                    request.invocationId(),
                    request.targetToken(),
                    pending,
                    request.limits());
            if (status != ArtifactManifestPublisher.RecoveryStatus.COMMITTED) {
                throw failure(
                        FabricPublicationException.MANIFEST_CODE,
                        "status",
                        "最终清单未进入 COMMITTED",
                        null);
            }
            Path finalManifest = storageRoot.resolve("manifests")
                    .resolve(request.invocationId())
                    .resolve(request.targetToken() + ".json")
                    .normalize();
            ArtifactInvocationManifest committed = readCommitted(finalManifest, request, artifact);
            byte[] committedSummary = readSummary(summaryPath, summary);
            return new FabricPublicationWorkflowResult(
                    artifact,
                    committed,
                    finalManifest,
                    summaryPath,
                    ChecksumVerifier.sha256(committedSummary),
                    committedSummary);
        } catch (FabricPublicationException exception) {
            throw exception;
        } catch (ArtifactManifestException exception) {
            throw failure(
                    FabricPublicationException.MANIFEST_CODE,
                    exception.fieldPath(),
                    "无法提交 Fabric 调用清单",
                    exception);
        } catch (IOException | SecurityException exception) {
            throw failure(
                    FabricPublicationException.MANIFEST_CODE,
                    "final",
                    "无法读取已提交 Fabric 调用清单",
                    exception);
        } catch (RuntimeException exception) {
            throw failure(
                    FabricPublicationException.MANIFEST_CODE,
                    "final",
                    "Fabric 调用清单复验失败",
                    exception);
        }
    }

    private static byte[] validatePackage(FabricPackageResult packageResult) {
        if (packageResult == null) {
            throw failure(FabricPublicationException.PACKAGE_CODE, "packageResult", "package 结果不能为空", null);
        }
        if (packageResult.status() != FabricPackageStatus.VERIFIED || !packageResult.isVerifiable()) {
            throw failure(FabricPublicationException.PACKAGE_CODE, "status", "只有 VERIFIED package 才能发布", null);
        }
        byte[] bytes = packageResult.bytes();
        if (bytes.length != packageResult.length()) {
            throw failure(FabricPublicationException.PACKAGE_CODE, "length", "package 长度事实不一致", null);
        }
        String digest = ChecksumVerifier.sha256(bytes);
        if (!digest.equals(packageResult.sha256())) {
            throw failure(FabricPublicationException.DIGEST_CODE, "sha256", "package 摘要事实不一致", null);
        }
        return bytes;
    }

    private static ArtifactPublicationResult publishArtifact(
            FabricPublicationRequest request, FabricPackageResult packageResult, byte[] packageBytes) {
        ArtifactPublicationRequest publicationRequest = new ArtifactPublicationRequest(
                request.storageRoot(),
                request.invocationId(),
                request.targetToken(),
                packageResult.sha256(),
                request.publicationMode(),
                request.limits());
        try {
            ArtifactPublicationResult result = new ArtifactPublisher().publish(publicationRequest, packageBytes);
            if (!packageResult.sha256().equals(result.sha256()) || packageResult.length() != result.size()) {
                throw failure(FabricPublicationException.DIGEST_CODE, "artifact", "已发布 artifact 事实不一致", null);
            }
            return result;
        } catch (FabricPublicationException exception) {
            throw exception;
        } catch (ArtifactPublicationException exception) {
            throw failure(
                    FabricPublicationException.PUBLISH_CODE,
                    exception.fieldPath(),
                    "无法发布不可变 Fabric artifact",
                    exception);
        } catch (RuntimeException exception) {
            throw failure(
                    FabricPublicationException.PUBLISH_CODE,
                    "artifact",
                    "无法发布不可变 Fabric artifact",
                    exception);
        }
    }

    private static ArtifactInvocationManifest verifiedManifest(
            FabricPublicationRequest request, ArtifactPublicationResult artifact) {
        try {
            return new ArtifactInvocationManifest(
                    1,
                    request.invocationId(),
                    request.targetToken(),
                    ArtifactInvocationManifest.Status.VERIFIED,
                    new ArtifactInvocationManifest.Artifact(
                            artifact.storageKind(),
                            artifact.relativePath(),
                            artifact.sha256(),
                            artifact.size()),
                    new ArtifactInvocationManifest.Inputs(
                            request.inputKey(),
                            request.planSha256(),
                            request.targetIdentity()),
                    null);
        } catch (ArtifactManifestException exception) {
            throw failure(
                    FabricPublicationException.MANIFEST_CODE,
                    exception.fieldPath(),
                    "无法构造 VERIFIED Fabric 调用清单",
                    exception);
        }
    }

    private static Path writePending(Path storageRoot, ArtifactInvocationManifest manifest) {
        try {
            return ArtifactManifestPublisher.writePending(storageRoot, manifest);
        } catch (ArtifactManifestException exception) {
            throw failure(
                    FabricPublicationException.MANIFEST_CODE,
                    exception.fieldPath(),
                    "无法写入 Fabric 待发布清单",
                    exception);
        } catch (RuntimeException exception) {
            throw failure(
                    FabricPublicationException.MANIFEST_CODE,
                    "pending",
                    "无法写入 Fabric 待发布清单",
                    exception);
        }
    }

    private static FabricPublicationSummary summary(
            FabricPublicationRequest request, ArtifactPublicationResult artifact) {
        return new FabricPublicationSummary(
                1,
                request.targetIdentity(),
                request.toolchainIdentity(),
                request.mappingIdentity(),
                request.provenanceIdentity(),
                request.inputKey(),
                request.planSha256(),
                request.compileIdentity(),
                request.remapIdentity(),
                request.overlayIdentity(),
                new FabricPublicationSummary.Result(
                        artifact.storageKind(),
                        artifact.relativePath(),
                        artifact.sha256(),
                        artifact.size()));
    }

    private static void writeSummary(Path summaryPath, byte[] expectedBytes) {
        if (expectedBytes.length > MAX_SUMMARY_BYTES) {
            throw failure(FabricPublicationException.SUMMARY_CODE, "summary", "摘要超过大小限制", null);
        }
        try {
            if (Files.exists(summaryPath, LinkOption.NOFOLLOW_LINKS)) {
                ensureRegularSummary(summaryPath);
                byte[] existing = Files.readAllBytes(summaryPath);
                if (!Arrays.equals(existing, expectedBytes)) {
                    throw failure(FabricPublicationException.CONFLICT_CODE, "summary", "已有 Fabric 摘要内容冲突", null);
                }
                FabricPublicationSummaryCodec.read(existing);
                return;
            }
            Path temporary = summaryPath.resolveSibling(
                    "." + summaryPath.getFileName() + "." + UUID.randomUUID() + ".tmp");
            try {
                Files.write(temporary, expectedBytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                byte[] reread = Files.readAllBytes(temporary);
                if (!Arrays.equals(reread, expectedBytes)) {
                    throw failure(FabricPublicationException.SUMMARY_CODE, "summary", "摘要暂存复验失败", null);
                }
                try {
                    Files.createLink(summaryPath, temporary);
                } catch (FileAlreadyExistsException exception) {
                    ensureRegularSummary(summaryPath);
                    byte[] existing = Files.readAllBytes(summaryPath);
                    if (!Arrays.equals(existing, expectedBytes)) {
                        throw failure(FabricPublicationException.CONFLICT_CODE, "summary", "摘要竞争内容冲突", exception);
                    }
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
            FabricPublicationSummaryCodec.read(Files.readAllBytes(summaryPath));
        } catch (FabricPublicationException exception) {
            throw exception;
        } catch (IOException | SecurityException exception) {
            throw failure(FabricPublicationException.SUMMARY_CODE, "summary", "无法写入 Fabric 摘要", exception);
        } catch (RuntimeException exception) {
            throw failure(FabricPublicationException.SUMMARY_CODE, "summary", "Fabric 摘要复验失败", exception);
        }
    }

    private static void ensureRegularSummary(Path summaryPath) throws IOException {
        if (Files.isSymbolicLink(summaryPath)
                || !Files.isRegularFile(summaryPath, LinkOption.NOFOLLOW_LINKS)
                || Files.size(summaryPath) > MAX_SUMMARY_BYTES) {
            throw failure(FabricPublicationException.SUMMARY_CODE, "summary", "Fabric 摘要必须是受限普通文件", null);
        }
    }

    private static byte[] readSummary(Path summaryPath, FabricPublicationSummary expected) throws IOException {
        ensureRegularSummary(summaryPath);
        byte[] bytes = Files.readAllBytes(summaryPath);
        FabricPublicationSummary actual = FabricPublicationSummaryCodec.read(bytes);
        if (!actual.equals(expected)) {
            throw failure(FabricPublicationException.CONFLICT_CODE, "summary", "Fabric 摘要复验不一致", null);
        }
        return bytes;
    }

    private static ArtifactInvocationManifest readCommitted(
            Path finalManifest, FabricPublicationRequest request, ArtifactPublicationResult artifact) throws IOException {
        if (!Files.isRegularFile(finalManifest, LinkOption.NOFOLLOW_LINKS)) {
            throw failure(FabricPublicationException.MANIFEST_CODE, "final", "最终清单不存在", null);
        }
        ArtifactInvocationManifest manifest = ArtifactManifestCodec.read(Files.readAllBytes(finalManifest));
        if (manifest.status() != ArtifactInvocationManifest.Status.COMMITTED
                || !request.invocationId().equals(manifest.invocationId())
                || !request.targetToken().equals(manifest.targetToken())
                || manifest.artifact() == null
                || !artifact.sha256().equals(manifest.artifact().sha256())
                || artifact.size() != manifest.artifact().size()
                || !artifact.relativePath().equals(manifest.artifact().relativePath())) {
            throw failure(FabricPublicationException.MANIFEST_CODE, "final", "最终清单事实与发布结果不一致", null);
        }
        return manifest;
    }

    private static FabricPublicationException failure(
            String code, String fieldPath, String message, Throwable cause) {
        return new FabricPublicationException(code, fieldPath, message, cause);
    }
}
