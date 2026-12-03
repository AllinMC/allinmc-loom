package cn.allinmc.loom.engine.internal.path;

import java.util.ArrayList;
import java.util.List;

/** 路径协议共用的字面原语，不代表任何协议的完整校验。 */
public final class PathSyntax {
    private PathSyntax() {
    }

    public static boolean isAsciiLetter(char value) {
        return (value >= 'A' && value <= 'Z') || (value >= 'a' && value <= 'z');
    }

    public static boolean isAsciiDigit(char value) {
        return value >= '0' && value <= '9';
    }

    public static boolean isAsciiAlphanumeric(char value) {
        return isAsciiLetter(value) || isAsciiDigit(value);
    }

    public static boolean hasDrivePrefix(String value) {
        return value.length() >= 2 && isAsciiLetter(value.charAt(0)) && value.charAt(1) == ':';
    }

    public static boolean hasDriveAbsolutePrefix(String value) {
        return value.length() >= 3 && hasDrivePrefix(value) && (value.charAt(2) == '/' || value.charAt(2) == '\\');
    }

    /** 检查斜杠分隔的全部段，包括首尾空段；不检查其他字符。 */
    public static boolean hasInvalidSlashSegments(String value) {
        int start = 0;
        for (int end = 0; end <= value.length(); end++) {
            if (end == value.length() || value.charAt(end) == '/') {
                if (isEmptyOrDotSegment(value, start, end)) {
                    return true;
                }
                start = end + 1;
            }
        }
        return false;
    }

    /** 调用方提供同一段的起点（含）和终点（不含）。 */
    public static boolean isEmptyOrDotSegment(String value, int start, int end) {
        int length = end - start;
        return length == 0 || (length == 1 && value.charAt(start) == '.')
                || (length == 2 && value.charAt(start) == '.' && value.charAt(start + 1) == '.');
    }

    /** 按单个字面分隔符拆段，保留首尾及中间的空段。 */
    public static List<String> splitLiteral(String value, char delimiter) {
        var parts = new ArrayList<String>();
        int start = 0;
        for (int end = value.indexOf(delimiter); end >= 0; end = value.indexOf(delimiter, start)) {
            parts.add(value.substring(start, end));
            start = end + 1;
        }
        parts.add(value.substring(start));
        return parts;
    }

    /** 仅识别部分历史路径规则使用的五种行终止字符。 */
    public static boolean hasLineTerminator(String value) {
        for (int index = 0; index < value.length(); index++) {
            switch (value.charAt(index)) {
                case '\n', '\r', '\u0085', '\u2028', '\u2029' -> {
                    return true;
                }
                default -> {
                }
            }
        }
        return false;
    }
}
