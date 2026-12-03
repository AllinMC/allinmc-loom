package cn.allinmc.loom.api;

import cn.allinmc.loom.model.MappingRequest;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingSupportResult;

/** 映射来源的无 Gradle 依赖公共 SPI。 */
public interface MappingProvider {
    String id();

    MappingSupportResult supports(MappingRequest request);

    MappingResolution resolve(MappingRequest request);
}
