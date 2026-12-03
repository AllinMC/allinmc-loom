package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.artifact.ArtifactPathValidation;
import java.util.Locale;
import java.util.regex.Pattern;

/** FR-09B 与清单协议共用的稳定标识和相对路径规则。 */
final class ArtifactPathRules {
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private ArtifactPathRules() {
    }

    static String token(String value, String fieldPath) {
        if (!ArtifactPathValidation.isToken(value)) {
            throw ArtifactManifestException.of(
                    ArtifactManifestException.PATH_CODE,
                    fieldPath,
                    "必须是单段安全路径标识且长度不得超过 128 个字符");
        }
        return value;
    }

    static void validateTokenForPublication(String value, String fieldPath) {
        if (!ArtifactPathValidation.isToken(value)) {
            throw ArtifactPublicationException.of(
                    ArtifactPublicationException.PATH_CODE,
                    fieldPath,
                    "必须是单段安全路径标识且长度不得超过 128 个字符");
        }
    }

    static void validateDigestForPublication(String value, String fieldPath) {
        if (value == null || !SHA256.matcher(value).matches()) {
            throw ArtifactPublicationException.of(
                    ArtifactPublicationException.DIGEST_CODE,
                    fieldPath,
                    "预期摘要必须是 64 位小写 SHA-256");
        }
    }

    static String relativePath(String value, String fieldPath) {
        String error = ArtifactPathValidation.relativePathError(value);
        if (error != null) {
            throw ArtifactManifestException.of(ArtifactManifestException.PATH_CODE, fieldPath, error);
        }
        return value;
    }

    static String digest(String value, String fieldPath) {
        if (value == null || !SHA256.matcher(value).matches()) {
            throw ArtifactManifestException.of(
                    ArtifactManifestException.FORMAT_CODE, fieldPath, "必须是 64 位小写 SHA-256");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    static String text(String value, String fieldPath, int maxLength) {
            if (value == null || value.isEmpty() || value.length() > maxLength) {
                throw ArtifactManifestException.of(
                        ArtifactManifestException.FORMAT_CODE, fieldPath, "文本不能为空且长度不能超限");
            }
            for (int index = 0; index < value.length(); index++) {
                char character = value.charAt(index);
                if (Character.isISOControl(character)) {
                    throw ArtifactManifestException.of(
                            ArtifactManifestException.FORMAT_CODE, fieldPath, "文本包含非法字符");
                }
                if (Character.isHighSurrogate(character)) {
                    if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(index + 1))) {
                        throw ArtifactManifestException.of(
                                ArtifactManifestException.FORMAT_CODE, fieldPath, "文本包含非法 Unicode");
                    }
                    index++;
                } else if (Character.isLowSurrogate(character)) {
                    throw ArtifactManifestException.of(
                            ArtifactManifestException.FORMAT_CODE, fieldPath, "文本包含非法 Unicode");
                }
            }
            return value;
        }
}
