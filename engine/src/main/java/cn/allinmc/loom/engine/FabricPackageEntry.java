package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.path.PathSyntax;
import java.util.Arrays;
import java.util.Objects;

/** 一个待写入 Fabric JAR 的规范化 entry。 */
public final class FabricPackageEntry {
    private final String name;
    private final byte[] bytes;
    private final boolean symbolicLink;
    private final String symbolicLinkTarget;

    public FabricPackageEntry(String name, byte[] bytes) {
        this(name, bytes, false, null);
    }

    static FabricPackageEntry symbolicLink(String name, String target) {
        return new FabricPackageEntry(name, new byte[0], true, target);
    }

    private FabricPackageEntry(String name, byte[] bytes, boolean symbolicLink, String target) {
        this.name = normalizeName(name);
        this.bytes = Arrays.copyOf(Objects.requireNonNull(bytes, "bytes"), bytes.length);
        this.symbolicLink = symbolicLink;
        this.symbolicLinkTarget = target;
        if (symbolicLink && (target == null || target.isBlank())) {
            throw new FabricPackageException(
                    FabricPackageException.SYMBOLIC_LINK_CODE, "entry", "符号链接目标不能为空");
        }
    }

    public String name() {
        return name;
    }

    public byte[] bytes() {
        return Arrays.copyOf(bytes, bytes.length);
    }

    public boolean symbolicLink() {
        return symbolicLink;
    }

    public boolean isSymbolicLink() {
        return symbolicLink;
    }

    public String symbolicLinkTarget() {
        return symbolicLinkTarget;
    }

    static String normalizeName(String value) {
        if (value == null || value.isBlank()) {
            throw new FabricPackageException(
                    FabricPackageException.PATH_CODE, "entry", "entry 名称不能为空");
        }
        String name = value.replace('\\', '/');
        // 保留旧条目协议对含行终止字符名称的接受范围。
        if (name.startsWith("/") || (PathSyntax.hasDriveAbsolutePrefix(name) && !PathSyntax.hasLineTerminator(name))) {
            throw new FabricPackageException(
                    FabricPackageException.PATH_CODE, value, "entry 不得是绝对路径");
        }
        if (PathSyntax.hasInvalidSlashSegments(name)) {
            throw new FabricPackageException(
                    FabricPackageException.PATH_CODE, value, "entry 路径包含非法片段");
        }
        return name;
    }
}
