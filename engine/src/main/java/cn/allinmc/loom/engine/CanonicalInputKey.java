package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.identity.CanonicalKeyValue;

public final class CanonicalInputKey {
    private final CanonicalKeyValue value;

    CanonicalInputKey(int schemaVersion, String kind, byte[] canonicalBytes, String sha256) {
        this.value = new CanonicalKeyValue(schemaVersion, kind, canonicalBytes, sha256);
    }

    public int schemaVersion() {
        return value.schemaVersion();
    }

    public String kind() {
        return value.kind();
    }

    public byte[] canonicalBytes() {
        return value.canonicalBytes();
    }

    public String sha256() {
        return value.sha256();
    }
}
