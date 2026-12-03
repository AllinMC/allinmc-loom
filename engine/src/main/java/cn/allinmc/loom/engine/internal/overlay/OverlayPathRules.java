package cn.allinmc.loom.engine.internal.overlay;

import cn.allinmc.loom.engine.internal.path.PathSyntax;
import java.io.IOException;
import java.util.Locale;
import java.util.Set;

/** 不依赖宿主文件系统的选中源清单路径校验。 */
public final class OverlayPathRules {
    private OverlayPathRules() {
    }

    public static String validPath(String logical, boolean selected) throws IOException {
        // 保留旧清单协议对含行终止字符的盘符文本的接受范围。
        if (logical.isEmpty() || logical.length() > 4096 || logical.startsWith("/") || logical.contains("\\")
                || logical.indexOf('\0') >= 0 || (PathSyntax.hasDrivePrefix(logical) && !PathSyntax.hasLineTerminator(logical))
                || PathSyntax.hasInvalidSlashSegments(logical)) {
            throw new IOException("逻辑路径非法");
        }
        String lower = logical.toLowerCase(Locale.ROOT);
        if (selected && (lower.equals("meta-inf/manifest.mf") || lower.endsWith(".class")
                || (lower.endsWith(".java") && !logical.endsWith(".java")))) {
            throw new IOException("禁止将 JAR 保留条目或 class 文件作为资源");
        }
        return logical;
    }

    /** 将已验证逻辑路径的全部父目录键加入集合。 */
    public static void collectParents(String logical, Set<String> parents) {
        for (int slash = logical.lastIndexOf('/'); slash >= 0; slash = logical.lastIndexOf('/', slash - 1)) {
            parents.add(logical.substring(0, slash));
        }
    }
}
