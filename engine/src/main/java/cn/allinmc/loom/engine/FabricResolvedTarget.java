package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.FabricMetaMetadata;
import cn.allinmc.loom.model.FabricTarget;
import cn.allinmc.loom.model.MappingProviderBinding;
import cn.allinmc.loom.model.OfficialMetadata;
import cn.allinmc.loom.model.RemapDecision;
import cn.allinmc.loom.model.ToolchainDescriptor;

/** Fabric 目标通过 fixture 校验后的内部纯值结果。 */
record FabricResolvedTarget(
        FabricTarget target,
        OfficialMetadata official,
        FabricMetaMetadata fabricMeta,
        ToolchainDescriptor toolchain,
        MappingProviderBinding mapping,
        RemapDecision remapDecision) {
}
