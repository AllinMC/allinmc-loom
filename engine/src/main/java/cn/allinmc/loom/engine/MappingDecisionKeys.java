package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.path.PathSyntax;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.ProvenanceRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 共享候选身份的规范字段；比较原值只用于在等价候选中选取稳定表示。 */
final class MappingDecisionKeys {
    private static final ObjectWriter JSON = new ObjectMapper().writer();
    // 调用级工作区使用随机 UUID；即使嵌在逻辑名称中也不属于来源身份。
    private static final Pattern WORKSPACE_ID = Pattern.compile(
            "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Set<String> OFFICIAL_HTTPS_HOSTS = Set.of(
            "meta.fabricmc.net", "maven.fabricmc.net", "piston-meta.mojang.com", "piston-data.mojang.com");

    private MappingDecisionKeys() {
        // 仅提供无状态的规范化方法。
    }

    static String identity(MappingCandidate candidate) {
        return json(identityFields(candidate));
    }

    static String sourceIdentity(MappingCandidate candidate) {
        return json(List.of(candidate.sourceUri(), provenance(candidate.provenance())));
    }

    static Comparator<MappingCandidate> order() {
        return Comparator.comparing(MappingDecisionKeys::identity)
                .thenComparingInt(MappingCandidate::declaredPriority)
                .thenComparing(c -> c.selection().contentSha256())
                .thenComparing(c -> c.provenance().contentSha256())
                .thenComparing(c -> json(c.provenance().evidence()))
                .thenComparing(c -> c.provenance().generatedAt());
    }

    static boolean validSource(MappingCandidate candidate) {
        String provider = candidate.selection().providerId();
        String name = candidate.provenance().sourceName();
        return logicalId(provider) && logicalId(name)
                && validSourceUri(candidate.sourceUri(), provider, name)
                && candidate.sourceUri().equals(candidate.provenance().sourceUri());
    }

    static boolean validSourceUri(String value, String provider, String sourceName) {
        if (!logicalId(provider) || !logicalId(sourceName) || value == null || value.isBlank()) {
            return false;
        }
        if (value.equals("fixture://" + provider + "/" + sourceName)) {
            return true;
        }
        try {
            URI uri = new URI(value);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && uri.getUserInfo() == null
                    && uri.getPort() == -1
                    && uri.getQuery() == null
                    && uri.getFragment() == null
                    && OFFICIAL_HTTPS_HOSTS.contains(uri.getHost())
                    && uri.getRawPath() != null
                    && !uri.getRawPath().isBlank()
                    && !uri.getRawPath().contains("//");
        } catch (URISyntaxException | IllegalArgumentException exception) {
            return false;
        }
    }

    static boolean logicalId(String value) {
        if (PathSyntax.isEmptyOrDotSegment(value, 0, value.length())) {
            return false;
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (!PathSyntax.isAsciiAlphanumeric(character) && "._~-".indexOf(character) < 0) {
                return false;
            }
        }
        return !WORKSPACE_ID.matcher(value).find();
    }

    static Map<String, Object> identityFields(MappingCandidate candidate) {
        MappingSelection selection = candidate.selection();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("providerId", selection.providerId());
        result.put("mappingVersion", selection.mappingVersion());
        result.put("sourceNamespace", selection.sourceNamespace());
        result.put("targetNamespace", selection.targetNamespace());
        result.put("contentSha256", selection.contentSha256().toLowerCase(Locale.ROOT));
        result.put("sourceUri", candidate.sourceUri());
        result.put("provenance", provenance(candidate.provenance()));
        result.put("capabilities", candidate.capabilities().stream().sorted().toList());
        result.put("transformationPath", candidate.transformationPath().stream().map(MappingDecisionKeys::step).toList());
        return result;
    }

    private static Map<String, Object> provenance(ProvenanceRecord provenance) {
        return MappingCanonicalProvenance.fields(provenance);
    }

    static Map<String, Object> step(MappingTransformationStep step) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("stepId", step.stepId());
        result.put("fromNamespace", step.fromNamespace());
        result.put("toNamespace", step.toNamespace());
        result.put("toolId", step.toolId());
        result.put("toolVersion", step.toolVersion());
        return result;
    }

    static String json(Object fields) {
        try {
            return JSON.writeValueAsString(fields);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法序列化映射解析决策", exception);
        }
    }
}
