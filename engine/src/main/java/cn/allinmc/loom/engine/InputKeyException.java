package cn.allinmc.loom.engine;

import java.util.Objects;

public final class InputKeyException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public static final String ERROR_CODE = "AICL-CACHE-KEY-INVALID";

    private final String fieldPath;

    public InputKeyException(String fieldPath, String detail) {
        super("输入键无效：" + Objects.requireNonNull(fieldPath, "fieldPath")
                + "：" + Objects.requireNonNull(detail, "detail"));
        this.fieldPath = fieldPath;
    }

    static InputKeyException invalid(String fieldPath, String detail) {
        return new InputKeyException(fieldPath, detail);
    }

    public String code() {
        return ERROR_CODE;
    }

    public String fieldPath() {
        return fieldPath;
    }
}
