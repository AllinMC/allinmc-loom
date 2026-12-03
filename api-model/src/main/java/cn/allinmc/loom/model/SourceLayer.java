package cn.allinmc.loom.model;

import java.util.List;

/** Source Overlay 的固定优先级层。 */
public enum SourceLayer {
    SHARED(1, "shared"),
    VERSION_FAMILY(2, "version-family"),
    LOADER(3, "loader"),
    TARGET(4, "target");

    private final int priority;
    private final String value;

    SourceLayer(int priority, String value) {
        this.priority = priority;
        this.value = value;
    }

    public int priority() {
        return priority;
    }

    public String value() {
        return value;
    }

    /** 返回 manifest 使用的固定高到低层顺序。 */
    public static List<SourceLayer> fixedOrder() {
        return List.of(TARGET, LOADER, VERSION_FAMILY, SHARED);
    }
}
