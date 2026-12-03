package cn.allinmc.loom.model;

/** 后端 SPI 允许使用的稳定诊断错误码。 */
public enum BackendErrorCode {
    INPUT_INVALID("AICL-BACKEND-INPUT-INVALID"),
    NOT_FOUND("AICL-BACKEND-NOT-FOUND"),
    UNSUPPORTED("AICL-BACKEND-UNSUPPORTED"),
    CAPABILITY_MISSING("AICL-BACKEND-CAPABILITY-MISSING"),
    TOOLCHAIN_MISSING("AICL-BACKEND-TOOLCHAIN-MISSING"),
    REMAP_CONFLICT("AICL-BACKEND-REMAP-CONFLICT"),
    STEP_INVALID("AICL-BACKEND-STEP-INVALID"),
    STEP_CYCLE("AICL-BACKEND-STEP-CYCLE"),
    DUPLICATE("AICL-BACKEND-DUPLICATE");

    private final String value;

    BackendErrorCode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static BackendErrorCode fromValue(String value) {
        for (BackendErrorCode code : values()) {
            if (code.value.equals(value)) {
                return code;
            }
        }
        throw new IllegalArgumentException("未知后端诊断 code");
    }
}
