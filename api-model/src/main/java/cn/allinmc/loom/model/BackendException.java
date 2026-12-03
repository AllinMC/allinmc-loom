package cn.allinmc.loom.model;

/** 后端解析失败时携带稳定结构化诊断。 */
public final class BackendException extends RuntimeException {
    private final Diagnostic diagnostic;

    public BackendException(String code, String fieldPath, String message) {
        this(new Diagnostic(code, fieldPath, message));
    }

    public BackendException(
            String code,
            String fieldPath,
            String message,
            String backendId,
            String targetId,
            String profileVersion,
            String loader) {
        this(new Diagnostic(code, fieldPath, message, backendId, targetId, profileVersion, loader));
    }

    public BackendException(Diagnostic diagnostic) {
        super(diagnostic.message());
        this.diagnostic = diagnostic;
    }

    public Diagnostic diagnostic() {
        return diagnostic;
    }

    public record Diagnostic(
            String code,
            String fieldPath,
            String message,
            String backendId,
            String targetId,
            String profileVersion,
            String loader) {
        public Diagnostic(String code, String fieldPath, String message) {
            this(code, fieldPath, message, null, null, null, null);
        }

        public Diagnostic {
            code = BackendErrorCode.fromValue(code).value();
            if (fieldPath == null || fieldPath.isBlank() || message == null || message.isBlank()) {
                throw new IllegalArgumentException("诊断字段不能为空");
            }
            validateOptionalContext(backendId, "backendId");
            validateOptionalContext(targetId, "targetId");
            validateOptionalContext(profileVersion, "profileVersion");
            validateOptionalContext(loader, "loader");
        }

        private static void validateOptionalContext(String value, String field) {
            if (value != null && value.isBlank()) {
                throw new IllegalArgumentException(field + " 不能为空字符串");
            }
        }
    }
}
