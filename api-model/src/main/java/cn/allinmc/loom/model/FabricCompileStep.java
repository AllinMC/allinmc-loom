package cn.allinmc.loom.model;

import java.util.Collections;
import java.util.List;

/** 带显式输入、前置和输出摘要的编译/重映射步骤。 */
public record FabricCompileStep(
        String id,
        Type type,
        List<String> prerequisiteIds,
        String inputDigest,
        List<String> inputDigests,
        String mappingDigest,
        String outputDigest) {
    public enum Type {
        COMPILE,
        REMAP
    }

    public FabricCompileStep {
        id = FabricModelSupport.required(id, "id");
        if (type == null) {
            throw new IllegalArgumentException("type 不能为空");
        }
        if (prerequisiteIds == null || prerequisiteIds.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("prerequisiteIds 必须只包含非空标识");
        }
        prerequisiteIds = Collections.unmodifiableList(List.copyOf(prerequisiteIds));
        inputDigest = FabricModelSupport.hexDigest(inputDigest, "inputDigest");
        if (inputDigests == null || inputDigests.isEmpty()) {
            throw new IllegalArgumentException("inputDigests 不能为空");
        }
        inputDigests = inputDigests.stream().map(value -> FabricModelSupport.hexDigest(value, "inputDigests")).toList();
        mappingDigest = FabricModelSupport.nullableHexDigest(mappingDigest, "mappingDigest");
        outputDigest = FabricModelSupport.hexDigest(outputDigest, "outputDigest");
        if (type == Type.REMAP && mappingDigest == null) {
            throw new IllegalArgumentException("REMAP 步骤必须声明 mappingDigest");
        }
    }

    public static FabricCompileStep compile(
            String id, String overlayManifestDigest, List<String> inputDigests, String outputDigest) {
        return new FabricCompileStep(id, Type.COMPILE, List.of(), overlayManifestDigest, inputDigests, null, outputDigest);
    }

    public static FabricCompileStep remap(String id, String inputDigest, String mappingDigest, String outputDigest) {
        return new FabricCompileStep(id, Type.REMAP, List.of("compile"), inputDigest, List.of(inputDigest, mappingDigest), mappingDigest, outputDigest);
    }
}
