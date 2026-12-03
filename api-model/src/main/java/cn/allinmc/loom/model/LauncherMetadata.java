package cn.allinmc.loom.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Fabric 启动器元数据的不可变投影。 */
public record LauncherMetadata(
        String clientMainClass,
        String serverMainClass,
        int javaMajor,
        String platform,
        List<Artifact> libraries) {
    public LauncherMetadata {
        clientMainClass = required(clientMainClass, "clientMainClass");
        serverMainClass = required(serverMainClass, "serverMainClass");
        if (javaMajor <= 0) {
            throw new IllegalArgumentException("javaMajor 必须为正数");
        }
        platform = required(platform, "platform");
        if (libraries == null || libraries.stream().anyMatch(value -> value == null)) {
            throw new IllegalArgumentException("libraries 不能包含空值");
        }
        List<Artifact> sorted = new ArrayList<>(libraries);
        sorted.sort(Comparator.comparing(Artifact::coordinate).thenComparing(Artifact::sha1));
        libraries = List.copyOf(sorted);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
