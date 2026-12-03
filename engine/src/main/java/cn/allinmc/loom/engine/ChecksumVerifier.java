package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.database.DatabaseFileDigest;
import cn.allinmc.loom.engine.internal.digest.Sha256;
import java.nio.file.Path;

/** 计算 SHA-256，并保留本地数据库旁车摘要校验入口。 */
public final class ChecksumVerifier {
    private ChecksumVerifier() {
    }

    public static String sha256(byte[] bytes) {
        return Sha256.hex(bytes);
    }

    public static void verify(Path input, Path digestFile, byte[] content) {
        DatabaseFileDigest.verify(input, digestFile, content);
    }
}
