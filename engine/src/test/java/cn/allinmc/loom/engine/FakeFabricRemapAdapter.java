package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.FabricOutputDigest;
import cn.allinmc.loom.model.FabricRemapRequest;
import cn.allinmc.loom.model.FabricRemapResult;
import cn.allinmc.loom.model.ToolIdentity;
import java.util.Objects;

/** 仅用于契约测试的结构化 remap 适配器，不执行真实字节码转换。 */
final class FakeFabricRemapAdapter implements FabricRemapAdapter {
    private final ToolIdentity toolIdentity;
    private final String outputDigest;
    private final String outputNamespace;

    FakeFabricRemapAdapter(String toolId, String toolVersion, String outputDigest, String outputNamespace) {
        this.toolIdentity = new ToolIdentity(toolId, toolVersion);
        this.outputDigest = Objects.requireNonNull(outputDigest, "outputDigest");
        this.outputNamespace = Objects.requireNonNull(outputNamespace, "outputNamespace");
    }

    @Override
    public FabricRemapResult remap(FabricRemapRequest request) {
        Objects.requireNonNull(request, "request");
        FabricRemapEngine.decide(request);
        if (request.decision() != cn.allinmc.loom.model.RemapDecision.REQUIRED) {
            throw new FabricRemapException(
                    "AICL-FABRIC-REMAP-DECISION-CONFLICT", "fake adapter 仅接受 REQUIRED remap 请求");
        }
        return new FabricRemapResult(
                request, toolIdentity, new FabricOutputDigest(outputNamespace, outputDigest, 0L));
    }
}
