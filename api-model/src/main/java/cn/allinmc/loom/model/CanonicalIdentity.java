package cn.allinmc.loom.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/** 稳定的规范文本及其 SHA-256 身份。 */
public record CanonicalIdentity(String canonicalText, String sha256) {
    public CanonicalIdentity {
        canonicalText = Objects.requireNonNull(canonicalText, "canonicalText");
        sha256 = FabricModelSupport.hexDigest(sha256, "sha256");
        String calculated = digest(canonicalText);
        if (!calculated.equals(sha256)) {
            throw new IllegalArgumentException("sha256 与规范文本不匹配");
        }
    }

    public static CanonicalIdentity of(String canonicalText) {
        Objects.requireNonNull(canonicalText, "canonicalText");
        return new CanonicalIdentity(canonicalText, digest(canonicalText));
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JVM 必须提供 SHA-256", exception);
        }
    }
}
