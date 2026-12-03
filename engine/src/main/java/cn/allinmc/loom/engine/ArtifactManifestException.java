package cn.allinmc.loom.engine;

import java.util.Objects;

/** 清单编解码失败时暴露稳定错误码和字段路径。 */
public final class ArtifactManifestException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public static final String FORMAT_CODE = "AICL-ARTIFACT-MANIFEST-FORMAT";
    public static final String VERSION_CODE = "AICL-ARTIFACT-MANIFEST-VERSION";
    public static final String PATH_CODE = "AICL-ARTIFACT-MANIFEST-PATH";
    public static final String SEMANTICS_CODE = "AICL-ARTIFACT-MANIFEST-SEMANTICS";
    public static final String MANIFEST_CONFLICT_CODE = "AICL-ARTIFACT-MANIFEST-CONFLICT";
    public static final String MANIFEST_CORRUPT_CODE = "AICL-ARTIFACT-MANIFEST-CORRUPT";
    public static final String RECOVERY_OWNER_CODE = "AICL-ARTIFACT-RECOVERY-OWNER";
    public static final String RECOVERY_INCOMPLETE_CODE = "AICL-ARTIFACT-RECOVERY-INCOMPLETE";
    public static final String RECOVERY_UNKNOWN_CODE = "AICL-ARTIFACT-RECOVERY-UNKNOWN";
    public static final String RECOVERY_CLEANUP_CODE = "AICL-ARTIFACT-RECOVERY-CLEANUP";
    public static final String MANIFEST_CONFLICT = MANIFEST_CONFLICT_CODE;
    public static final String MANIFEST_CORRUPT = MANIFEST_CORRUPT_CODE;
    public static final String RECOVERY_OWNER = RECOVERY_OWNER_CODE;
    public static final String RECOVERY_INCOMPLETE = RECOVERY_INCOMPLETE_CODE;
    public static final String RECOVERY_UNKNOWN = RECOVERY_UNKNOWN_CODE;
    public static final String RECOVERY_CLEANUP = RECOVERY_CLEANUP_CODE;

    private final String code;
    private final String fieldPath;

    public ArtifactManifestException(String code, String fieldPath, String message) {
        this(code, fieldPath, message, null);
    }

    public ArtifactManifestException(String code, String fieldPath, String message, Throwable cause) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.code = Objects.requireNonNull(code, "code");
        this.fieldPath = Objects.requireNonNull(fieldPath, "fieldPath");
    }

    static ArtifactManifestException of(String code, String fieldPath, String message) {
        return new ArtifactManifestException(code, fieldPath, message);
    }

    static ArtifactManifestException of(String code, String fieldPath, String message, Throwable cause) {
        return new ArtifactManifestException(code, fieldPath, message, cause);
    }

    public String code() {
        return code;
    }

    public String fieldPath() {
        return fieldPath;
    }
}
