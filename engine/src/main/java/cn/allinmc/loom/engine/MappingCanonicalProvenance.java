package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.diagnostics.DiagnosticPaths;
import cn.allinmc.loom.model.ProvenanceRecord;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 为映射规范字节投影不含机器路径的来源证明。 */
final class MappingCanonicalProvenance {
    private MappingCanonicalProvenance() {
        // 仅提供无状态的规范化方法。
    }

    static Map<String, Object> fields(ProvenanceRecord provenance) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sourceName", provenance.sourceName());
        result.put("sourceUri", provenance.sourceUri());
        result.put("upstreamRevision", provenance.upstreamRevision());
        result.put("contentSha256", provenance.contentSha256().toLowerCase(java.util.Locale.ROOT));
        result.put("parserVersion", provenance.parserVersion());
        result.put("schemaVersion", provenance.schemaVersion());
        result.put("evidence", evidence(provenance));
        return result;
    }

    private static List<String> evidence(ProvenanceRecord provenance) {
        return provenance.evidence().stream()
                .filter(MappingCanonicalProvenance::portableEvidence)
                .sorted()
                .toList();
    }

    private static boolean portableEvidence(String value) {
        return !DiagnosticPaths.containsMappingEvidencePath(value);
    }
}
