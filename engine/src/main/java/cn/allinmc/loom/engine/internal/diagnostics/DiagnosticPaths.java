package cn.allinmc.loom.engine.internal.diagnostics;

import cn.allinmc.loom.engine.internal.path.PathSyntax;

/** 保留各版本 1 诊断投影对文本中路径前缀的判定范围。 */
public final class DiagnosticPaths {
    private DiagnosticPaths() {
    }

    /** 构件诊断与映射锁文本识别单斜杠、双斜杠及盘符，不额外识别反斜杠开头的网络路径。 */
    public static boolean containsManifestOrLockPath(String text) {
        return containsDelimitedPath(text, false);
    }

    /** 映射来源证据保留逻辑 URI，但识别明确的网络路径及开头的文件 URI。 */
    public static boolean containsMappingEvidencePath(String text) {
        return text.startsWith("file:/") || containsDelimitedPath(text, true);
    }

    private static boolean containsDelimitedPath(String text, boolean evidence) {
        for (int index = 0; index < text.length(); index++) {
            if (index != 0 && !isAsciiDelimiter(text.charAt(index - 1))) {
                continue;
            }
            if (driveAbsoluteAt(text, index)
                    || text.charAt(index) == '/' && (!evidence || !text.startsWith("//", index))) {
                return true;
            }
            if (evidence && index < text.length() - 2 && text.startsWith("\\\\", index)
                    && !isAsciiWhitespace(text.charAt(index + 2))) {
                return true;
            }
        }
        return false;
    }

    /** 只检查后端节点声明中的路径形态，不检查任意诊断字段或消息。 */
    public static boolean containsBackendDeclarationPath(String text) {
        for (int index = 0; index < text.length(); index++) {
            if ((index == 0 || isDeclarationDelimiter(text.charAt(index - 1)))
                    && declarationPathStart(text, index)) {
                return true;
            }
            if (text.charAt(index) == ':' && (text.startsWith("\\\\", index + 1)
                    || text.startsWith("/", index + 1) && !text.startsWith("//", index + 1))) {
                return true;
            }
            if ((driveAbsoluteAt(text, index) || fileAbsoluteAt(text, index)) && !hasWordBefore(text, index)) {
                return true;
            }
        }
        return false;
    }

    private static boolean declarationPathStart(String text, int index) {
        char first = text.charAt(index);
        return isSlash(first) || (first == '~' || first == '.') && slashAt(text, index + 1)
                || first == '.' && text.startsWith("..", index) && slashAt(text, index + 2);
    }

    private static boolean isDeclarationDelimiter(char value) {
        return Character.isWhitespace(value) || "=,;|\"'(<[{：".indexOf(value) >= 0;
    }

    private static boolean hasWordBefore(String text, int index) {
        if (index == 0) {
            return false;
        }
        int previous = text.codePointBefore(index);
        if (previous == '_' || Character.isLetterOrDigit(previous)) {
            return true;
        }
        if (Character.getType(previous) == Character.NON_SPACING_MARK) {
            // 保留版本 1 中有字母或数字作基字符时，非间距组合符不产生边界的规则。
            for (int cursor = index - 1; cursor >= 0; cursor--) {
                int character = text.codePointAt(cursor);
                if (Character.getType(character) != Character.NON_SPACING_MARK) {
                    return Character.isLetterOrDigit(character);
                }
            }
        }
        return false;
    }

    private static boolean isAsciiDelimiter(char value) {
        return value == '=' || value == ':' || isAsciiWhitespace(value);
    }

    private static boolean isAsciiWhitespace(char value) {
        return value == ' ' || value >= '\t' && value <= '\r';
    }

    private static boolean driveAbsoluteAt(String text, int index) {
        return index < text.length() - 2 && PathSyntax.isAsciiLetter(text.charAt(index))
                && text.charAt(index + 1) == ':' && isSlash(text.charAt(index + 2));
    }

    private static boolean fileAbsoluteAt(String text, int index) {
        return index < text.length() - 5 && asciiLower(text.charAt(index)) == 'f'
                && asciiLower(text.charAt(index + 1)) == 'i' && asciiLower(text.charAt(index + 2)) == 'l'
                && asciiLower(text.charAt(index + 3)) == 'e' && text.charAt(index + 4) == ':'
                && isSlash(text.charAt(index + 5));
    }

    private static char asciiLower(char value) {
        return value >= 'A' && value <= 'Z' ? (char) (value + ('a' - 'A')) : value;
    }

    private static boolean slashAt(String text, int index) {
        return index < text.length() && isSlash(text.charAt(index));
    }

    private static boolean isSlash(char value) {
        return value == '/' || value == '\\';
    }
}
