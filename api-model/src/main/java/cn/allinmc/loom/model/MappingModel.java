package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** 映射声明的最小不可变模型。 */
public record MappingModel(String policy, Map<String, String> options) {
    public MappingModel {
        Objects.requireNonNull(policy, "policy");
        options = Collections.unmodifiableMap(new TreeMap<>(options));
    }
}
