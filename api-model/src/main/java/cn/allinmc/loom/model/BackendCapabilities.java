package cn.allinmc.loom.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** 后端能力的稳定只读视图。 */
public record BackendCapabilities(List<String> names) {
    private static final Set<String> KNOWN_NAMES = Set.of(
            "CLIENT_RUN",
            "DATA_GENERATION",
            "JAR_IN_JAR",
            "METADATA_VALIDATION",
            "MIXIN_AP",
            "REMAP",
            "SERVER_RUN",
            "SOURCE_NAMESPACE");

    public BackendCapabilities(Set<String> names) {
        this(sortedNames(names));
    }

    public BackendCapabilities {
        names = normalize(names);
    }

    private static List<String> sortedNames(Set<String> values) {
        if (values == null) {
            throw new IllegalArgumentException("capabilities 不能为空");
        }
        return normalize(new ArrayList<>(values));
    }

    private static List<String> normalize(List<String> values) {
        if (values == null) {
            throw new IllegalArgumentException("capabilities 不能为空");
        }
        Set<String> unique = new HashSet<>();
        TreeSet<String> sorted = new TreeSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("capabilities 必须只包含非空名称");
            }
            if (!KNOWN_NAMES.contains(value)) {
                throw new IllegalArgumentException("未知后端能力");
            }
            if (!unique.add(value)) {
                throw new IllegalArgumentException("capabilities 不得包含重复名称");
            }
            sorted.add(value);
        }
        return List.copyOf(sorted);
    }

    public boolean contains(String name) {
        return names.contains(name);
    }

    public Set<String> asSet() {
        return Collections.unmodifiableSet(new TreeSet<>(names));
    }
}
