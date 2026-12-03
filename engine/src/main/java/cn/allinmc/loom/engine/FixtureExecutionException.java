package cn.allinmc.loom.engine;

/** 供演练适配层报告稳定错误码和逻辑字段的异常。 */
public final class FixtureExecutionException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String code;
    private final String fieldPath;

    public FixtureExecutionException(String code, String fieldPath, String message) {
        super("code=" + code + " field=" + fieldPath + " message=" + message);
        this.code = code;
        this.fieldPath = fieldPath;
    }

    public String code() {
        return code;
    }

    public String fieldPath() {
        return fieldPath;
    }
}
