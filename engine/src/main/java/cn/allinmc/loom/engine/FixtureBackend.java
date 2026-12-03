package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.BackendCapabilities;
import cn.allinmc.loom.model.BackendStep;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.RemapDecision;
import cn.allinmc.loom.model.ToolchainDescriptor;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** 仅用于 SPI 行为测试的不可变后端。 */
public final class FixtureBackend {
    private final String backendId;
    private final String profileVersion;
    private final Set<String> targetIds;
    private final Set<LoaderId> loaders;
    private final BackendCapabilities capabilities;
    private final ToolchainDescriptor toolchain;
    private final List<BackendStep> steps;
    private final RemapDecision remapDecision;

    public FixtureBackend(
            String backendId,
            String profileVersion,
            Set<String> targetIds,
            Set<LoaderId> loaders,
            Set<String> capabilities,
            ToolchainDescriptor toolchain,
            List<BackendStep> steps,
            RemapDecision remapDecision) {
        this.backendId = required(backendId, "backendId");
        this.profileVersion = required(profileVersion, "profileVersion");
        this.targetIds = immutableStrings(targetIds, "targetIds");
        this.loaders = immutableLoaders(loaders);
        this.capabilities = new BackendCapabilities(capabilities);
        if (toolchain == null || remapDecision == null) {
            throw new IllegalArgumentException("toolchain 和 remapDecision 不能为空");
        }
        this.toolchain = toolchain;
        if (steps == null || steps.stream().anyMatch(step -> step == null)) {
            throw new IllegalArgumentException("steps 不能包含空值");
        }
        this.steps = List.copyOf(steps);
        this.remapDecision = remapDecision;
    }

    public static FixtureBackend withRawSteps(
            String backendId,
            String profileVersion,
            String targetId,
            List<BackendStep> steps,
            Set<String> capabilities,
            ToolchainDescriptor toolchain,
            RemapDecision remapDecision) {
        return new FixtureBackend(backendId, profileVersion, Set.of(targetId), Set.of(LoaderId.FABRIC), capabilities,
                toolchain, steps, remapDecision);
    }

    public String backendId() {
        return backendId;
    }

    public String profileVersion() {
        return profileVersion;
    }

    public Set<String> targetIds() {
        return targetIds;
    }

    public Set<LoaderId> loaders() {
        return loaders;
    }

    public BackendCapabilities capabilities() {
        return capabilities;
    }

    public ToolchainDescriptor toolchain() {
        return toolchain;
    }

    public List<BackendStep> steps() {
        return steps;
    }

    public RemapDecision remapDecision() {
        return remapDecision;
    }

    private static Set<String> immutableStrings(Set<String> values, String field) {
        if (values == null || values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException(field + " 必须只包含非空名称");
        }
        return Collections.unmodifiableSet(new TreeSet<>(values));
    }

    private static Set<LoaderId> immutableLoaders(Set<LoaderId> values) {
        if (values == null || values.stream().anyMatch(value -> value == null)) {
            throw new IllegalArgumentException("loaders 必须只包含有效 Loader");
        }
        TreeSet<LoaderId> sorted = new TreeSet<>(Comparator.comparing(LoaderId::value));
        sorted.addAll(values);
        return Collections.unmodifiableSet(sorted);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
