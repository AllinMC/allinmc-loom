package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.FabricMetaMetadata;
import cn.allinmc.loom.model.FabricTarget;
import cn.allinmc.loom.model.FabricTargetRequest;
import cn.allinmc.loom.model.MappingProviderBinding;
import cn.allinmc.loom.model.OfficialMetadata;
import cn.allinmc.loom.model.RemapDecision;
import cn.allinmc.loom.model.ToolchainDescriptor;
import java.util.Set;

/** 绑定官方/Fabric Meta fixture、工具链和映射身份的纯解析器。 */
public final class FabricTargetResolver {
    private static final String SUPPORTED_MINECRAFT = "1.21.11";
    private static final String SUPPORTED_LOADER = "0.20.1";
    private static final int REQUIRED_JAVA = 21;
    private static final Set<Class<?>> BOUNDARY_TYPES = Set.of(
            FabricTargetResolver.class, FabricTargetRequest.class, FabricMetadataLoader.class);

    public FabricResolvedTarget resolve(FabricTargetRequest request) {
        if (request == null) {
            throw invalid("/request", "Fabric 请求不能为空");
        }
        FabricTarget target = request.target();
        validateSupportedTarget(target);
        FabricMetadataLoader loader = new FabricMetadataLoader();
        OfficialMetadata official = loader.loadOfficial(target.minecraftVersion(), request.officialFixture());
        FabricMetaMetadata fabricMeta = loader.loadFabricMeta(target, request.fabricMetaFixture());
        validateJava(request.toolchain());
        MappingProviderBinding mapping = mapping(request);
        RemapDecision decision = "named".equals(mapping.targetNamespace())
                ? RemapDecision.NOT_REQUIRED : RemapDecision.REQUIRED;
        return new FabricResolvedTarget(target, official, fabricMeta, request.toolchain(), mapping, decision);
    }

    public static Set<Class<?>> boundaryTypes() {
        return Set.copyOf(BOUNDARY_TYPES);
    }

    public static void validateSupportedTarget(FabricTarget target) {
        if (target == null) {
            throw invalid("/target", "AICL-BACKEND-UNSUPPORTED Fabric 目标不能为空");
        }
        if (!SUPPORTED_MINECRAFT.equals(target.minecraftVersion())
                || !SUPPORTED_LOADER.equals(target.loaderVersion())) {
            throw invalid(
                    "/target",
                    "AICL-BACKEND-UNSUPPORTED 仅支持 Minecraft "
                            + SUPPORTED_MINECRAFT
                            + " + Fabric Loader "
                            + SUPPORTED_LOADER);
        }
    }

    private static MappingProviderBinding mapping(FabricTargetRequest request) {
        if (request.mappingCase() != null) {
            throw invalid("/mapping", "AICL-MAPPING " + request.mappingCase() + " 映射输入不可验证");
        }
        MappingProviderBinding binding = request.mapping();
        if (binding == null) {
            return MappingProviderBinding.intermediary(request.target().minecraftVersion(), "sha256:fixture-intermediary");
        }
        if (!binding.providerId().startsWith("fabric-")) {
            throw invalid("/mapping/providerId", "AICL-MAPPING provider 不属于 Fabric");
        }
        if (!binding.mappingVersion().equals(request.target().minecraftVersion())) {
            throw invalid("/mapping/mappingVersion", "AICL-MAPPING 映射版本与目标不匹配");
        }
        if (!binding.checksum().startsWith("sha256:") || binding.checksum().length() <= "sha256:".length()) {
            throw invalid("/mapping/checksum", "AICL-MAPPING 映射摘要不可验证");
        }
        if (!Set.of("intermediary", "named").contains(binding.targetNamespace())) {
            throw invalid("/mapping/targetNamespace", "AICL-MAPPING 目标命名空间不受支持");
        }
        return binding;
    }

    private static void validateJava(ToolchainDescriptor toolchain) {
        if (toolchain.hostJava() == null || toolchain.compilerJava() == null
                || toolchain.workerJava() == null || toolchain.runtimeJava() == null
                || missing(toolchain.hostId()) || missing(toolchain.compilerId())
                || missing(toolchain.workerId()) || missing(toolchain.runtimeId())
                || toolchain.compilerJava() < REQUIRED_JAVA
                || toolchain.workerJava() < REQUIRED_JAVA
                || toolchain.runtimeJava() < REQUIRED_JAVA) {
            throw new IllegalStateException("AICL-BACKEND-TOOLCHAIN-MISSING "
                    + "Fabric 目标需要 Java 21；toolchain=" + toolchain.canonicalProjection());
        }
    }

    private static boolean missing(String value) {
        return value == null || value.isBlank();
    }

    private static IllegalArgumentException invalid(String path, String message) {
        return new IllegalArgumentException(message + " fieldPath=" + path);
    }
}
