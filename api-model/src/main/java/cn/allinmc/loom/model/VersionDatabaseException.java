package cn.allinmc.loom.model;

/** 版本数据库输入或校验失败时抛出的稳定异常。 */
public final class VersionDatabaseException extends RuntimeException {
    private final VersionDatabaseErrorCode errorCode;
    private final String fieldPath;
    private final String keyword;

    public VersionDatabaseException(
            VersionDatabaseErrorCode errorCode, String fieldPath, String message) {
        this(errorCode, fieldPath, null, message);
    }

    public VersionDatabaseException(
            VersionDatabaseErrorCode errorCode, String fieldPath, String keyword, String message) {
        super("[" + errorCode.value() + "] " + fieldPath
                + (keyword == null ? "" : "（关键字 " + keyword + "）") + "：" + message);
        this.errorCode = errorCode;
        this.fieldPath = fieldPath;
        this.keyword = keyword;
    }

    public VersionDatabaseErrorCode errorCode() {
        return errorCode;
    }

    public String fieldPath() {
        return fieldPath;
    }

    public String keyword() {
        return keyword;
    }
}
