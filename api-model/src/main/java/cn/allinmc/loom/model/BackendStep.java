package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.Objects;
import java.util.TreeSet;

/** 不携带 Gradle 或文件句柄的后端步骤值对象。 */
public final class BackendStep {
    private final String id;
    private final BackendStepType type;
    private final String typeName;
    private final String inputIdentity;
    private final String outputIdentity;
    private final List<String> prerequisiteIds;
    private final Set<String> requiredCapabilities;
    private final boolean publishesArtifact;

    public BackendStep(
            String id,
            BackendStepType type,
            String inputIdentity,
            String outputIdentity,
            List<String> prerequisiteIds,
            Set<String> requiredCapabilities,
            boolean publishesArtifact) {
        this(id, type, type == null ? null : type.name(), inputIdentity, outputIdentity, prerequisiteIds,
                requiredCapabilities, publishesArtifact);
    }

    public BackendStep(
            String id,
            String typeName,
            String inputIdentity,
            String outputIdentity,
            List<String> prerequisiteIds,
            Set<String> requiredCapabilities,
            boolean publishesArtifact) {
        this(id, parseType(typeName), typeName, inputIdentity, outputIdentity, prerequisiteIds, requiredCapabilities,
                publishesArtifact);
    }

    private BackendStep(
            String id,
            BackendStepType type,
            String typeName,
            String inputIdentity,
            String outputIdentity,
            List<String> prerequisiteIds,
            Set<String> requiredCapabilities,
            boolean publishesArtifact) {
        this.id = required(id, "id");
        this.type = type;
        this.typeName = required(typeName, "type");
        this.inputIdentity = required(inputIdentity, "inputIdentity");
        this.outputIdentity = required(outputIdentity, "outputIdentity");
        this.prerequisiteIds = immutablePrerequisites(prerequisiteIds);
        this.requiredCapabilities = immutableCapabilities(requiredCapabilities);
        this.publishesArtifact = publishesArtifact;
    }

    public String id() {
        return id;
    }

    public BackendStepType type() {
        return type;
    }

    public String typeName() {
        return typeName;
    }

    public String inputIdentity() {
        return inputIdentity;
    }

    public String outputIdentity() {
        return outputIdentity;
    }

    public List<String> prerequisiteIds() {
        return prerequisiteIds;
    }

    public Set<String> requiredCapabilities() {
        return requiredCapabilities;
    }

    public boolean publishesArtifact() {
        return publishesArtifact;
    }

    public String canonicalProjection() {
        return "id=" + id + ",type=" + typeName + ",input=" + inputIdentity + ",output=" + outputIdentity
                + ",prerequisites=" + prerequisiteIds + ",capabilities=" + requiredCapabilities
                + ",publishesArtifact=" + publishesArtifact;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof BackendStep that)) {
            return false;
        }
        return publishesArtifact == that.publishesArtifact
                && Objects.equals(id, that.id)
                && Objects.equals(typeName, that.typeName)
                && Objects.equals(inputIdentity, that.inputIdentity)
                && Objects.equals(outputIdentity, that.outputIdentity)
                && Objects.equals(prerequisiteIds, that.prerequisiteIds)
                && Objects.equals(requiredCapabilities, that.requiredCapabilities);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, typeName, inputIdentity, outputIdentity, prerequisiteIds, requiredCapabilities,
                publishesArtifact);
    }

    private static BackendStepType parseType(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return BackendStepType.valueOf(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static List<String> immutablePrerequisites(List<String> values) {
        if (values == null || values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("prerequisiteIds 必须只包含非空名称");
        }
        return List.copyOf(values);
    }

    private static Set<String> immutableCapabilities(Set<String> values) {
        if (values == null || values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("requiredCapabilities 必须只包含非空名称");
        }
        return Collections.unmodifiableSet(new TreeSet<>(values));
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
