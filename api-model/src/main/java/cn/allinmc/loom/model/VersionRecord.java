package cn.allinmc.loom.model;

import java.util.List;
import java.util.Objects;

/** 版本数据库中的不可变目标记录。 */
public record VersionRecord(
        int schema,
        String id,
        String minecraft,
        LoaderId loader,
        String loaderVersion,
        String toolchainProfile,
        JavaRoleRequirements java,
        String mappingPolicy,
        String backend,
        DatabaseStatus status,
        List<String> evidence,
        List<ProvenanceRecord> provenance) {
    public VersionRecord {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(minecraft, "minecraft");
        Objects.requireNonNull(loader, "loader");
        Objects.requireNonNull(toolchainProfile, "toolchainProfile");
        Objects.requireNonNull(java, "java");
        Objects.requireNonNull(mappingPolicy, "mappingPolicy");
        Objects.requireNonNull(status, "status");
        evidence = List.copyOf(evidence);
        provenance = List.copyOf(provenance);
    }
}
