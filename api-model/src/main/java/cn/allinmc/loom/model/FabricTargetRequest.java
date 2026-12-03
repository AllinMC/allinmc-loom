package cn.allinmc.loom.model;

import java.io.InputStream;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/** Fabric fixture 解析请求，保留调用方提供的输入流边界。 */
public record FabricTargetRequest(
        FabricTarget target,
        InputStream officialFixture,
        InputStream fabricMetaFixture,
        ToolchainDescriptor toolchain,
        MappingProviderBinding mapping,
        Set<String> requestedCapabilities,
        String mappingCase) {
    public FabricTargetRequest(
            FabricTarget target,
            InputStream officialFixture,
            InputStream fabricMetaFixture,
            ToolchainDescriptor toolchain) {
        this(target, officialFixture, fabricMetaFixture, toolchain, null, Set.of(), null);
    }

    public FabricTargetRequest {
        if (target == null || officialFixture == null || fabricMetaFixture == null || toolchain == null) {
            throw new IllegalArgumentException("Fabric 请求的目标、fixture 和工具链不能为空");
        }
        requestedCapabilities = immutableCapabilities(requestedCapabilities);
        if (mappingCase != null && mappingCase.isBlank()) {
            throw new IllegalArgumentException("mappingCase 不能为空字符串");
        }
    }

    public static FabricTargetRequest withMapping(
            FabricTarget target,
            InputStream officialFixture,
            InputStream fabricMetaFixture,
            ToolchainDescriptor toolchain,
            MappingProviderBinding mapping) {
        return new FabricTargetRequest(target, officialFixture, fabricMetaFixture, toolchain, mapping, Set.of(), null);
    }

    public static FabricTargetRequest invalidMappingCase(
            FabricTarget target,
            String mappingCase,
            InputStream officialFixture,
            InputStream fabricMetaFixture) {
        return new FabricTargetRequest(target, officialFixture, fabricMetaFixture,
                new ToolchainDescriptor(17, 21, 21, 21,
                        "gradle-host-17", "compiler-21", "worker-21", "runtime-21"),
                null, Set.of(), mappingCase);
    }

    public static FabricTargetRequest forSmoke(
            FabricTarget target, Set<String> capabilities, ToolchainDescriptor toolchain) {
        return new FabricTargetRequest(target, InputStream.nullInputStream(), InputStream.nullInputStream(), toolchain,
                null, capabilities, null);
    }

    public MappingProviderBinding mappingProviderBinding() {
        return mapping;
    }

    private static Set<String> immutableCapabilities(Set<String> values) {
        if (values == null || values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("requestedCapabilities 必须只包含非空名称");
        }
        return Collections.unmodifiableSet(new TreeSet<>(values));
    }
}
