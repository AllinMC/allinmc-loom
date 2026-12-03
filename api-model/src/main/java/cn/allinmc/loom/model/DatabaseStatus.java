package cn.allinmc.loom.model;

/** 版本数据库允许的目标状态。 */
public enum DatabaseStatus {
    EXPERIMENTAL("experimental"),
    PREVIEW("preview"),
    STABLE("stable"),
    DEPRECATED("deprecated"),
    UNSUPPORTED("unsupported"),
    UNVERIFIED("unverified");

    private final String value;

    DatabaseStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
