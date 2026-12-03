package cn.allinmc.loom.model;

/** 构建图允许的节点类型；枚举名同时用于节点身份和直接依赖规则。 */
public enum BuildNodeType {
    RESOLVE_DATABASE,
    RESOLVE_MAPPING,
    RESOLVE_SOURCE_OVERLAY,
    RESOLVE_MINECRAFT_ARTIFACTS,
    RESOLVE_LOADER_ARTIFACTS,
    PREPARE_DEVELOPMENT_CLASSPATH,
    COMPILE,
    PROCESS_RESOURCES,
    PROCESS_MIXINS,
    REMAP,
    PACKAGE,
    VERIFY
}
