package cn.allinmc.loom.model;

import java.util.List;
import java.util.Objects;

/** 外部或 fixture 数据的来源和验证信息。 */
public record ProvenanceRecord(
        String sourceName,
        String sourceUri,
        String generatedAt,
        String upstreamRevision,
        String contentSha256,
        String parserVersion,
        int schemaVersion,
        List<String> evidence) {
    public ProvenanceRecord {
        Objects.requireNonNull(sourceName, "sourceName");
        Objects.requireNonNull(sourceUri, "sourceUri");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Objects.requireNonNull(upstreamRevision, "upstreamRevision");
        Objects.requireNonNull(contentSha256, "contentSha256");
        Objects.requireNonNull(parserVersion, "parserVersion");
        evidence = List.copyOf(evidence);
    }
}
