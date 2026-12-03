package cn.allinmc.loom.model;

/** 后端执行步骤的封闭类型。 */
public enum BackendStepType {
    RESOLVE_METADATA,
    PREPARE_GAME_ARTIFACT,
    RESOLVE_MAPPINGS,
    COMPILE,
    REMAP,
    PACKAGE,
    RUN_CLIENT,
    RUN_SERVER
}
