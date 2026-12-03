package cn.allinmc.loom.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** v1 映射锁的不可变值模型，集合按规范规则保存。 */
public record MappingLock(Database database, List<Target> targets) {
    public MappingLock {
        database = Objects.requireNonNull(database, "database");
        Objects.requireNonNull(targets, "targets");
        List<Target> copy = new ArrayList<>(targets.size());
        for (Target target : targets) {
            copy.add(Objects.requireNonNull(target, "targets element"));
        }
        copy.sort(Comparator.comparing(Target::minecraftVersion)
                .thenComparing(Target::loader)
                .thenComparing(Target::recordId));
        targets = List.copyOf(copy);
    }

    public record Database(int schema, String snapshotId, String contentSha256) {
        public Database {
            snapshotId = required(snapshotId, "snapshotId");
            contentSha256 = required(contentSha256, "contentSha256");
        }
    }

    public record Target(
            String recordId,
            String minecraftVersion,
            String loader,
            String loaderVersion,
            String backend,
            String toolchainProfile,
            String status,
            Mapping mapping) {
        public Target {
            recordId = required(recordId, "recordId");
            minecraftVersion = required(minecraftVersion, "minecraftVersion");
            loader = required(loader, "loader");
            toolchainProfile = required(toolchainProfile, "toolchainProfile");
            status = required(status, "status");
            mapping = Objects.requireNonNull(mapping, "mapping");
        }
    }

    public record Mapping(
            MappingSelection selection,
            String sourceUri,
            Proof provenance,
            List<String> capabilities,
            List<MappingTransformationStep> transformationPath) {
        public Mapping {
            selection = Objects.requireNonNull(selection, "selection");
            sourceUri = required(sourceUri, "sourceUri");
            provenance = Objects.requireNonNull(provenance, "provenance");
            capabilities = sortedStrings(capabilities, "capabilities");
            transformationPath = copyList(transformationPath, "transformationPath");
        }
    }

    public record Proof(
            String sourceName,
            String sourceUri,
            String upstreamRevision,
            String contentSha256,
            String parserVersion,
            int schemaVersion,
            List<String> evidence) {
        public Proof {
            sourceName = required(sourceName, "sourceName");
            sourceUri = required(sourceUri, "sourceUri");
            upstreamRevision = required(upstreamRevision, "upstreamRevision");
            contentSha256 = required(contentSha256, "contentSha256");
            parserVersion = required(parserVersion, "parserVersion");
            evidence = sortedStrings(evidence, "evidence");
        }
    }

    private static List<String> sortedStrings(List<String> values, String fieldPath) {
        Objects.requireNonNull(values, fieldPath);
        List<String> copy = new ArrayList<>(values.size());
        for (String value : values) {
            copy.add(required(value, fieldPath));
        }
        copy.sort(String::compareTo);
        return List.copyOf(copy);
    }

    private static <T> List<T> copyList(List<T> values, String fieldPath) {
        Objects.requireNonNull(values, fieldPath);
        List<T> copy = new ArrayList<>(values.size());
        for (T value : values) {
            copy.add(Objects.requireNonNull(value, fieldPath + " element"));
        }
        return List.copyOf(copy);
    }

    private static String required(String value, String fieldPath) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldPath + " 不能为空");
        }
        return value;
    }
}
