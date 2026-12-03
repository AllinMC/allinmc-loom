package cn.allinmc.loom.model;

import java.util.Locale;

/** 元数据来源、声明摘要和解析器身份。 */
public record Provenance(String sourceUri, String declaredDigest, String parserVersion) {
    public Provenance {
        sourceUri = required(sourceUri, "sourceUri");
        declaredDigest = required(declaredDigest, "declaredDigest").toLowerCase(Locale.ROOT);
        if (!declaredDigest.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            throw new IllegalArgumentException("declaredDigest 必须是 40 或 64 位十六进制摘要");
        }
        parserVersion = required(parserVersion, "parserVersion");
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
