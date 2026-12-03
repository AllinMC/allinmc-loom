package cn.allinmc.loom.model;

/** 版本数据库过滤的稳定跳过原因码。 */
public enum TargetSkipReasonCode {
    TARGET_NOT_FOUND("AICL-VERSION-TARGET-NOT-FOUND"),
    LOADER_MISMATCH("AICL-VERSION-LOADER-MISMATCH"),
    STATUS_NOT_ALLOWED("AICL-VERSION-STATUS-NOT-ALLOWED"),
    JAVA_REQUIREMENT_UNMET("AICL-VERSION-JAVA-REQUIREMENT-UNMET"),
    UNVERIFIED_TARGET("AICL-VERSION-UNVERIFIED");

    private final String value;

    TargetSkipReasonCode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
