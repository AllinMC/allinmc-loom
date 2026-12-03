package cn.allinmc.loom.model;

/** Phase 1 DSL 校验使用的稳定错误码。 */
public enum LoomErrorCode {
    MINECRAFT_VERSION_MISSING("AICL-MINECRAFT-VERSION-MISSING"),
    LOADER_ID_INVALID("AICL-LOADER-ID-INVALID"),
    TARGET_DUPLICATE("AICL-TARGET-DUPLICATE"),
    EXECUTION_CONCURRENCY_INVALID("AICL-EXECUTION-CONCURRENCY-INVALID");

    private final String value;

    LoomErrorCode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
