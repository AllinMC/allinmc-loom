package cn.allinmc.loom.engine;

/** 尚未选定并通过门禁的真实 Fabric 重映射工具诊断。 */
public final class FabricRemapUnavailableException extends FabricRemapException {
    private static final long serialVersionUID = 1L;

    public static final String CODE = "AICL-FABRIC-REMAP-UNAVAILABLE";

    public FabricRemapUnavailableException(String diagnostic) {
        super(CODE, diagnostic);
    }
}
