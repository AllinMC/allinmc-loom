package cn.allinmc.loom.model;

/** 编译器、Worker 和运行时 Java 的可审计身份。 */
public record FabricToolchainIdentity(String compilerJava, String workerJava, String runtimeJava) {
    public FabricToolchainIdentity {
        compilerJava = FabricModelSupport.optional(compilerJava, "compilerJava");
        workerJava = FabricModelSupport.optional(workerJava, "workerJava");
        runtimeJava = FabricModelSupport.optional(runtimeJava, "runtimeJava");
    }

    public boolean complete() {
        return compilerJava != null && workerJava != null && runtimeJava != null;
    }

    public String canonicalProjection() {
        return "compiler=" + FabricModelSupport.value(compilerJava) + ",worker="
                + FabricModelSupport.value(workerJava) + ",runtime=" + FabricModelSupport.value(runtimeJava);
    }
}
