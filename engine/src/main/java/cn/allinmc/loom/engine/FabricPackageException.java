package cn.allinmc.loom.engine;

import java.util.Objects;

/** package 契约失败时暴露稳定错误码、字段路径和清理范围。 */
public final class FabricPackageException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public static final String PATH_CODE = "AICL-FABRIC-PACKAGE-PATH";
    public static final String DUPLICATE_ENTRY_CODE = "AICL-FABRIC-PACKAGE-DUPLICATE-ENTRY";
    public static final String SYMBOLIC_LINK_CODE = "AICL-FABRIC-PACKAGE-SYMBOLIC-LINK";
    public static final String FORMAT_CODE = "AICL-FABRIC-PACKAGE-FORMAT";
    public static final String LENGTH_CODE = "AICL-FABRIC-PACKAGE-LENGTH";
    public static final String SHA256_CODE = "AICL-FABRIC-PACKAGE-SHA256";
    public static final String WRITE_CODE = "AICL-FABRIC-PACKAGE-WRITE";
    public static final String VERIFY_CODE = "AICL-FABRIC-PACKAGE-VERIFY";

    private final String code;
    private final String fieldPath;
    private final boolean cleanedStagingOnly;

    public FabricPackageException(String code, String fieldPath, String message) {
        this(code, fieldPath, message, null, false);
    }

    public FabricPackageException(
            String code, String fieldPath, String message, Throwable cause, boolean cleanedStagingOnly) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.code = Objects.requireNonNull(code, "code");
        this.fieldPath = Objects.requireNonNull(fieldPath, "fieldPath");
        this.cleanedStagingOnly = cleanedStagingOnly;
    }

    FabricPackageException cleaned() {
        return new FabricPackageException(code, fieldPath, getMessage(), getCause(), true);
    }

    public String code() {
        return code;
    }

    public String fieldPath() {
        return fieldPath;
    }

    public boolean cleanedStagingOnly() {
        return cleanedStagingOnly;
    }
}
