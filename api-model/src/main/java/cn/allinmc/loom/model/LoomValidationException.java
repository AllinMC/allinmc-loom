package cn.allinmc.loom.model;

/** DSL 声明值无法转换为不可变模型时抛出的稳定异常。 */
public final class LoomValidationException extends IllegalArgumentException {
    private final LoomErrorCode errorCode;
    private final String fieldPath;

    public LoomValidationException(LoomErrorCode errorCode, String fieldPath, String message) {
        super("[" + errorCode.value() + "] 字段 " + fieldPath + "：" + message);
        this.errorCode = errorCode;
        this.fieldPath = fieldPath;
    }

    public LoomErrorCode errorCode() {
        return errorCode;
    }

    public String fieldPath() {
        return fieldPath;
    }
}
