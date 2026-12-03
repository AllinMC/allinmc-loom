package cn.allinmc.loom.model;

import java.util.Arrays;
import java.util.Optional;

/** Phase 1 允许声明的 Loader 标识。 */
public enum LoaderId {
    FABRIC("fabric"),
    FORGE("forge"),
    NEOFORGE("neoforge");

    private final String value;

    LoaderId(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static Optional<LoaderId> tryParse(String value) {
        return Arrays.stream(values()).filter(loader -> loader.value.equals(value)).findFirst();
    }
}
