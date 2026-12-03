package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/** Planner 调用方提供的四种 Java 角色可用版本。 */
public record JavaAvailability(
        int hostJava,
        Set<Integer> compilerJavas,
        Set<Integer> runtimeJavas,
        Set<Integer> workerJavas) {
    public JavaAvailability {
        if (hostJava < 1) {
            throw new IllegalArgumentException("hostJava 必须是正整数");
        }
        compilerJavas = immutableSorted(compilerJavas, "compilerJavas");
        runtimeJavas = immutableSorted(runtimeJavas, "runtimeJavas");
        workerJavas = immutableSorted(workerJavas, "workerJavas");
    }

    private static Set<Integer> immutableSorted(Set<Integer> values, String fieldPath) {
        if (values == null || values.stream().anyMatch(value -> value == null || value < 1)) {
            throw new IllegalArgumentException(fieldPath + " 必须只包含正整数");
        }
        return Collections.unmodifiableSet(new TreeSet<>(values));
    }
}
