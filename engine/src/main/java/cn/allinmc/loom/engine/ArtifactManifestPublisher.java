package cn.allinmc.loom.engine;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.UUID;

/** 负责构件调用清单的待发布、提交、恢复分类和显式清理。 */
public final class ArtifactManifestPublisher {
    private ArtifactManifestPublisher() {
    }

    public enum RecoveryStatus {
        COMMITTED,
        INCOMPLETE,
        CORRUPT,
        UNKNOWN
    }

    public static Path writePending(Path storageRoot, ArtifactInvocationManifest manifest) {
        if (manifest == null) {
            throw manifestError(ArtifactManifestException.FORMAT_CODE, "manifest", "清单不能为空");
        }
        if (manifest.status() != ArtifactInvocationManifest.Status.PREPARED
                && manifest.status() != ArtifactInvocationManifest.Status.VERIFIED) {
            throw manifestError(ArtifactManifestException.SEMANTICS_CODE, "status", "待发布清单状态不受支持");
        }
        Path root = resolveStorageRoot(storageRoot);
        Path invocation = root.resolve(ArtifactPublisher.INVOCATIONS_DIRECTORY).resolve(manifest.invocationId());
        Path target = root.resolve(ArtifactPublisher.INVOCATIONS_DIRECTORY)
                .resolve(manifest.invocationId())
                .resolve(ArtifactPublisher.TARGETS_DIRECTORY)
                .resolve(manifest.targetToken());
        ensureDirectory(root, "storageRoot");
        ensureDirectory(root.resolve(ArtifactPublisher.INVOCATIONS_DIRECTORY), "invocations");
        ensureDirectory(invocation, "invocationId");
        verifyOwner(invocation.resolve(ArtifactPublisher.OWNER_MARKER_NAME), manifest.invocationId());
        ensureDirectory(root.resolve("manifests"), "manifests");
        Path manifestDirectory = root.resolve("manifests").resolve(manifest.invocationId());
        ensureDirectory(manifestDirectory, "manifestDirectory");
        ensureDirectory(target.resolve(ArtifactPublisher.WORK_DIRECTORY), "work");
        ensureDirectory(target.resolve(ArtifactPublisher.OUTPUTS_DIRECTORY), "outputs");
        byte[] bytes = ArtifactManifestCodec.write(manifest);
        for (int attempt = 0; attempt < 32; attempt++) {
            Path pending = manifestDirectory.resolve(
                    "." + manifest.targetToken() + "." + UUID.randomUUID() + ".json.tmp");
            try {
                Files.write(pending, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return pending;
            } catch (FileAlreadyExistsException exception) {
                continue;
            } catch (IOException | SecurityException exception) {
                throw unknown("pending", "无法创建待发布清单", exception);
            }
        }
        throw unknown("pending", "无法分配唯一待发布清单名称", null);
    }

    public static RecoveryStatus finalizeManifest(
            Path storageRoot,
            String invocationId,
            String targetToken,
            Path pending,
            ArtifactPublicationRequest.Limits limits) {
        return finalizeManifest(storageRoot, invocationId, targetToken, pending, limits, Files::deleteIfExists);
    }

    static RecoveryStatus finalizeManifestForTest(
            Path storageRoot,
            String invocationId,
            String targetToken,
            Path pending,
            ArtifactPublicationRequest.Limits limits,
            RecoveryPathDeleter deleter) {
        return finalizeManifest(storageRoot, invocationId, targetToken, pending, limits, deleter);
    }

    private static RecoveryStatus finalizeManifest(
            Path storageRoot,
            String invocationId,
            String targetToken,
            Path pending,
            ArtifactPublicationRequest.Limits limits,
            RecoveryPathDeleter deleter) {
        Context context = context(storageRoot, invocationId, targetToken, false);
        verifyOwner(context.ownerMarker(), invocationId);
        Path pendingPath = validatePendingPath(context, pending);
        if (attributes(pendingPath, "pending") == null) {
            throw incomplete("pending", "待发布清单尚未形成完整文件", null);
        }
        ArtifactInvocationManifest manifest = readManifest(pendingPath, "pending");
        validateManifest(context, manifest, limits, false);
        ArtifactInvocationManifest committed = new ArtifactInvocationManifest(
                manifest.schema(),
                manifest.invocationId(),
                manifest.targetToken(),
                ArtifactInvocationManifest.Status.COMMITTED,
                manifest.artifact(),
                manifest.inputs(),
                null);
        byte[] committedBytes = ArtifactManifestCodec.write(committed);
        Path finalPath = context.manifestDirectory().resolve(targetToken + ".json");
        BasicFileAttributes finalAttributes = attributes(finalPath, "final");
        if (finalAttributes != null) {
            ensureFinalType(finalAttributes);
            ensureFinalMatches(context, committed, committedBytes, limits);
            cleanup(pendingPath, null, deleter);
            return RecoveryStatus.COMMITTED;
        }
        Path temporary = context.manifestDirectory().resolve(
                "." + targetToken + "." + UUID.randomUUID() + ".json.committed.tmp");
        try {
            Files.write(temporary, committedBytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            byte[] reread = readBytes(temporary, "committed");
            if (!java.util.Arrays.equals(committedBytes, reread)) {
                throw corrupt("committed", "提交临时清单复验失败", null);
            }
            try {
                Files.createLink(finalPath, temporary);
            } catch (FileAlreadyExistsException exception) {
                BasicFileAttributes raced = attributes(finalPath, "final");
                if (raced == null) {
                    throw unknown("final", "最终清单竞争后不可确认", exception);
                }
                ensureFinalType(raced);
                ensureFinalMatches(context, committed, committedBytes, limits);
            } catch (UnsupportedOperationException exception) {
                ArtifactManifestException failure = unknown("final", "当前文件系统不支持最终清单发布", exception);
                cleanupAfterFailure(pendingPath, temporary, failure, deleter);
                throw failure;
            }
        } catch (ArtifactManifestException exception) {
            throw exception;
        } catch (IOException | SecurityException exception) {
            throw unknown("final", "无法发布最终清单", exception);
        }
        cleanup(pendingPath, temporary, deleter);
        return RecoveryStatus.COMMITTED;
    }

    public static RecoveryStatus classify(
            Path storageRoot,
            String invocationId,
            String targetToken,
            Path pending,
            ArtifactPublicationRequest.Limits limits) {
        try {
            Context context = context(storageRoot, invocationId, targetToken, false);
            verifyOwner(context.ownerMarker(), invocationId);
            BasicFileAttributes finalAttributes = attributes(context.finalPath(), "final");
            if (finalAttributes != null) {
                ensureFinalType(finalAttributes);
                ArtifactInvocationManifest finalManifest = readManifest(context.finalPath(), "final");
                validateManifest(context, finalManifest, limits, true);
                return RecoveryStatus.COMMITTED;
            }
            Path pendingPath = validatePendingPath(context, pending);
            BasicFileAttributes pendingAttributes = attributes(pendingPath, "pending");
            if (pendingAttributes == null) {
                return RecoveryStatus.INCOMPLETE;
            }
            ArtifactInvocationManifest manifest = readManifest(pendingPath, "pending");
            validateManifest(context, manifest, limits, false);
            return RecoveryStatus.INCOMPLETE;
        } catch (ArtifactManifestException exception) {
            if (ArtifactManifestException.RECOVERY_UNKNOWN_CODE.equals(exception.code())) {
                return RecoveryStatus.UNKNOWN;
            }
            if (ArtifactManifestException.RECOVERY_INCOMPLETE_CODE.equals(exception.code())) {
                return RecoveryStatus.INCOMPLETE;
            }
            return RecoveryStatus.CORRUPT;
        } catch (RuntimeException exception) {
            return RecoveryStatus.CORRUPT;
        }
    }

    public static void abandon(
            Path storageRoot,
            String invocationId,
            String targetToken,
            List<Path> boundPaths) {
        abandon(storageRoot, invocationId, targetToken, boundPaths, Files::deleteIfExists);
    }

    static void abandonForTest(
            Path storageRoot,
            String invocationId,
            String targetToken,
            List<Path> boundPaths,
            RecoveryPathDeleter deleter) {
        abandon(storageRoot, invocationId, targetToken, boundPaths, deleter);
    }

    private static void abandon(
            Path storageRoot,
            String invocationId,
            String targetToken,
            List<Path> boundPaths,
            RecoveryPathDeleter deleter) {
        Context context = context(storageRoot, invocationId, targetToken, false);
        verifyOwner(context.ownerMarker(), invocationId);
        BasicFileAttributes finalAttributes = attributes(context.finalPath(), "final");
        if (finalAttributes != null) {
            throw manifestError(ArtifactManifestException.MANIFEST_CONFLICT_CODE, "final", "已提交清单不得清理");
        }
        if (boundPaths == null) {
            throw manifestError(ArtifactManifestException.FORMAT_CODE, "boundPaths", "绑定路径列表不能为空");
        }
        for (Path boundPath : boundPaths) {
            Path candidate = validateBoundPath(context, boundPath);
            BasicFileAttributes attributes = attributes(candidate, "boundPath");
            if (attributes == null) {
                continue;
            }
            if (attributes.isSymbolicLink() || !attributes.isRegularFile()) {
                throw manifestError(ArtifactManifestException.PATH_CODE, "boundPath", "绑定路径必须是普通文件且不得为符号链接");
            }
            BasicFileAttributes currentFinal = attributes(context.finalPath(), "final");
            if (currentFinal != null) {
                throw manifestError(ArtifactManifestException.MANIFEST_CONFLICT_CODE, "final", "已提交清单不得清理");
            }
            try {
                deleter.deleteIfExists(candidate);
            } catch (IOException | SecurityException exception) {
                throw cleanupFailure("boundPath", "无法清理绑定路径", exception);
            }
        }
    }

    private static Context context(Path storageRoot, String invocationId, String targetToken, boolean create) {
        ArtifactPathRules.token(invocationId, "invocationId");
        ArtifactPathRules.token(targetToken, "targetToken");
        Path root = resolveStorageRoot(storageRoot);
        Path invocation = root.resolve(ArtifactPublisher.INVOCATIONS_DIRECTORY).resolve(invocationId);
        Path target = invocation.resolve(ArtifactPublisher.TARGETS_DIRECTORY).resolve(targetToken);
        Path manifestDirectory = root.resolve("manifests").resolve(invocationId);
        if (create) {
            ensureDirectory(root, "storageRoot");
            ensureDirectory(root.resolve(ArtifactPublisher.INVOCATIONS_DIRECTORY), "invocations");
            ensureDirectory(invocation, "invocationId");
            ensureDirectory(manifestDirectory, "manifestDirectory");
        } else {
            requireDirectory(root, "storageRoot");
            requireDirectory(root.resolve(ArtifactPublisher.INVOCATIONS_DIRECTORY), "invocations");
            requireDirectory(invocation, "invocationId");
            requireDirectory(manifestDirectory, "manifestDirectory");
            ensureAncestors(root, invocation, "invocationId");
            ensureAncestors(root, manifestDirectory, "manifestDirectory");
        }
        return new Context(
                root,
                invocation,
                target,
                manifestDirectory,
                manifestDirectory.resolve(targetToken + ".json"),
                invocation.resolve(ArtifactPublisher.OWNER_MARKER_NAME));
    }

    private static Path validatePendingPath(Context context, Path pending) {
        if (pending == null) {
            throw manifestError(ArtifactManifestException.PATH_CODE, "pending", "待发布清单路径不能为空");
        }
        Path candidate = resolveAncestorRealPath(absolute(pending, "pending"), "pending");
        if (!candidate.getParent().equals(context.manifestDirectory())
                || !isPendingName(candidate.getFileName().toString(), context.finalPath().getFileName().toString())) {
            throw manifestError(ArtifactManifestException.PATH_CODE, "pending", "待发布清单必须位于当前调用清单目录");
        }
        ensureAncestors(context.manifestDirectory(), candidate, "pending");
        BasicFileAttributes attributes = attributes(candidate, "pending");
        if (attributes != null && (attributes.isSymbolicLink() || !attributes.isRegularFile())) {
            throw manifestError(ArtifactManifestException.PATH_CODE, "pending", "待发布清单必须是普通文件且不得为符号链接");
        }
        return candidate;
    }

    private static Path validateBoundPath(Context context, Path boundPath) {
        if (boundPath == null) {
            throw manifestError(ArtifactManifestException.PATH_CODE, "boundPath", "绑定路径不能为空");
        }
        Path candidate = resolveAncestorRealPath(absolute(boundPath, "boundPath"), "boundPath");
        Path work = context.target().resolve(ArtifactPublisher.WORK_DIRECTORY);
        Path outputs = context.target().resolve(ArtifactPublisher.OUTPUTS_DIRECTORY);
        boolean pending = candidate.getParent().equals(context.manifestDirectory())
                && isPendingName(candidate.getFileName().toString(), context.finalPath().getFileName().toString());
        boolean workFile = candidate.startsWith(work) && !candidate.equals(work);
        boolean outputTemporary = isPrivateOutputTemporary(candidate, outputs);
        if (!pending && !workFile && !outputTemporary) {
            throw manifestError(ArtifactManifestException.PATH_CODE, "boundPath", "绑定路径越出当前调用范围");
        }
        if (candidate.equals(context.finalPath()) || candidate.equals(context.ownerMarker())
                || isPrivateFinalArtifact(candidate, outputs)) {
            throw manifestError(ArtifactManifestException.PATH_CODE, "boundPath", "不得清理最终清单、owner marker 或已发布构件");
        }
        Path base = pending ? context.manifestDirectory() : workFile ? work : outputs;
        ensureAncestors(context.root(), candidate, "boundPath");
        ensureAncestors(base, candidate, "boundPath");
        return candidate;
    }

    private static boolean isPendingName(String name, String finalName) {
        String target = finalName.substring(0, finalName.length() - ".json".length());
        String prefix = "." + target + ".";
        return name.startsWith(prefix) && name.endsWith(".json.tmp") && name.length() > prefix.length() + ".json.tmp".length();
    }

    private static boolean isPrivateFinalArtifact(Path candidate, Path outputs) {
        if (!candidate.getParent().equals(outputs)) {
            return false;
        }
        String name = candidate.getFileName().toString();
        return name.startsWith("artifact-") && name.endsWith(".jar");
    }

    private static boolean isPrivateOutputTemporary(Path candidate, Path outputs) {
        if (!candidate.getParent().equals(outputs)) {
            return false;
        }
        String name = candidate.getFileName().toString();
        return name.startsWith(".artifact-")
                && name.endsWith(".tmp")
                && name.length() > ".artifact-".length() + ".tmp".length();
    }

    private static void validateManifest(
            Context context,
            ArtifactInvocationManifest manifest,
            ArtifactPublicationRequest.Limits limits,
            boolean finalState) {
        if (!context.invocation().getFileName().toString().equals(manifest.invocationId())
                || !context.finalPath().getFileName().toString()
                        .equals(manifest.targetToken() + ".json")) {
            throw ownerError("manifest", "清单调用或目标身份不匹配", null);
        }
        if (finalState && manifest.status() != ArtifactInvocationManifest.Status.COMMITTED) {
            throw corrupt("status", "最终清单状态必须为 COMMITTED", null);
        }
        if (!finalState && (manifest.status() != ArtifactInvocationManifest.Status.PREPARED
                && manifest.status() != ArtifactInvocationManifest.Status.VERIFIED)) {
            throw corrupt("status", "待发布清单状态不受支持", null);
        }
        if (manifest.artifact() == null) {
            if (manifest.status() == ArtifactInvocationManifest.Status.PREPARED && !finalState) {
                throw incomplete("artifact", "待发布清单尚未包含构件事实", null);
            }
            throw corrupt("artifact", "清单缺少构件事实", null);
        }
        String expectedPath = expectedArtifactPath(manifest);
        if (!expectedPath.equals(manifest.artifact().relativePath())) {
            throw corrupt("artifact.relativePath", "构件路径必须由清单事实派生", null);
        }
        Path artifact = context.root().resolve(expectedPath).normalize();
        if (!artifact.startsWith(context.root())) {
            throw corrupt("artifact.relativePath", "构件路径越出存储根", null);
        }
        ensureAncestors(context.root(), artifact, "artifact");
        BasicFileAttributes attributes = attributes(artifact, "artifact");
        if (attributes == null || attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            throw corrupt("artifact", "构件必须是普通文件且不得为符号链接", null);
        }
        try {
            ArtifactPublisher.ValidatedArtifact actual = ArtifactPublisher.inspectArtifact(artifact, limits, "artifact");
            if (actual.length() != manifest.artifact().size()
                    || !actual.digest().equals(manifest.artifact().sha256())) {
                throw corrupt("artifact", "构件长度或摘要不匹配", null);
            }
        } catch (ArtifactManifestException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            if (hasPermissionCause(exception)) {
                throw unknown("artifact", "无法确认构件安全性", exception);
            }
            throw corrupt("artifact", "构件格式、长度或摘要复验失败", exception);
        }
    }

    private static String expectedArtifactPath(ArtifactInvocationManifest manifest) {
        String digest = manifest.artifact().sha256();
        if (manifest.artifact().storageKind() == ArtifactPublicationResult.StorageKind.SHARED) {
            return ArtifactPublisher.OBJECTS_DIRECTORY + "/" + ArtifactPublisher.SHA256_DIRECTORY + "/"
                    + digest.substring(0, 2) + "/" + digest + ".jar";
        }
        return ArtifactPublisher.INVOCATIONS_DIRECTORY + "/" + manifest.invocationId() + "/"
                + ArtifactPublisher.TARGETS_DIRECTORY + "/" + manifest.targetToken() + "/"
                + ArtifactPublisher.OUTPUTS_DIRECTORY + "/artifact-" + digest + ".jar";
    }

    private static void ensureFinalMatches(
            Context context,
            ArtifactInvocationManifest expected,
            byte[] expectedBytes,
            ArtifactPublicationRequest.Limits limits) {
        byte[] actualBytes = readBytes(context.finalPath(), "final");
        ArtifactInvocationManifest actual = readManifestBytes(actualBytes, "final");
        validateManifest(context, actual, limits, true);
        if (!java.util.Arrays.equals(expectedBytes, actualBytes)
                || !ArtifactManifestCodec.canonicalJson(expected).equals(ArtifactManifestCodec.canonicalJson(actual))) {
            throw conflict("final", "最终清单内容与当前发布不一致", null);
        }
    }

    private static ArtifactInvocationManifest readManifest(Path path, String fieldPath) {
        return readManifestBytes(readBytes(path, fieldPath), fieldPath);
    }

    private static ArtifactInvocationManifest readManifestBytes(byte[] bytes, String fieldPath) {
        try {
            return ArtifactManifestCodec.read(bytes);
        } catch (ArtifactManifestException exception) {
            throw corrupt(fieldPath, "清单格式或语义损坏", exception);
        }
    }

    private static void verifyOwner(Path marker, String invocationId) {
        BasicFileAttributes attributes = attributes(marker, "ownerMarker");
        if (attributes == null || attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            throw ownerError("ownerMarker", "owner marker 无效", null);
        }
        String expected = ArtifactPublisher.OWNER_MARKER_PREFIX + invocationId + "\n";
        if (!expected.equals(new String(readBytes(marker, "ownerMarker"), StandardCharsets.UTF_8))) {
            throw ownerError("ownerMarker", "owner marker 与调用标识不匹配", null);
        }
    }

    private static byte[] readBytes(Path path, String fieldPath) {
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            return input.readAllBytes();
        } catch (IOException | SecurityException exception) {
            throw unknown(fieldPath, "无法读取文件", exception);
        }
    }

    private static void ensureDirectory(Path path, String fieldPath) {
        Path absolute = path.toAbsolutePath().normalize();
        Path current = absolute.getRoot();
        for (Path part : absolute) {
            current = current == null ? part : current.resolve(part);
            BasicFileAttributes attributes = attributes(current, fieldPath);
            if (attributes == null) {
                try {
                    Files.createDirectory(current);
                } catch (FileAlreadyExistsException ignored) {
                    attributes = attributes(current, fieldPath);
                } catch (IOException | SecurityException exception) {
                    throw unknown(fieldPath, "无法创建目录", exception);
                }
            }
            attributes = attributes(current, fieldPath);
            if (attributes == null || attributes.isSymbolicLink() || !attributes.isDirectory()) {
                throw manifestError(ArtifactManifestException.PATH_CODE, fieldPath, "路径必须是普通目录且不得为符号链接");
            }
        }
    }

    private static void requireDirectory(Path path, String fieldPath) {
        BasicFileAttributes attributes = attributes(path, fieldPath);
        if (attributes == null || attributes.isSymbolicLink() || !attributes.isDirectory()) {
            throw manifestError(ArtifactManifestException.PATH_CODE, fieldPath, "路径必须是普通目录且不得为符号链接");
        }
    }

    private static void ensureAncestors(Path base, Path candidate, String fieldPath) {
        requireDirectory(base, fieldPath);
        Path parent = candidate.getParent();
        if (parent == null || !parent.startsWith(base)) {
            throw manifestError(ArtifactManifestException.PATH_CODE, fieldPath, "路径祖先越出当前范围");
        }
        Path current = base;
        for (Path part : base.relativize(parent)) {
            current = current.resolve(part);
            BasicFileAttributes attributes = attributes(current, fieldPath);
            if (attributes == null || attributes.isSymbolicLink() || !attributes.isDirectory()) {
                throw manifestError(ArtifactManifestException.PATH_CODE, fieldPath, "路径祖先必须是普通目录");
            }
        }
    }

    private static BasicFileAttributes attributes(Path path, String fieldPath) {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException exception) {
            return null;
        } catch (IOException | SecurityException exception) {
            throw unknown(fieldPath, "无法检查路径安全性", exception);
        }
    }

    private static void ensureFinalType(BasicFileAttributes attributes) {
        if (attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            throw corrupt("final", "最终清单必须是普通文件且不得为符号链接", null);
        }
    }

    private static void cleanup(Path pending, Path temporary, RecoveryPathDeleter deleter) {
        try {
            if (pending != null) {
                deleter.deleteIfExists(pending);
            }
            if (temporary != null) {
                deleter.deleteIfExists(temporary);
            }
        } catch (IOException | SecurityException exception) {
            throw cleanupFailure("cleanup", "清理恢复临时文件失败", exception);
        }
    }

    private static void cleanupAfterFailure(
            Path pending, Path temporary, ArtifactManifestException failure, RecoveryPathDeleter deleter) {
        try {
            cleanup(pending, temporary, deleter);
        } catch (ArtifactManifestException cleanupFailure) {
            cleanupFailure.addSuppressed(failure);
            throw cleanupFailure;
        }
    }

    private static Path absolute(Path path, String fieldPath) {
        if (path == null) {
            throw manifestError(ArtifactManifestException.PATH_CODE, fieldPath, "路径不能为空");
        }
        try {
            return path.toAbsolutePath().normalize();
        } catch (RuntimeException exception) {
            throw manifestError(ArtifactManifestException.PATH_CODE, fieldPath, "路径无法规范化");
        }
    }

    /**
     * 解析存储根的真实路径：祖先前缀中的系统符号链接（如 macOS 的 {@code /var} 指向
     * {@code /private/var}）经 {@link Path#toRealPath} 还原为真实路径，但存储根本体
     * 若为符号链接仍拒绝跟随。威胁模型只防御存储根本体及内部被植入符号链接导致的对象
     * 存储逃逸；祖先系统前缀与解析后的真实路径指向同一位置，不改变存储根的实际落点，
     * 因而不属于该威胁模型。
     */
    private static Path resolveStorageRoot(Path storageRoot) {
        Path absolute = absolute(storageRoot, "storageRoot");
        Path resolved = resolveAncestorRealPath(absolute, "storageRoot");
        BasicFileAttributes attributes = attributes(resolved, "storageRoot");
        if (attributes != null && attributes.isSymbolicLink()) {
            throw manifestError(ArtifactManifestException.PATH_CODE, "storageRoot", "存储根不得为符号链接");
        }
        return resolved;
    }

    /**
     * 将绝对路径的祖先前缀解析为真实路径，叶子组件保持字面名称不做符号链接跟随。
     * 纯路径运算委托 {@link ArtifactStorageRoots} 共享实现，祖先存在性判定复用本协议
     * 按 {@link LinkOption#NOFOLLOW_LINKS} 语义的属性读取；真实路径解析的底层 I/O
     * 失败在此映射为本协议的路径错误。用于待发布与绑定路径，使其与基于真实存储根
     * 派生的清单目录、work、outputs 保持一致的比较基准。
     */
    private static Path resolveAncestorRealPath(Path absolute, String fieldPath) {
        try {
            return ArtifactStorageRoots.resolveAncestorRealPath(
                    absolute, candidate -> attributes(candidate, fieldPath));
        } catch (java.io.UncheckedIOException exception) {
            // toRealPath 的底层失败是环境性 I/O 故障（祖先竞态删除、符号链接成环、权限等），
            // 按恢复分类契约属"未知 I/O、路径竞态或文件系统语义无法确认"，归 UNKNOWN 而非
            // 数据结构不一致的 CORRUPT/PATH，避免把本可恢复的竞态现场误判为损坏。
            throw unknown(fieldPath, "无法解析路径祖先的真实路径", exception.getCause());
        }
    }

    private static ArtifactManifestException manifestError(String code, String fieldPath, String message) {
        return ArtifactManifestException.of(code, fieldPath, message);
    }

    private static ArtifactManifestException manifestError(String code, String fieldPath, String message, Throwable cause) {
        return ArtifactManifestException.of(code, fieldPath, message, cause);
    }

    private static ArtifactManifestException ownerError(String fieldPath, String message, Throwable cause) {
        return manifestError(ArtifactManifestException.RECOVERY_OWNER_CODE, fieldPath, message, cause);
    }

    private static ArtifactManifestException corrupt(String fieldPath, String message, Throwable cause) {
        return manifestError(ArtifactManifestException.MANIFEST_CORRUPT_CODE, fieldPath, message, cause);
    }

    private static ArtifactManifestException incomplete(String fieldPath, String message, Throwable cause) {
        return manifestError(ArtifactManifestException.RECOVERY_INCOMPLETE_CODE, fieldPath, message, cause);
    }

    private static ArtifactManifestException conflict(String fieldPath, String message, Throwable cause) {
        return manifestError(ArtifactManifestException.MANIFEST_CONFLICT_CODE, fieldPath, message, cause);
    }

    private static ArtifactManifestException unknown(String fieldPath, String message, Throwable cause) {
        return manifestError(ArtifactManifestException.RECOVERY_UNKNOWN_CODE, fieldPath, message, cause);
    }

    private static ArtifactManifestException cleanupFailure(String fieldPath, String message, Throwable cause) {
        return manifestError(ArtifactManifestException.RECOVERY_CLEANUP_CODE, fieldPath, message, cause);
    }

    private static boolean hasPermissionCause(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof AccessDeniedException || current instanceof SecurityException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private record Context(
            Path root,
            Path invocation,
            Path target,
            Path manifestDirectory,
            Path finalPath,
            Path ownerMarker) {
    }
}

@FunctionalInterface
interface RecoveryPathDeleter {
    void deleteIfExists(Path path) throws IOException;
}
