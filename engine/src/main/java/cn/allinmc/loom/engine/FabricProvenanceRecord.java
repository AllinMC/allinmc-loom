package cn.allinmc.loom.engine;

import java.net.URI;
import java.util.Objects;

/** Fabric 执行期来源与摘要记录。 */
public record FabricProvenanceRecord(
        URI sourceUri,
        String declaredDigest,
        String actualDigest,
        String verificationStage,
        String parserVersion) {
    public FabricProvenanceRecord {
        sourceUri = Objects.requireNonNull(sourceUri, "sourceUri");
        declaredDigest = required(declaredDigest, "declaredDigest");
        actualDigest = required(actualDigest, "actualDigest");
        verificationStage = required(verificationStage, "verificationStage");
        parserVersion = required(parserVersion, "parserVersion");
    }

    public String toDiagnostic() {
        return "sourceUri=" + sourceUri.getScheme() + "://" + sourceUri.getHost()
                + ", declaredDigest=" + declaredDigest
                + ", actualDigest=" + actualDigest
                + ", verificationStage=" + verificationStage
                + ", parserVersion=" + parserVersion;
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
