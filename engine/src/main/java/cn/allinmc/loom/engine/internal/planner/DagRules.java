package cn.allinmc.loom.engine.internal.planner;

import cn.allinmc.loom.engine.internal.digest.Sha256;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildNodeType;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Set;

/** 生成和校验共用的节点地址、边标识及直接前置规则。 */
public final class DagRules {
    public static final Set<BuildNodeType> BASE_TYPES = Set.of(BuildNodeType.RESOLVE_DATABASE,
            BuildNodeType.RESOLVE_MAPPING, BuildNodeType.RESOLVE_SOURCE_OVERLAY);

    private DagRules() {
    }

    public static String nodeId(BuildNode.Target target, BuildNodeType type) {
        var mapping = target.mappingIdentity();
        MessageDigest digest = Sha256.newDigest();
        digest.update("AICL-DAG-v1".getBytes(StandardCharsets.US_ASCII));
        for (String field : new String[] {target.recordId(), target.minecraftVersion(), target.loaderId().value(),
                target.loaderVersion(), target.backendId(), target.backendProfileVersion(), mapping.providerId(),
                mapping.mappingVersion(), mapping.sourceNamespace(), mapping.targetNamespace(), mapping.contentSha256(),
                type.name()}) {
            updateField(digest, field);
        }
        return "v1:" + HexFormat.of().formatHex(digest.digest());
    }

    private static void updateField(MessageDigest digest, String value) {
        // 长度以字节计，空引用使用 -1，与零长度原文区分。
        byte[] bytes = value == null ? null : value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes == null ? -1 : bytes.length).array());
        if (bytes != null) {
            digest.update(bytes);
        }
    }

    public static String reason(BuildNodeType from, BuildNodeType to) {
        return from.name() + "->" + to.name();
    }

    public static Set<BuildNodeType> predecessors(BuildNodeType type, Set<BuildNodeType> generated, boolean remapRequired) {
        return switch (type) {
            case RESOLVE_DATABASE -> Set.of();
            case RESOLVE_MAPPING, RESOLVE_SOURCE_OVERLAY, RESOLVE_MINECRAFT_ARTIFACTS, RESOLVE_LOADER_ARTIFACTS ->
                    Set.of(BuildNodeType.RESOLVE_DATABASE);
            case PREPARE_DEVELOPMENT_CLASSPATH -> {
                var dependencies = EnumSet.of(BuildNodeType.RESOLVE_MINECRAFT_ARTIFACTS, BuildNodeType.RESOLVE_LOADER_ARTIFACTS);
                dependencies.retainAll(generated);
                dependencies.add(BuildNodeType.RESOLVE_MAPPING);
                dependencies.add(BuildNodeType.RESOLVE_SOURCE_OVERLAY);
                yield dependencies;
            }
            case COMPILE -> Set.of(BuildNodeType.PREPARE_DEVELOPMENT_CLASSPATH);
            case PROCESS_RESOURCES, PROCESS_MIXINS, REMAP -> Set.of(BuildNodeType.COMPILE);
            case PACKAGE -> {
                var dependencies = EnumSet.of(BuildNodeType.PROCESS_RESOURCES, BuildNodeType.PROCESS_MIXINS);
                dependencies.retainAll(generated);
                dependencies.add(remapRequired ? BuildNodeType.REMAP : BuildNodeType.COMPILE);
                yield dependencies;
            }
            case VERIFY -> Set.of(BuildNodeType.PACKAGE);
        };
    }
}
