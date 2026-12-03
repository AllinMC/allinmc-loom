package cn.allinmc.loom.model;

/** 版本数据库加载和校验的稳定错误码。 */
public enum VersionDatabaseErrorCode {
    IO_FAILURE("AICL-VERSION-DATABASE-IO"),
    DIGEST_MISMATCH("AICL-VERSION-DATABASE-DIGEST-MISMATCH"),
    JSON_INVALID("AICL-VERSION-DATABASE-JSON-INVALID"),
    SCHEMA_INVALID("AICL-VERSION-DATABASE-SCHEMA-INVALID"),
    PROVENANCE_INVALID("AICL-VERSION-DATABASE-PROVENANCE-INVALID"),
    STATUS_INVALID("AICL-VERSION-DATABASE-STATUS-INVALID"),
    CONTENT_DIGEST_MISMATCH("AICL-VERSION-DATABASE-CONTENT-DIGEST-MISMATCH");

    private final String value;

    VersionDatabaseErrorCode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
