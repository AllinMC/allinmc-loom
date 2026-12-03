package cn.allinmc.loom.model;

/** 版本目标的四种 Java 角色要求。 */
public record JavaRoleRequirements(
        int hostMin, Integer compiler, Integer runtime, Integer worker) {
    public JavaRoleRequirements {
        validate(hostMin, "hostMin");
        validate(compiler, "compiler");
        validate(runtime, "runtime");
        validate(worker, "worker");
    }

    private static void validate(Integer value, String field) {
        if (value != null && value <= 0) {
            throw new IllegalArgumentException(field + " 必须为正数");
        }
    }
}
