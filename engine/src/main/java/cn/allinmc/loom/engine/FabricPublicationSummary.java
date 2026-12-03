package cn.allinmc.loom.engine;

import java.util.Locale;
import java.util.regex.Pattern;

/** 记录 Fabric 发布所需稳定事实的不可变摘要模型。 */
public record FabricPublicationSummary(
        int schema,
        String targetIdentity,
        String toolchainIdentity,
        String mappingIdentity,
        String provenanceIdentity,
        String inputKey,
        String planSha256,
        String compileIdentity,
        String remapIdentity,
        String overlayIdentity,
        Result result) {
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern UUID = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(?![A-Za-z0-9])");
    private static final Pattern PID = Pattern.compile("(?i)(?:\\bpid\\b|\\bprocess(?:Id| ID)?\\b)\\s*[=:]?\\s*\\d+");
    private static final Pattern TIMESTAMP = Pattern.compile(
            "(?:\\b\\d{4}-\\d{2}-\\d{2}(?:[T ]\\d{2}:\\d{2}(?::\\d{2}(?:\\.\\d{1,9})?)?(?:Z|[+-]\\d{2}:?\\d{2})?)?\\b|\\b\\d{10,13}\\b)");

    public FabricPublicationSummary {
        if (schema != 1) {
            throw error("schema", "只支持摘要版本 1");
        }
        requireToken(targetIdentity, "targetIdentity");
        requireStableText(toolchainIdentity, "toolchainIdentity");
        requireStableText(mappingIdentity, "mappingIdentity");
        requireStableText(provenanceIdentity, "provenanceIdentity");
        requireDigest(inputKey, "inputKey");
        requireDigest(planSha256, "planSha256");
        requireStableText(compileIdentity, "compileIdentity");
        requireStableText(remapIdentity, "remapIdentity");
        requireStableText(overlayIdentity, "overlayIdentity");
        if (result == null) {
            throw error("result", "结果事实不能为空");
        }
    }

    static void requireToken(String value, String fieldPath) {
        try {
            ArtifactPathRules.token(value, fieldPath);
        } catch (ArtifactManifestException exception) {
            throw error(fieldPath, "必须是单段安全标识且长度不得超过 128 个字符");
        }
    }

    static void requireDigest(String value, String fieldPath) {
        if (value == null || !DIGEST.matcher(value).matches()) {
            throw error(fieldPath, "必须是 64 位小写 SHA-256");
        }
    }

    static void requireStableText(String value, String fieldPath) {
        if (value == null || value.isEmpty() || value.length() > 512
                || value.contains("/") || value.contains("\\")
                || UUID.matcher(value).find() || PID.matcher(value).find() || TIMESTAMP.matcher(value).find()) {
            throw error(fieldPath, "必须是稳定文本且不得包含路径、进程标识、随机标识或时间信息");
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isISOControl(character)) {
                throw error(fieldPath, "不得包含控制字符");
            }
            if (Character.isHighSurrogate(character)) {
                if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(index + 1))) {
                    throw error(fieldPath, "不得包含非法 Unicode");
                }
                index++;
            } else if (Character.isLowSurrogate(character)) {
                throw error(fieldPath, "不得包含非法 Unicode");
            }
        }
    }

    private static FabricPublicationException error(String fieldPath, String message) {
        return new FabricPublicationException(FabricPublicationException.SUMMARY_CODE, fieldPath, message);
    }

    public record Result(
            ArtifactPublicationResult.StorageKind storageKind,
            String relativePath,
            String sha256,
            long size) {
        public Result {
            if (storageKind == null) {
                throw error("result.storageKind", "存储范围不能为空");
            }
            try {
                relativePath = ArtifactPathRules.relativePath(relativePath, "result.relativePath");
            } catch (ArtifactManifestException exception) {
                throw error("result.relativePath", "必须是安全的规范相对路径");
            }
            requireDigest(sha256, "result.sha256");
            if (size <= 0) {
                throw error("result.size", "结果长度必须是正整数");
            }
        }

        public String storageKindName() {
            return storageKind.name().toLowerCase(Locale.ROOT);
        }
    }
}
