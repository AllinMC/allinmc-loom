package cn.allinmc.loom.engine.internal.schema;

import cn.allinmc.loom.engine.internal.path.PathSyntax;
import java.util.function.Predicate;

/** 保留随包 Schema 的形状边界，而不是把它们替换成更严格的 Java codec 语义。 */
enum PathShape {
    ARTIFACT_RELATIVE(PathShape::artifactRelative),
    ARTIFACT_TOKEN(value -> asciiToken(value, 0, lineEnd(value), false, false)),
    PLAN_ID(value -> asciiToken(value, 0, value.length(), true, false)),
    FIXTURE_URI(PathShape::fixtureUri),
    PLANNER_PORTABLE(value -> !rooted(value) && !PathSyntax.hasDriveAbsolutePrefix(value)),
    PLANNER_URI_COMPONENT(value -> asciiToken(value, 0, lineEnd(value), false, true));

    private static final String FIXTURE_PREFIX = "fixture://";
    private final Predicate<String> assertion;

    PathShape(Predicate<String> assertion) {
        this.assertion = assertion;
    }

    static PathShape parse(String rule) {
        if (rule == null) {
            throw new IllegalArgumentException("路径关键字的参数必须是形状名称");
        }
        return switch (rule) {
            case "artifactRelative" -> ARTIFACT_RELATIVE;
            case "artifactToken" -> ARTIFACT_TOKEN;
            case "planId" -> PLAN_ID;
            case "fixtureUri" -> FIXTURE_URI;
            case "plannerPortable" -> PLANNER_PORTABLE;
            case "plannerUriComponent" -> PLANNER_URI_COMPONENT;
            default -> throw new IllegalArgumentException("路径关键字声明了未知形状");
        };
    }

    boolean accepts(String value) {
        return assertion.test(value);
    }

    private static boolean artifactRelative(String value) {
        int end = lineEnd(value);
        if (value.isEmpty() || value.charAt(0) < 0x20 || rooted(value)
                || PathSyntax.hasDriveAbsolutePrefix(value) || value.startsWith("file:")) {
            return false;
        }
        int firstBreak = end;
        for (int i = 0; i < end; i++) {
            char character = value.charAt(i);
            if (character < 0x20) {
                return false;
            }
            if (firstBreak == end && isLineTerminator(character)) {
                firstBreak = i;
            }
        }
        // 旧断言只在第一行内搜索反斜杠和非法段；最后的单个斜杠不算空段。
        String prefix = value.substring(0, firstBreak);
        if (prefix.indexOf('\\') >= 0 || prefix.contains("//")) {
            return false;
        }
        int completeEnd = firstBreak == end ? firstBreak : prefix.lastIndexOf('/');
        if (completeEnd > 0 && prefix.charAt(completeEnd - 1) == '/') {
            completeEnd--;
        }
        return completeEnd <= 0 || !PathSyntax.hasInvalidSlashSegments(prefix.substring(0, completeEnd));
    }

    private static boolean fixtureUri(String value) {
        if (!value.startsWith(FIXTURE_PREFIX)) {
            return false;
        }
        int start = FIXTURE_PREFIX.length();
        int slash = value.indexOf('/', start);
        return slash >= 0 && asciiToken(value, start, slash, true, true)
                && asciiToken(value, slash + 1, lineEnd(value), true, true);
    }

    private static boolean asciiToken(String value, int start, int end, boolean alphanumericStart, boolean tilde) {
        if (start >= end || (alphanumericStart && !PathSyntax.isAsciiAlphanumeric(value.charAt(start)))) {
            return false;
        }
        for (int i = start; i < end; i++) {
            char character = value.charAt(i);
            if (!PathSyntax.isAsciiAlphanumeric(character) && character != '.' && character != '_'
                    && character != '-' && !(tilde && character == '~')) {
                return false;
            }
        }
        return true;
    }

    private static boolean rooted(String value) {
        return value.startsWith("/") || value.startsWith("\\");
    }

    private static int lineEnd(String value) {
        int end = value.length();
        if (value.endsWith("\r\n")) {
            return end - 2;
        }
        // 保留 NetworkNT 默认 JDK 匹配器原先允许在末尾行终止符前结束的形状。
        return end > 0 && isLineTerminator(value.charAt(end - 1)) ? end - 1 : end;
    }

    private static boolean isLineTerminator(char character) {
        return character == '\n' || character == '\r' || character == '\u0085'
                || character == '\u2028' || character == '\u2029';
    }
}
