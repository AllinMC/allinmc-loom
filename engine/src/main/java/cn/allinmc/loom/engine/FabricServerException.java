package cn.allinmc.loom.engine;

import java.util.Objects;

/** 服务端运行边界的诊断只携带稳定码、逻辑字段和安全说明。 */
public final class FabricServerException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String code;
    private final String field;

    public FabricServerException(String code, String field, String description) {
        super(Objects.requireNonNull(description, "description"));
        this.code = Objects.requireNonNull(code, "code");
        this.field = Objects.requireNonNull(field, "field");
    }

    public String code() {
        return code;
    }

    public String field() {
        return field;
    }
}
