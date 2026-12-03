package cn.allinmc.loom.engine;

import java.util.Objects;

/** Fabric 编译契约失败的稳定诊断。 */
public class FabricCompileException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String code;
    private final String diagnostic;

    public FabricCompileException(String code, String diagnostic) {
        this(code, diagnostic, null);
    }

    public FabricCompileException(String code, String diagnostic, Throwable cause) {
        super(Objects.requireNonNull(diagnostic, "diagnostic"), cause);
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
