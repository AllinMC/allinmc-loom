package cn.allinmc.loom.engine;

import java.nio.file.Path;
import java.util.Objects;

/** 描述一次只消费已验证 package 候选的 Fabric 发布请求。 */
public record FabricPublicationRequest(
        Path storageRoot,
        String invocationId,
        String targetToken,
        FabricPackageResult packageResult,
        String targetIdentity,
        String inputKey,
        String planSha256,
        String compileIdentity,
        String remapIdentity,
        String mappingIdentity,
        String overlayIdentity,
        String toolchainIdentity,
        String provenanceIdentity,
        ArtifactPublicationRequest.Mode publicationMode,
        ArtifactPublicationRequest.Limits limits) {

    public FabricPublicationRequest {
        if (storageRoot == null) {
            throw new FabricPublicationException(
                    FabricPublicationException.REQUEST_CODE, "storageRoot", "存储根路径不能为空");
        }
        FabricPublicationSummary.requireToken(invocationId, "invocationId");
        FabricPublicationSummary.requireToken(targetToken, "targetToken");
        if (packageResult == null) {
            throw new FabricPublicationException(
                    FabricPublicationException.REQUEST_CODE, "packageResult", "package 结果不能为空");
        }
        FabricPublicationSummary.requireToken(targetIdentity, "targetIdentity");
        if (!targetToken.equals(targetIdentity)) {
            throw new FabricPublicationException(FabricPublicationException.REQUEST_CODE,
                    "targetIdentity", "目标身份必须与请求目标一致");
        }
        FabricPublicationSummary.requireDigest(inputKey, "inputKey");
        FabricPublicationSummary.requireDigest(planSha256, "planSha256");
        FabricPublicationSummary.requireStableText(compileIdentity, "compileIdentity");
        FabricPublicationSummary.requireStableText(remapIdentity, "remapIdentity");
        FabricPublicationSummary.requireStableText(mappingIdentity, "mappingIdentity");
        FabricPublicationSummary.requireStableText(overlayIdentity, "overlayIdentity");
        FabricPublicationSummary.requireStableText(toolchainIdentity, "toolchainIdentity");
        FabricPublicationSummary.requireStableText(provenanceIdentity, "provenanceIdentity");
        Objects.requireNonNull(publicationMode, "publicationMode");
        Objects.requireNonNull(limits, "limits");
    }
}
