package cn.allinmc.loom.engine.internal.digest;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** 不包含领域校验和文件读取的 SHA-256 原语。 */
public final class Sha256 {
    private static final Pattern LOWER_HEX = Pattern.compile("[0-9a-f]{64}");

    private Sha256() {
    }

    public static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行时不支持 SHA-256", exception);
        }
    }

    public static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(newDigest().digest(bytes));
    }

    public static boolean isLowerHex(String digest) {
        return digest != null && LOWER_HEX.matcher(digest).matches();
    }
}
