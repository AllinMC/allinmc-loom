package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.FabricCompileRequest;
import cn.allinmc.loom.model.FabricExecutionResult;
import cn.allinmc.loom.model.FabricOutputDigest;
import java.util.Locale;
import java.util.Objects;

/** Fabric 编译输入和输出的纯值契约边界，不启动真实编译器。 */
public final class FabricCompileEngine {
    public static final String INPUT_MISSING_CODE = "AICL-FABRIC-COMPILE-INPUT-MISSING";
    private static final String OUTPUT_DIGEST_CODE = "AICL-FABRIC-COMPILE-OUTPUT-DIGEST";

    private FabricCompileEngine() {
        // 仅提供无状态的契约校验操作。
    }

    public static void validate(FabricCompileRequest request) {
        if (request == null) {
            throw missing("request");
        }
        if (request.overlayManifestDigest() == null) {
            throw missing("overlayManifestDigest");
        }
        if (request.gameArtifact() == null) {
            throw missing("gameArtifact");
        }
        if (request.mappingFacts() == null) {
            throw missing("mappingFacts");
        }
        if (request.toolchain() == null || request.toolchain().compilerJava() == null) {
            throw missing("toolchain.compilerJava");
        }
        if (request.toolchain().workerJava() == null) {
            throw missing("toolchain.workerJava");
        }
        if (request.toolchain().runtimeJava() == null) {
            throw missing("toolchain.runtimeJava");
        }
        if (request.classpath() == null || request.classpath().isEmpty()) {
            throw missing("classpath");
        }
    }

    public static FabricOutputDigest verifyOutput(String expectedDigest, FabricOutputDigest actual) {
        String expected = requireDigest(expectedDigest);
        if (actual == null || !expected.equalsIgnoreCase(actual.sha256())) {
            throw new FabricOutputVerificationException(
                    OUTPUT_DIGEST_CODE,
                    "编译输出摘要不匹配: expected=" + expected + ", actual=" + value(actual == null ? null : actual.sha256()));
        }
        return actual;
    }

    public static FabricExecutionResult executeForTest(
            FabricCompileRequest request,
            cn.allinmc.loom.model.FabricRemapRequest remapRequest,
            FabricExecutionResult result) {
        validate(request);
        Objects.requireNonNull(remapRequest, "remapRequest");
        Objects.requireNonNull(result, "result");
        FabricRemapEngine.decide(remapRequest);
        if ("FAILED".equals(result.status())) {
            if (result.hasCommittedArtifact() || !result.partialOutputs().isEmpty()
                    || result.manifestStates().contains("COMMITTED")) {
                return FabricExecutionResult.failure(result.diagnostic());
            }
        }
        return result;
    }

    private static FabricCompileException missing(String fieldPath) {
        return new FabricCompileException(INPUT_MISSING_CODE, "缺失编译输入: " + fieldPath);
    }

    private static String requireDigest(String value) {
        if (value == null || !value.matches("(?i)[0-9a-f]{64}")) {
            throw new FabricOutputVerificationException(
                    OUTPUT_DIGEST_CODE, "expectedDigest 必须是 64 位十六进制摘要");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static String value(String value) {
        return value == null ? "<missing>" : value;
    }
}
