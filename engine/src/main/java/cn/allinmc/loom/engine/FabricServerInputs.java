package cn.allinmc.loom.engine;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 只供本次服务端进程使用的已验证输入，不作为可复用的构件身份。 */
public record FabricServerInputs(
        Path gameDirectory,
        Path serverJar,
        Path mappings,
        List<Path> classpath,
        String mainClass,
        String modId,
        Map<String, Object> provenance) {
    public FabricServerInputs {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(serverJar, "serverJar");
        Objects.requireNonNull(mappings, "mappings");
        Objects.requireNonNull(mainClass, "mainClass");
        Objects.requireNonNull(modId, "modId");
        classpath = List.copyOf(classpath);
        provenance = Map.copyOf(provenance);
    }
}
