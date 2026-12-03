package cn.allinmc.loom.gradle.internal.fixture;

import java.io.File;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.FileSystemLocationProperty;

/** 在任务和 Worker 入口将 Gradle 托管位置转换为文件系统路径。 */
final class FixtureGradlePaths {
    private FixtureGradlePaths() {
    }

    static Path path(FileSystemLocationProperty<?> property) {
        return property.get().getAsFile().toPath().toAbsolutePath();
    }

    static Set<Path> paths(ConfigurableFileCollection collection) {
        return collection.getFiles().stream()
                .map(File::toPath)
                .map(Path::toAbsolutePath)
                .collect(Collectors.toCollection(HashSet::new));
    }
}
