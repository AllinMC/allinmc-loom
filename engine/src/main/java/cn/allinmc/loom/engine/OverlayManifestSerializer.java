package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.overlay.OverlayManifestJson;
import cn.allinmc.loom.model.OverlayManifest;
import java.io.IOException;
import java.nio.file.Path;

/** 生成不含机器路径和随机工作区 ID 的稳定 manifest JSON。 */
public final class OverlayManifestSerializer {
    private OverlayManifestSerializer() {
        // 仅提供无状态序列化方法。
    }

    public static byte[] canonicalBytes(OverlayManifest manifest) {
        return OverlayManifestJson.canonicalBytes(manifest);
    }

    public static void write(Path output, OverlayManifest manifest) throws IOException {
        OverlayManifestJson.write(output, manifest);
    }
}
