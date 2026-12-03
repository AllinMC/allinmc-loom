package cn.allinmc.loom.engine.internal.database;

import cn.allinmc.loom.engine.internal.digest.Sha256;
import cn.allinmc.loom.model.VersionDatabaseErrorCode;
import cn.allinmc.loom.model.VersionDatabaseException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 读取并验证本地数据库旁车摘要。 */
public final class DatabaseFileDigest {
    private DatabaseFileDigest() {
        // 仅提供无状态的数据库旁车摘要校验。
    }

    public static void verify(Path input, Path digestFile, byte[] content) {
        try {
            String expected = Files.readString(digestFile, StandardCharsets.UTF_8).trim().split("\\s+")[0];
            String actual = Sha256.hex(content);
            if (!actual.equalsIgnoreCase(expected)) {
                throw new VersionDatabaseException(
                        VersionDatabaseErrorCode.DIGEST_MISMATCH,
                        digestFile.toString(),
                        "摘要不匹配，期望 " + expected + "，实际 " + actual);
            }
        } catch (IOException | ArrayIndexOutOfBoundsException exception) {
            throw new VersionDatabaseException(
                    VersionDatabaseErrorCode.IO_FAILURE,
                    input.toString(),
                    "无法读取数据库摘要文件：" + exception.getMessage());
        }
    }
}
