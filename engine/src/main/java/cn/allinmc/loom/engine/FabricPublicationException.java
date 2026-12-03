package cn.allinmc.loom.engine;

import java.util.Objects;

/** Fabric 发布编排失败时暴露稳定错误码和字段路径。 */
public final class FabricPublicationException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public static final String REQUEST_CODE = "AICL-FABRIC-PUBLICATION-REQUEST";
    public static final String PACKAGE_CODE = "AICL-FABRIC-PUBLICATION-PACKAGE";
    public static final String DIGEST_CODE = "AICL-FABRIC-PUBLICATION-DIGEST";
    public static final String SUMMARY_CODE = "AICL-FABRIC-PUBLICATION-SUMMARY";
    public static final String MANIFEST_CODE = "AICL-FABRIC-PUBLICATION-MANIFEST";
    public static final String CONFLICT_CODE = "AICL-FABRIC-PUBLICATION-CONFLICT";
    public static final String PUBLISH_CODE = "AICL-FABRIC-PUBLICATION-PUBLISH";

    private final String code;
    private final String fieldPath;

    public FabricPublicationException(String code, String fieldPath, String message) {
        this(code, fieldPath, message, null);
    }

    public FabricPublicationException(String code, String fieldPath, String message, Throwable cause) {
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
