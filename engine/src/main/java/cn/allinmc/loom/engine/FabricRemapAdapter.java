package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.FabricRemapRequest;
import cn.allinmc.loom.model.FabricRemapResult;

/** Fabric 重映射工具的结构化适配边界。 */
public interface FabricRemapAdapter {
    FabricRemapResult remap(FabricRemapRequest request);
}
