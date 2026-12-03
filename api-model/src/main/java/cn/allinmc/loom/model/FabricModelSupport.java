package cn.allinmc.loom.model;

import java.util.Locale;

/** Fabric 纯值模型共用的字段校验。 */
final class FabricModelSupport {
    private FabricModelSupport() {}

    static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }

    static String optional(String value, String field) {
        return value == null ? null : required(value, field);
    }

    static String hexDigest(String value, String field) {
        value = required(value, field).toLowerCase(Locale.ROOT);
        if (!value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(field + " 必须是 64 位十六进制摘要");
        }
        return value;
    }

    static String nullableHexDigest(String value, String field) {
        return value == null ? null : hexDigest(value, field);
    }

    static String namespace(String value, String field) {
        value = required(value, field);
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
            throw new IllegalArgumentException(field + " 格式非法");
        }
        return value;
    }

    static String value(Object value) {
        return value == null ? "<missing>" : String.valueOf(value);
    }
}
