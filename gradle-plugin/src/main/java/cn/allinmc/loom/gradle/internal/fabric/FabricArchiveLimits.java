package cn.allinmc.loom.gradle.internal.fabric;

/** 正式 Fabric 重映射、校验及发布共用的归档限额。 */
public final class FabricArchiveLimits {
    public static final int MAX_JAR_BYTES = 64 * 1024 * 1024;
    public static final int MAX_ENTRIES = 4096;
    public static final int MAX_ENTRY_BYTES = 16 * 1024 * 1024;
    public static final int MAX_FACT_BYTES = 4096;

    private FabricArchiveLimits() {
    }
}
