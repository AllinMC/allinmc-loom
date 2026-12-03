package cn.allinmc.loom.model;

/** Gradle 主机、编译器、Worker 和运行时四种 Java 角色描述。 */
public record ToolchainDescriptor(
        Integer hostJava,
        Integer compilerJava,
        Integer workerJava,
        Integer runtimeJava,
        String hostId,
        String compilerId,
        String workerId,
        String runtimeId) {
    public ToolchainDescriptor {
        validateJava(hostJava, "hostJava");
        validateJava(compilerJava, "compilerJava");
        validateJava(workerJava, "workerJava");
        validateJava(runtimeJava, "runtimeJava");
    }

    public String canonicalProjection() {
        return "hostJava=" + hostJava + ",compilerJava=" + compilerJava + ",workerJava=" + workerJava
                + ",runtimeJava=" + runtimeJava + ",hostId=" + value(hostId) + ",compilerId=" + value(compilerId)
                + ",workerId=" + value(workerId) + ",runtimeId=" + value(runtimeId);
    }

    private static void validateJava(Integer value, String field) {
        if (value != null && value <= 0) {
            throw new IllegalArgumentException(field + " 必须为正数");
        }
    }

    private static String value(String value) {
        return value == null ? "<missing>" : value;
    }
}
