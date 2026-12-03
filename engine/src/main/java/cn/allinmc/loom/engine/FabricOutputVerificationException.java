package cn.allinmc.loom.engine;

import java.util.Objects;

/** 编译或重映射输出事实不匹配时的稳定诊断。 */
public final class FabricOutputVerificationException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String code;
    private final String diagnostic;

    public FabricOutputVerificationException(String code, String diagnostic) {
        super(Objects.requireNonNull(diagnostic, "diagnostic"));
        this.code = Objects.requireNonNull(code, "code");
        this.diagnostic = diagnostic;
    }

    public String code() {
        return code;
    }

    public String diagnostic() {
        return diagnostic;
    }
}
