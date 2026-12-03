package cn.allinmc.loom.engine;

import cn.allinmc.loom.api.LoomApi;

/** 纯引擎层的最小边界，暂不包含规划或后端实现。 */
public final class EngineBoundary {
    private EngineBoundary() {
        // 引擎边界只提供静态元数据。
    }

    public static String pluginId() {
        return LoomApi.PLUGIN_ID;
    }
}
