package cn.allinmc.loom.engine.internal.identity;

import cn.allinmc.loom.engine.InputKeyException;
import java.util.regex.Pattern;

/** 持有已验证的规范输入键字段，字节只通过防御性副本进出。 */
public final class CanonicalKeyValue {
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private final int schemaVersion;
    private final String kind;
    private final byte[] canonicalBytes;
    private final String sha256;

    public CanonicalKeyValue(int schemaVersion, String kind, byte[] canonicalBytes, String sha256) {
        if (schemaVersion <= 0) {
            throw new InputKeyException("schemaVersion", "必须是正整数");
        }
        if (kind == null || kind.isBlank()) {
            throw new InputKeyException("kind", "不能为空");
        }
        if (canonicalBytes == null || canonicalBytes.length == 0) {
            throw new InputKeyException("canonicalBytes", "不能为空");
        }
        if (sha256 == null || !SHA256.matcher(sha256).matches()) {
            throw new InputKeyException("sha256", "必须是 64 位小写 SHA-256");
        }
        this.schemaVersion = schemaVersion;
        this.kind = kind;
        this.canonicalBytes = canonicalBytes.clone();
        this.sha256 = sha256;
    }

    public int schemaVersion() {
        return schemaVersion;
    }

    public String kind() {
        return kind;
    }

    public byte[] canonicalBytes() {
        return canonicalBytes.clone();
    }

    public String sha256() {
        return sha256;
    }
}
