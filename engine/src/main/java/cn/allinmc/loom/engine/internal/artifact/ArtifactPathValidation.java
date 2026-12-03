package cn.allinmc.loom.engine.internal.artifact;

import cn.allinmc.loom.engine.internal.path.PathSyntax;

/** 制品逻辑路径和目录标识的纯文本校验。 */
public final class ArtifactPathValidation {
    private ArtifactPathValidation() {
    }

    public static boolean isToken(String value) {
        if (value == null || value.isEmpty() || value.length() > 128 || ".".equals(value) || "..".equals(value)) {
            return false;
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (!PathSyntax.isAsciiAlphanumeric(character) && character != '.' && character != '_' && character != '-') {
                return false;
            }
        }
        return true;
    }

    /** 返回首个失败原因，合法时返回空值。 */
    public static String relativePathError(String value) {
        // 保留旧协议对含行终止字符的盘符文本及其后续诊断的处理。
        if (value == null || value.isEmpty() || value.startsWith("/") || value.contains("\\")
                || value.regionMatches(true, 0, "file:", 0, 5)
                || (PathSyntax.hasDriveAbsolutePrefix(value) && !PathSyntax.hasLineTerminator(value))) {
            return "必须是安全的规范相对路径";
        }
        for (int start = 0; start <= value.length();) {
            int slash = value.indexOf('/', start);
            int end = slash < 0 ? value.length() : slash;
            if (PathSyntax.isEmptyOrDotSegment(value, start, end)) {
                return "不得包含空段、. 或 ..";
            }
            for (int index = start; index < end; index++) {
                if (Character.isISOControl(value.charAt(index))) {
                    return "不得包含控制字符";
                }
            }
            start = end + 1;
        }
        return null;
    }
}
