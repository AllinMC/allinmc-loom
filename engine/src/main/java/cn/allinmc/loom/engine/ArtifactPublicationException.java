package cn.allinmc.loom.engine;

import java.util.Objects;

public final class ArtifactPublicationException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public static final String PATH_CODE = "AICL-ARTIFACT-PATH";
    public static final String OWNER_CODE = "AICL-ARTIFACT-OWNER";
    public static final String FORMAT_CODE = "AICL-ARTIFACT-FORMAT";
    public static final String DIGEST_CODE = "AICL-ARTIFACT-DIGEST";
    public static final String CONFLICT_CODE = "AICL-ARTIFACT-CONFLICT";
    public static final String SHARED_UNSUPPORTED_CODE = "AICL-ARTIFACT-SHARED-UNSUPPORTED";
    public static final String PUBLISH_CODE = "AICL-ARTIFACT-PUBLISH";
    public static final String PUBLISH_PERMISSION_CODE = "AICL-ARTIFACT-PUBLISH-PERMISSION";
    public static final String PUBLISH_SPACE_CODE = "AICL-ARTIFACT-PUBLISH-SPACE";
    public static final String PUBLISH_UNKNOWN_CODE = "AICL-ARTIFACT-PUBLISH-UNKNOWN";

    private final String code;
    private final String fieldPath;

    public ArtifactPublicationException(String code, String fieldPath, String message) {
        this(code, fieldPath, message, null);
    }

    public ArtifactPublicationException(String code, String fieldPath, String message, Throwable cause) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.code = Objects.requireNonNull(code, "code");
        this.fieldPath = Objects.requireNonNull(fieldPath, "fieldPath");
    }

    static ArtifactPublicationException of(String code, String fieldPath, String detail) {
        return new ArtifactPublicationException(code, fieldPath, detail);
    }

    static ArtifactPublicationException of(String code, String fieldPath, String detail, Throwable cause) {
        return new ArtifactPublicationException(code, fieldPath, detail, cause);
    }

    public String code() {
        return code;
    }

    public String fieldPath() {
        return fieldPath;
    }
}
