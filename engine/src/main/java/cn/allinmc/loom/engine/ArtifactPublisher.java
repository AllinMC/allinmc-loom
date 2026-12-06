package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.artifact.JarArtifactVerifier;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

public final class ArtifactPublisher {
    static final String OWNER_MARKER_NAME = "owner.marker";
    static final String OWNER_MARKER_PREFIX = "allinmc-loom-artifact-v1\n";
    static final String INVOCATIONS_DIRECTORY = "invocations";
    static final String OBJECTS_DIRECTORY = "objects";
    static final String SHA256_DIRECTORY = "sha256";
    static final String TARGETS_DIRECTORY = "targets";
    static final String WORK_DIRECTORY = "work";
    static final String OUTPUTS_DIRECTORY = "outputs";
    static final String MANIFEST_ENTRY = JarArtifactVerifier.MANIFEST_ENTRY;

    private final ArtifactPublicationFileOps fileOps;

    /** 生产入口：使用纯委托 {@link Files} 的系统文件操作，行为与直接调用逐字节等价。 */
    public ArtifactPublisher() {
        this(ArtifactPublicationFileOps.system());
    }

    /**
     * 测试专用入口：注入自定义 {@link ArtifactPublicationFileOps} 以在发布动作的 I/O 点
     * 制造受控故障。仅在测试代码中经包私有路径使用；生产永远走 {@link #ArtifactPublisher()}。
     */
    ArtifactPublisher(ArtifactPublicationFileOps fileOps) {
        this.fileOps = java.util.Objects.requireNonNull(fileOps, "fileOps");
    }

    public ArtifactPublicationResult publish(ArtifactPublicationRequest request, byte[] bytes) {
        Context context = prepare(request);
        if (bytes == null) {
            throw formatFailure("stagedInput", "构件字节不能为空", null);
        }
        Path staged = context.work().resolve(request.invocationId() + "-" + UUID.randomUUID() + ".jar");
        try {
            Files.write(staged, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException | SecurityException exception) {
            deleteQuietly(staged);
            throw publishFailure("stagedInput", "无法创建构件暂存文件", exception);
        }
        return publishStaged(request, context, staged);
    }

    public ArtifactPublicationResult publish(ArtifactPublicationRequest request, Path stagedInput) {
        if (request == null) {
            throw pathFailure("request", "发布请求不能为空", null);
        }
        Path prevalidated = validateStagedInputLocation(request, stagedInput);
        Context context = prepare(request);
        Path staged = validateStagedInput(context, prevalidated);
        return publishStaged(request, context, staged);
    }

    private ArtifactPublicationResult publishStaged(
            ArtifactPublicationRequest request, Context context, Path staged) {
        ValidatedArtifact validated = validateStagedArtifact(request, staged);
        return switch (request.mode()) {
            case PRIVATE -> publishPrivate(request, context, staged, validated);
            case SHARED -> publishShared(request, context, staged, validated, false);
            case AUTO -> publishShared(request, context, staged, validated, true);
        };
    }

    private Context prepare(ArtifactPublicationRequest request) {
        if (request == null) {
            throw pathFailure("request", "发布请求不能为空", null);
        }
        Path root = resolveStorageRoot(request.storageRoot());
        ensureDirectory(root, "storageRoot");
        Path invocations = root.resolve(INVOCATIONS_DIRECTORY);
        ensureDirectory(invocations, INVOCATIONS_DIRECTORY);
        Path invocation = invocations.resolve(request.invocationId());
        claimInvocation(invocation, request.invocationId());
        Path targets = invocation.resolve(TARGETS_DIRECTORY);
        ensureDirectory(targets, "targetToken");
        Path target = targets.resolve(request.targetToken());
        ensureTargetDirectory(target, "targetToken");
        Path work = target.resolve(WORK_DIRECTORY);
        Path outputs = target.resolve(OUTPUTS_DIRECTORY);
        ensureDirectory(work, request.targetToken() + ".work");
        ensureDirectory(outputs, request.targetToken() + ".outputs");
        return new Context(root, invocation, target, work, outputs);
    }

    private static Path absolute(Path path) {
        try {
            return path.toAbsolutePath().normalize();
        } catch (RuntimeException exception) {
            throw pathFailure("storageRoot", "存储根路径无法规范化", exception);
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
        Path absolute = absolute(storageRoot);
        Path resolved = resolveAncestorRealPath(absolute, "storageRoot");
        BasicFileAttributes attributes = readAttributes(resolved, "storageRoot");
        if (attributes != null && attributes.isSymbolicLink()) {
            throw pathFailure("storageRoot", "存储根不得为符号链接", null);
        }
        return resolved;
    }

    /**
     * 将绝对路径的祖先前缀解析为真实路径，叶子组件保持字面名称不做符号链接跟随。
     * 纯路径运算委托 {@link ArtifactStorageRoots} 共享实现，祖先存在性判定复用本协议
     * 按 {@link LinkOption#NOFOLLOW_LINKS} 语义的属性读取；真实路径解析的底层 I/O
     * 失败在此映射为本协议的路径错误。
     */
    private static Path resolveAncestorRealPath(Path absolute, String fieldPath) {
        try {
            return ArtifactStorageRoots.resolveAncestorRealPath(
                    absolute, candidate -> readAttributes(candidate, fieldPath));
        } catch (java.io.UncheckedIOException exception) {
            throw pathFailure(fieldPath, "无法解析路径祖先的真实路径", exception.getCause());
        }
    }

    private static void ensureDirectory(Path path, String fieldPath) {
        Path absolute = path.toAbsolutePath().normalize();
        Path current = absolute.getRoot();
        if (current != null) {
            BasicFileAttributes rootAttributes = readAttributes(current, fieldPath);
            if (rootAttributes == null || rootAttributes.isSymbolicLink() || !rootAttributes.isDirectory()) {
                throw pathFailure(fieldPath, "路径祖先必须是普通目录", null);
            }
        }
        for (Path part : absolute) {
            current = current == null ? part : current.resolve(part);
            BasicFileAttributes attributes = readAttributes(current, fieldPath);
            if (attributes == null) {
                try {
                    Files.createDirectory(current);
                } catch (FileAlreadyExistsException ignored) {
                    attributes = readAttributes(current, fieldPath);
                } catch (IOException | SecurityException exception) {
                    throw pathFailure(fieldPath, "无法创建目录", exception);
                }
                if (attributes == null) {
                    attributes = readAttributes(current, fieldPath);
                }
            }
            if (attributes == null || attributes.isSymbolicLink() || !attributes.isDirectory()) {
                throw pathFailure(fieldPath, "路径必须是普通目录且不得为符号链接", null);
            }
        }
    }

    private static void claimInvocation(Path invocation, String invocationId) {
        BasicFileAttributes attributes = readAttributes(invocation, "invocationId");
        if (attributes == null) {
            try {
                Files.createDirectory(invocation);
                createOwnerMarker(invocation.resolve(OWNER_MARKER_NAME), invocationId);
                return;
            } catch (FileAlreadyExistsException exception) {
                attributes = readAttributes(invocation, "invocationId");
            } catch (IOException | SecurityException exception) {
                throw ownerFailure("invocationId", "无法创建调用目录或 owner marker", exception);
            }
        }
        if (attributes == null) {
            throw ownerFailure("invocationId", "调用目录在竞争中消失", null);
        }
        if (attributes.isSymbolicLink()) {
            throw pathFailure("invocationId", "调用目录不得是符号链接", null);
        }
        if (!attributes.isDirectory()) {
            throw ownerFailure("invocationId", "调用标识已被普通文件占用", null);
        }
        verifyOwnerMarker(invocation.resolve(OWNER_MARKER_NAME), invocationId);
    }

    private static void createOwnerMarker(Path marker, String invocationId) {
        String value = OWNER_MARKER_PREFIX + invocationId + "\n";
        try {
            Files.writeString(
                    marker,
                    value,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
        } catch (IOException | SecurityException exception) {
            throw ownerFailure("invocationId", "无法创建 owner marker", exception);
        }
    }

    private static void verifyOwnerMarker(Path marker, String invocationId) {
        BasicFileAttributes attributes = readAttributes(marker, "invocationId");
        if (attributes == null || attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            throw ownerFailure("invocationId", "调用目录缺少有效 owner marker", null);
        }
        String expected = OWNER_MARKER_PREFIX + invocationId + "\n";
        try {
            if (!expected.equals(Files.readString(marker, StandardCharsets.UTF_8))) {
                throw ownerFailure("invocationId", "owner marker 与调用标识不匹配", null);
            }
        } catch (IOException | SecurityException exception) {
            throw ownerFailure("invocationId", "无法读取 owner marker", exception);
        }
    }

    private static void ensureTargetDirectory(Path target, String targetToken) {
        BasicFileAttributes attributes = readAttributes(target, targetToken);
        if (attributes == null) {
            try {
                Files.createDirectory(target);
            } catch (FileAlreadyExistsException ignored) {
                attributes = readAttributes(target, targetToken);
            } catch (IOException | SecurityException exception) {
                throw ownerFailure(targetToken, "无法创建目标目录", exception);
            }
        }
        if (attributes == null) {
            attributes = readAttributes(target, targetToken);
        }
        if (attributes == null) {
            throw ownerFailure(targetToken, "目标目录在竞争中消失", null);
        }
        if (attributes.isSymbolicLink()) {
            throw pathFailure(targetToken, "目标目录不得是符号链接", null);
        }
        if (!attributes.isDirectory()) {
            throw pathFailure(targetToken, "目标路径必须是普通目录且不得为普通文件", null);
        }
    }

    private static Path validateStagedInputLocation(
            ArtifactPublicationRequest request, Path stagedInput) {
        if (stagedInput == null) {
            throw pathFailure("stagedInput", "暂存路径不能为空", null);
        }
        Path staged = resolveStagedInput(stagedInput);
        Path work = resolveStorageRoot(request.storageRoot())
                .resolve(INVOCATIONS_DIRECTORY)
                .resolve(request.invocationId())
                .resolve(TARGETS_DIRECTORY)
                .resolve(request.targetToken())
                .resolve(WORK_DIRECTORY)
                .toAbsolutePath()
                .normalize();
        if (!staged.startsWith(work) || staged.equals(work)) {
            throw pathFailure("stagedInput", "暂存路径必须位于当前目标 work 目录", null);
        }
        validateStagedAncestors(work, staged);
        requireRegularStagedFile(staged);
        return staged;
    }

    private static Path validateStagedInput(Context context, Path stagedInput) {
        if (stagedInput == null) {
            throw pathFailure("stagedInput", "暂存路径不能为空", null);
        }
        Path staged = resolveStagedInput(stagedInput);
        if (!staged.startsWith(context.work()) || staged.equals(context.work())) {
            throw pathFailure("stagedInput", "暂存路径必须位于当前目标 work 目录", null);
        }
        validateStagedAncestors(context.work(), staged);
        requireRegularStagedFile(staged);
        return staged;
    }

    /**
     * 将暂存输入路径的祖先前缀解析为真实路径，与基于真实存储根派生的 work 目录保持
     * 一致的前缀比较基准；叶子组件保持字面名称，其是否符号链接由
     * {@link #requireRegularStagedFile} 按 {@link LinkOption#NOFOLLOW_LINKS} 语义拒绝。
     */
    private static Path resolveStagedInput(Path stagedInput) {
        Path absolute;
        try {
            absolute = stagedInput.toAbsolutePath().normalize();
        } catch (RuntimeException exception) {
            throw pathFailure("stagedInput", "暂存路径无法规范化", exception);
        }
        return resolveAncestorRealPath(absolute, "stagedInput");
    }

    private static void requireRegularStagedFile(Path staged) {
        BasicFileAttributes attributes = readAttributes(staged, "stagedInput");
        if (attributes == null || attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            throw pathFailure("stagedInput", "暂存路径必须是普通文件且不得为符号链接", null);
        }
    }

    private static void validateStagedAncestors(Path work, Path staged) {
        Path parent = staged.getParent();
        if (parent == null || !parent.startsWith(work)) {
            throw pathFailure("stagedInput", "暂存路径父目录越出当前目标 work", null);
        }
        Path current = work;
        Path relative = work.relativize(parent);
        for (Path part : relative) {
            current = current.resolve(part);
            BasicFileAttributes attributes = readAttributes(current, "stagedInput");
            if (attributes == null || attributes.isSymbolicLink() || !attributes.isDirectory()) {
                throw pathFailure("stagedInput", "暂存路径祖先必须是普通目录", null);
            }
        }
    }

    private static ValidatedArtifact validateStagedArtifact(
            ArtifactPublicationRequest request, Path staged) {
        ValidatedArtifact artifact = inspectArtifact(staged, request.limits(), "stagedInput");
        if (request.expectedDigest() != null && !request.expectedDigest().equals(artifact.digest())) {
            throw digestFailure("expectedDigest", "构件摘要与预期摘要不匹配", null);
        }
        return artifact;
    }

    static ValidatedArtifact inspectArtifact(
            Path file, ArtifactPublicationRequest.Limits limits, String fieldPath) {
        JarArtifactVerifier.Facts artifact = JarArtifactVerifier.inspect(file, limits, fieldPath, ArtifactPublisher::readAttributes);
        return new ValidatedArtifact(artifact.length(), artifact.digest());
    }

    private ArtifactPublicationResult publishShared(
            ArtifactPublicationRequest request,
            Context context,
            Path staged,
            ValidatedArtifact validated,
            boolean allowPrivateFallback) {
        try {
            return publishSharedOnly(request, context, staged, validated);
        } catch (ArtifactPublicationException exception) {
            if (!allowPrivateFallback || !ArtifactPublicationException.SHARED_UNSUPPORTED_CODE.equals(exception.code())) {
                throw exception;
            }
            return publishPrivate(request, context, staged, validated);
        }
    }

    private ArtifactPublicationResult publishSharedOnly(
            ArtifactPublicationRequest request,
            Context context,
            Path staged,
            ValidatedArtifact validated) {
        Path sharedTarget = sharedTarget(context.root(), validated.digest());
        Path sharedPrefix = sharedTarget.getParent();
        ensureDirectory(sharedPrefix, OBJECTS_DIRECTORY);
        BasicFileAttributes existing = readAttributes(sharedTarget, OBJECTS_DIRECTORY);
        if (existing != null) {
            return reuseShared(context.root(), sharedTarget, staged, validated, request.limits(), existing);
        }
        ensureSharedLinkCapability(staged, sharedPrefix);
        try {
            fileOps.createLink(sharedTarget, staged);
        } catch (FileAlreadyExistsException exception) {
            return reuseShared(context.root(), sharedTarget, staged, validated, request.limits(), null);
        } catch (UnsupportedOperationException exception) {
            throw sharedUnsupported("objects", "当前文件系统不支持硬链接发布", exception);
        } catch (IOException | SecurityException exception) {
            throw publishFailure("objects", "无法创建共享对象", exception);
        }
        ValidatedArtifact published = verifyPublished(
                sharedTarget, validated, request.limits(), OBJECTS_DIRECTORY);
        deleteStaged(staged);
        return sharedResult(context.root(), sharedTarget, published);
    }

    private void ensureSharedLinkCapability(Path staged, Path sharedParent) {
        try {
            FileStore stagedStore = fileOps.getFileStore(staged);
            FileStore sharedStore = fileOps.getFileStore(sharedParent);
            if (!stagedStore.equals(sharedStore)) {
                throw sharedUnsupported("objects", "暂存文件与共享对象不在同一文件系统", null);
            }
        } catch (ArtifactPublicationException exception) {
            throw exception;
        } catch (UnsupportedOperationException exception) {
            throw sharedUnsupported("objects", "当前文件系统不支持文件系统识别", exception);
        } catch (IOException | SecurityException exception) {
            throw publishFailure("objects", "无法检查共享对象文件系统", exception);
        }

        Path probeSource = null;
        Path probeTarget = null;
        try {
            probeSource = fileOps.createTempFile(sharedParent, ".allinmc-link-probe-", ".source");
            probeTarget = sharedParent.resolve(".allinmc-link-probe-" + UUID.randomUUID() + ".target");
            fileOps.createLink(probeTarget, probeSource);
            BasicFileAttributes attributes = readAttributes(probeTarget, OBJECTS_DIRECTORY);
            if (attributes == null || attributes.isSymbolicLink() || !attributes.isRegularFile()) {
                throw publishFailure("objects", "共享能力探针未生成普通文件", null);
            }
        } catch (UnsupportedOperationException exception) {
            cleanupProbe(probeTarget, probeSource, exception);
            throw sharedUnsupported("objects", "当前文件系统不支持硬链接发布", exception);
        } catch (ArtifactPublicationException exception) {
            cleanupProbe(probeTarget, probeSource, exception);
            throw exception;
        } catch (IOException | SecurityException exception) {
            cleanupProbe(probeTarget, probeSource, exception);
            throw publishFailure("objects", "共享能力探针失败", exception);
        }
        cleanupProbe(probeTarget, probeSource, null);
    }

    private void cleanupProbe(Path probeTarget, Path probeSource, Throwable original) {
        try {
            if (probeTarget != null) {
                fileOps.deleteIfExists(probeTarget);
            }
            if (probeSource != null) {
                fileOps.deleteIfExists(probeSource);
            }
        } catch (IOException | SecurityException cleanupFailure) {
            if (original != null) {
                original.addSuppressed(cleanupFailure);
            }
            throw publishFailure("objects", "共享能力探针清理失败", cleanupFailure);
        }
    }

    private ArtifactPublicationResult reuseShared(
            Path root,
            Path sharedTarget,
            Path staged,
            ValidatedArtifact expected,
            ArtifactPublicationRequest.Limits limits,
            BasicFileAttributes existing) {
        if (existing == null) {
            existing = readAttributes(sharedTarget, OBJECTS_DIRECTORY);
        }
        if (existing == null) {
            throw conflictFailure(OBJECTS_DIRECTORY, "共享对象在竞争中消失", null);
        }
        if (existing.isSymbolicLink()) {
            throw pathFailure(OBJECTS_DIRECTORY, "共享对象不得是符号链接", null);
        }
        if (!existing.isRegularFile()) {
            throw conflictFailure(OBJECTS_DIRECTORY, "共享对象终点必须是普通文件", null);
        }
        ValidatedArtifact actual = verifyPublished(sharedTarget, expected, limits, OBJECTS_DIRECTORY);
        deleteStaged(staged);
        return sharedResult(root, sharedTarget, actual);
    }


    private ArtifactPublicationResult publishPrivate(
            ArtifactPublicationRequest request,
            Context context,
            Path staged,
            ValidatedArtifact validated) {
        Path finalPath = context.outputs().resolve("artifact-" + validated.digest() + ".jar");
        BasicFileAttributes existing = readAttributes(finalPath, request.targetToken() + ".outputs");
        if (existing != null) {
            return reusePrivate(context.root(), finalPath, staged, validated, request.limits(), existing);
        }
        Path temporary = null;
        try {
            temporary = fileOps.createTempFile(context.outputs(), ".artifact-", ".tmp");
            fileOps.copyFile(staged, temporary);
            ValidatedArtifact copied = verifyPublished(
                    temporary, validated, request.limits(), request.targetToken() + ".outputs");
            try {
                fileOps.createLink(finalPath, temporary);
            } catch (FileAlreadyExistsException exception) {
                deleteTemporary(temporary, request.targetToken() + ".outputs");
                temporary = null;
                return reusePrivate(context.root(), finalPath, staged, validated, request.limits(), null);
            } catch (UnsupportedOperationException | IOException | SecurityException exception) {
                throw publishFailure(request.targetToken() + ".outputs", "无法以不覆盖语义发布私有构件", exception);
            }
            ValidatedArtifact published = verifyPublished(
                    finalPath, copied, request.limits(), request.targetToken() + ".outputs");
            deleteTemporary(temporary, request.targetToken() + ".outputs");
            temporary = null;
            deleteStaged(staged);
            return privateResult(context.root(), finalPath, published);
        } catch (ArtifactPublicationException exception) {
            throw exception;
        } catch (IOException | SecurityException exception) {
            throw publishFailure(request.targetToken() + ".outputs", "无法发布私有构件", exception);
        } finally {
            if (temporary != null) {
                deleteQuietly(temporary);
            }
        }
    }

    private ArtifactPublicationResult reusePrivate(
            Path root,
            Path finalPath,
            Path staged,
            ValidatedArtifact expected,
            ArtifactPublicationRequest.Limits limits,
            BasicFileAttributes existing) {
        if (existing == null) {
            existing = readAttributes(finalPath, "outputs");
        }
        if (existing == null) {
            throw conflictFailure("outputs", "私有最终文件在竞争中消失", null);
        }
        if (existing.isSymbolicLink()) {
            throw pathFailure("outputs", "私有最终文件不得是符号链接", null);
        }
        if (!existing.isRegularFile()) {
            throw conflictFailure("outputs", "私有最终文件必须是普通文件", null);
        }
        ValidatedArtifact actual = verifyPublished(finalPath, expected, limits, "outputs");
        deleteStaged(staged);
        return privateResult(root, finalPath, actual);
    }

    private static ValidatedArtifact verifyPublished(
            Path path,
            ValidatedArtifact expected,
            ArtifactPublicationRequest.Limits limits,
            String fieldPath) {
        JarArtifactVerifier.Facts actual = JarArtifactVerifier.verifyPublished(
                path, expected.length(), expected.digest(), limits, fieldPath, ArtifactPublisher::readAttributes);
        return new ValidatedArtifact(actual.length(), actual.digest());
    }

    private static Path sharedTarget(Path root, String digest) {
        return root.resolve(OBJECTS_DIRECTORY)
                .resolve(SHA256_DIRECTORY)
                .resolve(digest.substring(0, 2))
                .resolve(digest + ".jar");
    }

    private static ArtifactPublicationResult sharedResult(
            Path root, Path path, ValidatedArtifact artifact) {
        return new ArtifactPublicationResult(
                ArtifactPublicationResult.StorageKind.SHARED,
                relativePath(root, path),
                artifact.length(),
                artifact.digest());
    }

    private static ArtifactPublicationResult privateResult(
            Path root, Path path, ValidatedArtifact artifact) {
        return new ArtifactPublicationResult(
                ArtifactPublicationResult.StorageKind.PRIVATE,
                relativePath(root, path),
                artifact.length(),
                artifact.digest());
    }

    private static String relativePath(Path root, Path path) {
        Path absoluteRoot = root.toAbsolutePath().normalize();
        Path absolutePath = path.toAbsolutePath().normalize();
        if (!absolutePath.startsWith(absoluteRoot)) {
            throw pathFailure("result", "结果路径越出存储根", null);
        }
        return absoluteRoot.relativize(absolutePath).toString().replace('\\', '/');
    }

    private void deleteStaged(Path staged) {
        try {
            fileOps.deleteIfExists(staged);
        } catch (IOException | SecurityException exception) {
            throw publishFailure("stagedInput", "无法删除当前调用暂存别名", exception);
        }
    }

    private void deleteTemporary(Path temporary, String fieldPath) {
        try {
            fileOps.deleteIfExists(temporary);
        } catch (IOException | SecurityException exception) {
            throw publishFailure(fieldPath, "无法删除私有发布暂存别名", exception);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException | SecurityException ignored) {
            // 清理失败不得覆盖原始发布错误。
        }
    }

    private static BasicFileAttributes readAttributes(Path path, String fieldPath) {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException exception) {
            return null;
        } catch (IOException | SecurityException exception) {
            throw pathFailure(fieldPath, "无法检查路径安全性", exception);
        }
    }

    private static ArtifactPublicationException pathFailure(String fieldPath, String detail, Throwable cause) {
        return ArtifactPublicationException.of(
                ArtifactPublicationException.PATH_CODE, fieldPath, detail, cause);
    }

    private static ArtifactPublicationException ownerFailure(String fieldPath, String detail, Throwable cause) {
        return ArtifactPublicationException.of(
                ArtifactPublicationException.OWNER_CODE, fieldPath, detail, cause);
    }

    private static ArtifactPublicationException formatFailure(String fieldPath, String detail, Throwable cause) {
        return ArtifactPublicationException.of(
                ArtifactPublicationException.FORMAT_CODE, fieldPath, detail, cause);
    }

    private static ArtifactPublicationException digestFailure(String fieldPath, String detail, Throwable cause) {
        return ArtifactPublicationException.of(
                ArtifactPublicationException.DIGEST_CODE, fieldPath, detail, cause);
    }

    private static ArtifactPublicationException conflictFailure(String fieldPath, String detail, Throwable cause) {
        return ArtifactPublicationException.of(
                ArtifactPublicationException.CONFLICT_CODE, fieldPath, detail, cause);
    }

    private static ArtifactPublicationException sharedUnsupported(
            String fieldPath, String detail, Throwable cause) {
        return ArtifactPublicationException.of(
                ArtifactPublicationException.SHARED_UNSUPPORTED_CODE, fieldPath, detail, cause);
    }

    /**
     * 归一发布期失败。仅当 cause 确为 I/O 或安全失败（{@link IOException}、
     * {@link java.io.UncheckedIOException}、{@link SecurityException}）时，才交给
     * {@link ArtifactPublicationFaultClassifier} 细分为权限/空间/未知 I/O；结构性失败
     * （cause 为 {@code null}，如探针未生成普通文件）与非 I/O 的
     * {@link UnsupportedOperationException} 不做细分，保留原 {@code PUBLISH_CODE}。
     * 这样既不丢失环境故障的明确分类，也绝不把"能力不支持"或结构异常误归为 I/O 故障。
     */
    private static ArtifactPublicationException publishFailure(String fieldPath, String detail, Throwable cause) {
        String code = ArtifactPublicationException.PUBLISH_CODE;
        if (isIoFamily(cause)) {
            code = ArtifactPublicationFaultClassifier.classify(cause);
        }
        return ArtifactPublicationException.of(code, fieldPath, detail, cause);
    }

    private static boolean isIoFamily(Throwable cause) {
        return cause instanceof IOException
                || cause instanceof java.io.UncheckedIOException
                || cause instanceof SecurityException;
    }

    private record Context(Path root, Path invocation, Path target, Path work, Path outputs) {
    }

    record ValidatedArtifact(long length, String digest) {
    }
}
