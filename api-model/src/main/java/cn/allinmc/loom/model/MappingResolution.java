package cn.allinmc.loom.model;

import java.util.List;
import java.util.Objects;

/** 映射 Provider 返回的不可变解析记录。 */
public record MappingResolution(
        MappingCandidate candidate,
        List<MappingTransformationStep> transformationPath) {
    public MappingResolution {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(transformationPath, "transformationPath");
        transformationPath = List.copyOf(transformationPath);
    }
}
