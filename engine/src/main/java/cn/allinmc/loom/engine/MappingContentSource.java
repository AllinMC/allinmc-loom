package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.MappingCandidate;

/** 受控映射内容源，只为候选提供内存中的 fixture 字节。 */
@FunctionalInterface
public interface MappingContentSource {
    byte[] content(MappingCandidate candidate);
}
