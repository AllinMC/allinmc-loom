package cn.allinmc.loom.model;

/** 结构化 Fabric 重映射结果，不执行实际重映射。 */
public record FabricRemapResult(
        FabricRemapRequest request,
        ToolIdentity toolIdentity,
        FabricOutputDigest output,
        String verificationStage) {
    public FabricRemapResult {
        if (request == null) {
            throw new IllegalArgumentException("request 不能为空");
        }
        if (toolIdentity == null) {
            throw new IllegalArgumentException("toolIdentity 不能为空");
        }
        if (output == null) {
            throw new IllegalArgumentException("output 不能为空");
        }
        verificationStage = FabricModelSupport.required(verificationStage, "verificationStage");
    }

    public FabricRemapResult(FabricRemapRequest request, ToolIdentity toolIdentity, FabricOutputDigest output) {
        this(request, toolIdentity, output, "VERIFIED");
    }

    public CanonicalIdentity canonicalIdentity() {
        return CanonicalIdentity.of("request=" + request.canonicalIdentity().sha256() + ";tool="
                + toolIdentity.canonicalProjection() + ";output=" + output.canonicalProjection() + ";stage="
                + verificationStage);
    }
}
