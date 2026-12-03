package cn.allinmc.loom.engine;

import java.util.Objects;

/** Fabric 构件下载和验证失败的稳定诊断。 */
public class FabricArtifactDownloadException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String code;
    private final String fieldPath;

    public FabricArtifactDownloadException(String code, String fieldPath, String message) {
        this(code, fieldPath, message, null);
    }

    public FabricArtifactDownloadException(String code, String fieldPath, String message, Throwable cause) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.code = Objects.requireNonNull(code, "code");
        this.fieldPath = Objects.requireNonNull(fieldPath, "fieldPath");
    }

    public String code() {
        return code;
    }

    public String fieldPath() {
        return fieldPath;
    }
}
