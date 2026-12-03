package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.overlay.OverlaySelection;
import cn.allinmc.loom.model.OverlayCandidate;
import cn.allinmc.loom.model.OverlayErrorCode;
import cn.allinmc.loom.model.OverlayException;
import cn.allinmc.loom.model.OverlayManifest;
import cn.allinmc.loom.model.OverlayRequest;
import cn.allinmc.loom.model.SourceRoot;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 在任务执行阶段解析 shared/version/Loader/target 源覆盖。 */
public final class SourceOverlayResolver {
    private static final Limits DEFAULT_LIMITS =
            new Limits(100_000, 64, 64L * 1024L * 1024L, 1024L * 1024L * 1024L);

    private final Limits limits;

    public SourceOverlayResolver() {
        this(DEFAULT_LIMITS);
    }

    SourceOverlayResolver(Limits limits) {
        this.limits = limits;
    }

    record Limits(int maxEntries, int maxDepth, long maxFileBytes, long maxTotalBytes) {}

    public OverlayManifest resolve(OverlayRequest request) {
        return resolveSelection(request).manifest();
    }

    /** 保留同一次解析选出的物理候选，避免重新选择导致内容漂移。 */
    public Selection resolveSelection(OverlayRequest request) {
        Budget budget = new Budget(limits);
        Map<String, List<OverlayCandidate>> grouped = new HashMap<>();
        for (SourceRoot root : request.roots()) {
            collectRoot(root, grouped, budget);
        }

        OverlaySelection.Result result = OverlaySelection.select(request, grouped);
        return new Selection(result.manifest(), result.candidates(), request.roots());
    }

    /** 同一解析调用的清单、选中候选与声明源根。 */
    public record Selection(OverlayManifest manifest, List<OverlayCandidate> candidates, List<SourceRoot> roots) {
        public Selection {
            candidates = List.copyOf(candidates);
            roots = List.copyOf(roots);
        }
    }

    private static void collectRoot(SourceRoot root, Map<String, List<OverlayCandidate>> grouped, Budget budget) {
        Path declared = root.path();
        if (!Files.exists(declared) || !Files.isDirectory(declared)) {
            throw new OverlayException(
                    OverlayErrorCode.ROOT_MISSING,
                    root.layer(),
                    root.identity(),
                    null,
                    root.declaredPath(),
                    "源根不存在或不是目录");
        }
        if (Files.isSymbolicLink(declared)) {
            throw new OverlayException(
                    OverlayErrorCode.PATH_ESCAPE,
                    root.layer(),
                    root.identity(),
                    null,
                    root.declaredPath(),
                    "源根不能是符号链接");
        }
        Path realRoot;
        try {
            realRoot = declared.toRealPath();
        } catch (IOException exception) {
            throw readFailure(root, null, null, "解析源根实际路径失败");
        }
        collectEntry(root, realRoot, declared, realRoot, 0L, new HashSet<>(), grouped, budget);
    }

    private static void collectEntry(
            SourceRoot root, Path realRoot, Path path, Path physicalPath, long depth,
            Set<Object> ancestorDirectories, Map<String, List<OverlayCandidate>> grouped, Budget budget) {
        Path relative = root.path().relativize(path).normalize();
        String logicalPath = depth == 0 ? null : relative.toString().replace(path.getFileSystem().getSeparator(), "/");
        if (relative.isAbsolute() || relative.startsWith("..")) {
            throw new OverlayException(
                    OverlayErrorCode.PATH_ESCAPE,
                    root.layer(),
                    root.identity(),
                    logicalPath,
                    null,
                    "相对路径规范化后逃逸源根");
        }
        budget.visit(root, logicalPath, depth);

        Path realPath;
        BasicFileAttributes attributes;
        try {
            realPath = depth == 0 ? realRoot : physicalPath.toRealPath();
            if (!realPath.startsWith(realRoot)) {
                throw new OverlayException(
                        OverlayErrorCode.PATH_ESCAPE,
                        root.layer(),
                        root.identity(),
                        logicalPath,
                        null,
                        "符号链接解析后离开声明源根");
            }
            attributes = Files.readAttributes(realPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException exception) {
            throw readFailure(root, logicalPath, null, "核对源路径或文件类型失败");
        }

        if (attributes.isDirectory()) {
            // 只记录当前分支的目录身份，允许不同逻辑路径引用同一个根内目录。
            Object fileKey = attributes.fileKey();
            Object directoryIdentity = fileKey == null ? realPath : fileKey;
            if (!ancestorDirectories.add(directoryIdentity)) {
                throw readFailure(root, logicalPath, null, "源目录存在循环链接");
            }
            try (var children = Files.newDirectoryStream(realPath)) {
                for (Path child : children) {
                    collectEntry(root, realRoot, path.resolve(child.getFileName()), child, depth + 1,
                            ancestorDirectories, grouped, budget);
                }
            } catch (IOException | DirectoryIteratorException exception) {
                throw readFailure(root, logicalPath, null, "遍历源目录失败");
            } finally {
                ancestorDirectories.remove(directoryIdentity);
            }
            return;
        }
        if (depth == 0 || !attributes.isRegularFile()) {
            throw readFailure(root, logicalPath, null, depth == 0 ? "源根已不再是目录" : "源文件不是普通文件");
        }

        String sha256;
        try {
            sha256 = budget.hashFile(root, logicalPath, realPath, attributes.size());
        } catch (IOException | UnsupportedOperationException exception) {
            throw readFailure(root, logicalPath, null, "读取源文件失败");
        }
        String fileType = logicalPath.endsWith(".java") ? "java" : "resource";
        String fqcn = fileType.equals("java") ? deriveFqcn(logicalPath) : null;
        OverlayCandidate candidate = new OverlayCandidate(
                logicalPath, root.layer(), root.identity(), path, sha256, fileType, fqcn);
        grouped.computeIfAbsent(logicalPath, ignored -> new ArrayList<>()).add(candidate);
    }

    private static OverlayException readFailure(SourceRoot root, String logicalPath, String fieldPath, String message) {
        return new OverlayException(
                OverlayErrorCode.READ_FAILURE, root.layer(), root.identity(), logicalPath, fieldPath, message);
    }

    private static final class Budget {
        private final Limits limits;
        private final byte[] buffer = new byte[8 * 1024];
        private int remainingEntries;
        private long remainingTotalBytes;

        private Budget(Limits limits) {
            this.limits = limits;
            remainingEntries = limits.maxEntries();
            remainingTotalBytes = limits.maxTotalBytes();
        }

        private void visit(SourceRoot root, String logicalPath, long depth) {
            if (depth > limits.maxDepth()) {
                throw readFailure(root, logicalPath, "limits.depth", "源路径深度超过解析上限");
            }
            if (remainingEntries <= 0) {
                throw readFailure(root, logicalPath, "limits.entries", "源目录和文件的条目数超过解析上限");
            }
            remainingEntries--;
        }

        private String hashFile(SourceRoot root, String logicalPath, Path realPath, long size) throws IOException {
            long remainingFileBytes = limits.maxFileBytes();
            checkBytes(root, logicalPath, size, remainingFileBytes);
            MessageDigest digest;
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException exception) {
                throw new IllegalStateException("运行时不支持 SHA-256", exception);
            }
            try (var input = Files.newInputStream(realPath, LinkOption.NOFOLLOW_LINKS)) {
                while (true) {
                    long remaining = Math.min(remainingFileBytes, remainingTotalBytes);
                    // 到达上限时只探测一个字节，区分恰好读完和超限。
                    int requested = (int) Math.max(1, Math.min(buffer.length, remaining));
                    int count = input.read(buffer, 0, requested);
                    if (count == -1) {
                        return HexFormat.of().formatHex(digest.digest());
                    }
                    checkBytes(root, logicalPath, count, remainingFileBytes);
                    remainingFileBytes -= count;
                    remainingTotalBytes -= count;
                    digest.update(buffer, 0, count);
                }
            }
        }

        private void checkBytes(SourceRoot root, String logicalPath, long bytes, long remainingFileBytes) {
            if (bytes > remainingFileBytes) {
                throw readFailure(root, logicalPath, "limits.fileBytes", "单个源文件的字节数超过解析上限");
            }
            if (bytes > remainingTotalBytes) {
                throw readFailure(root, logicalPath, "limits.totalBytes", "源文件累计字节数超过解析上限");
            }
        }
    }

    /** 按规范化逻辑路径推导 FQCN，不读取 Java 源码文本。 */
    static String deriveFqcn(String logicalPath) {
        if (!logicalPath.endsWith(".java")) {
            throw new IllegalArgumentException("Java 逻辑路径必须以 .java 结尾");
        }
        return logicalPath.substring(0, logicalPath.length() - ".java".length()).replace('/', '.');
    }

    /** 校验候选模型中的 FQCN 冲突，供解析器和纯引擎测试共同复用。 */
    static void validateFqcnCandidates(List<OverlayCandidate> candidates) {
        OverlaySelection.validateFqcnCandidates(candidates);
    }
}
