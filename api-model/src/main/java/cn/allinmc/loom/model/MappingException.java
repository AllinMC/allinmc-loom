package cn.allinmc.loom.model;

import java.util.Objects;

/** 映射请求或 fixture 解析失败时抛出的稳定异常。 */
public final class MappingException extends RuntimeException {
    private final MappingErrorCode errorCode;
    private final String fieldPath;

    public MappingException(MappingErrorCode errorCode, String fieldPath, String message) {
        super(formatMessage(errorCode, message));
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
        this.fieldPath = fieldPath;
    }

    public MappingException(MappingErrorCode errorCode, String fieldPath, String message, Throwable cause) {
        super(formatMessage(errorCode, message), cause);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
        this.fieldPath = fieldPath;
    }

    public MappingErrorCode errorCode() {
        return errorCode;
    }

    public String fieldPath() {
        return fieldPath;
    }

    private static String formatMessage(MappingErrorCode errorCode, String message) {
        Objects.requireNonNull(errorCode, "errorCode");
        Objects.requireNonNull(message, "message");
        return errorCode.value() + "：" + message;
    }
}
