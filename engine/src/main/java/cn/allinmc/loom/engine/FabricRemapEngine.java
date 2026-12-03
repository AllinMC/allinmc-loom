package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.FabricNamespaceFacts;
import cn.allinmc.loom.model.FabricOutputDigest;
import cn.allinmc.loom.model.FabricRemapRequest;
import cn.allinmc.loom.model.FabricRemapResult;
import cn.allinmc.loom.model.RemapDecision;
import java.util.Locale;
import java.util.Objects;

/** 由实际命名空间事实驱动的 Fabric 重映射契约。 */
public final class FabricRemapEngine {
    private static final String DECISION_CONFLICT_CODE = "AICL-FABRIC-REMAP-DECISION-CONFLICT";
    private static final String OUTPUT_DIGEST_CODE = "AICL-FABRIC-REMAP-OUTPUT-DIGEST";
    private static final String OUTPUT_NAMESPACE_CODE = "AICL-FABRIC-REMAP-OUTPUT-NAMESPACE";

    private FabricRemapEngine() {
        // 仅提供无状态的契约校验操作。
    }

    public static RemapDecisionResult decide(FabricRemapRequest request) {
        Objects.requireNonNull(request, "request");
        FabricNamespaceFacts facts = request.namespaceFacts();
        RemapDecision actual = facts.sameNamespace() ? RemapDecision.NOT_REQUIRED : RemapDecision.REQUIRED;
        if (request.decision() != actual) {
            throw new FabricRemapException(
                    DECISION_CONFLICT_CODE,
                    "remap decision 与实际命名空间事实冲突: declared=" + request.decision() + ", actual=" + actual);
        }
        return new RemapDecisionResult(actual, facts);
    }

    public static FabricRemapResult executeRequired(FabricRemapRequest request) {
        decide(request);
        if (request.decision() != RemapDecision.REQUIRED) {
            throw new FabricRemapException(
                    DECISION_CONFLICT_CODE, "只有 namespace facts 证明 REQUIRED 时才允许执行 remap");
        }
        throw new FabricRemapUnavailableException(
                "真实 Fabric remap 工具尚未选定或通过许可证/API/Worker 门禁");
    }

    public static FabricOutputDigest verifyOutput(
            String expectedDigest, String expectedNamespace, FabricOutputDigest actual) {
        String expected = requireDigest(expectedDigest, "expectedDigest");
        String namespace = requireNamespace(expectedNamespace, "expectedNamespace");
        if (actual == null || !expected.equalsIgnoreCase(actual.sha256())) {
            throw new FabricOutputVerificationException(
                    OUTPUT_DIGEST_CODE,
                    "重映射输出摘要不匹配: expected=" + expected + ", actual=" + value(actual == null ? null : actual.sha256()));
        }
        if (!namespace.equals(actual.namespace())) {
            throw new FabricOutputVerificationException(
                    OUTPUT_NAMESPACE_CODE,
                    "重映射输出命名空间不匹配: expected=" + namespace + ", actual=" + value(actual.namespace()));
        }
        return actual;
    }

    private static String requireDigest(String value, String field) {
        if (value == null || !value.matches("(?i)[0-9a-f]{64}")) {
            throw new FabricOutputVerificationException(
                    OUTPUT_DIGEST_CODE, field + " 必须是 64 位十六进制摘要");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static String requireNamespace(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new FabricOutputVerificationException(OUTPUT_NAMESPACE_CODE, field + " 不能为空");
        }
        return value;
    }

    private static String value(String value) {
        return value == null ? "<missing>" : value;
    }

    /** 决策及其证据的稳定纯值投影。 */
    public record RemapDecisionResult(RemapDecision decision, FabricNamespaceFacts namespaceFacts) {
        public RemapDecisionResult {
            Objects.requireNonNull(decision, "decision");
            Objects.requireNonNull(namespaceFacts, "namespaceFacts");
        }
    }
}
