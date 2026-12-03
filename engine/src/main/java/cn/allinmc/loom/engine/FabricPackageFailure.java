package cn.allinmc.loom.engine;

/** package 契约支持的可注入失败类型。 */
public enum FabricPackageFailure {
    DUPLICATE_ENTRY,
    INVALID_ENTRY,
    SYMBOLIC_LINK,
    WRITE_FAILURE,
    VERIFY_FAILURE
}
