package cn.allinmc.loom.engine;

import java.util.Objects;

/** Fabric 重映射契约失败的稳定诊断。 */
public class FabricRemapException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String code;
    private final String diagnostic;

    public FabricRemapException(String code, String diagnostic) {
        this(code, diagnostic, null);
    }

    public FabricRemapException(String code, String diagnostic, Throwable cause) {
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
