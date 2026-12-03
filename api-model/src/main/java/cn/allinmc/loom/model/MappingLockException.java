package cn.allinmc.loom.model;

import java.util.Objects;

/** 映射锁编解码或结构校验失败时抛出的稳定异常。 */
public final class MappingLockException extends RuntimeException {
    private final String code;
    private final String fieldPath;

    public MappingLockException(String code, String fieldPath, String message) {
        this(code, fieldPath, message, null);
    }

    public MappingLockException(String code, String fieldPath, String message, Throwable cause) {
        super(formatMessage(code, fieldPath, message), cause);
        this.code = requireText(code, "code");
        this.fieldPath = fieldPath;
    }

    public String code() {
        return code;
    }

    public String fieldPath() {
        return fieldPath;
    }

    private static String formatMessage(String code, String fieldPath, String message) {
        requireText(code, "code");
        requireText(message, "message");
        return code + (fieldPath == null || fieldPath.isBlank() ? "" : "（字段=" + fieldPath + "）") + "：" + message;
    }

    private static String requireText(String value, String name) {
        return Objects.requireNonNull(value, name);
    }
}
