package cn.allinmc.loom.gradle.internal.loom;

import cn.allinmc.loom.engine.LoomSnapshotBuilder;
import cn.allinmc.loom.model.LoomSnapshot;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

/** 映射锁任务共享的托管输入与 DSL 快照边界。 */
@DisableCachingByDefault(because = "映射锁任务基类只约定共享输入，不产生独立的可缓存输出")
public abstract class AbstractLoomMappingTask extends DefaultTask {
    @Input
    public abstract Property<String> getMinecraftVersion();

    @Input
    public abstract ListProperty<String> getLoaderIds();

    @Input
    public abstract Property<Boolean> getParallel();

    @Input
    public abstract Property<Integer> getMaxWorkers();

    @Input
    public abstract Property<Integer> getMaxProcesses();

    @Input
    public abstract Property<Integer> getMaxLegacyProcesses();

    @Input
    public abstract Property<Boolean> getFailFast();

    @Input
    public abstract Property<String> getMappingPolicy();

    @Input
    public abstract MapProperty<String, String> getMappingOptions();

    @Input
    public abstract ListProperty<String> getSourceRoots();

    @Input
    public abstract Property<Boolean> getCacheEnabled();

    @Input
    public abstract Property<Boolean> getFixtureCatalogDeclared();

    @Input
    public abstract Property<String> getLockTarget();

    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getLockFiles();

    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getFixtureCatalogFiles();

    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getDatabaseFiles();

    @Internal
    public abstract DirectoryProperty getProjectDirectory();

    @Internal
    public abstract RegularFileProperty getFixtureCatalogFile();

    @Internal
    public abstract RegularFileProperty getDatabaseSnapshotFile();

    @Internal
    public abstract RegularFileProperty getDatabaseDigestFile();

    @Internal
    public abstract RegularFileProperty getDatabaseSchemaFile();

    protected final LoomSnapshot buildSnapshot() {
        return LoomSnapshotBuilder.build(
                getMinecraftVersion().getOrElse(""),
                getLoaderIds().getOrElse(List.of()),
                getParallel().getOrElse(true),
                getMaxWorkers().getOrElse(8),
                getMaxProcesses().getOrElse(3),
                getMaxLegacyProcesses().getOrElse(1),
                getFailFast().getOrElse(false),
                getMappingPolicy().getOrElse("auto"),
                getMappingOptions().getOrElse(Map.of()),
                getSourceRoots().getOrElse(List.of()),
                getCacheEnabled().getOrElse(true));
    }

    protected final Path projectDirectoryPath() {
        return getProjectDirectory().get().getAsFile().toPath();
    }

    protected final Path fixtureCatalogPathOrNull() {
        if (!getFixtureCatalogDeclared().getOrElse(false)) {
            return null;
        }
        var file = getFixtureCatalogFile().getOrNull();
        return file == null ? null : file.getAsFile().toPath();
    }

    protected final Path databaseSnapshotPath() {
        return getDatabaseSnapshotFile().get().getAsFile().toPath();
    }

    protected final Path databaseDigestPath() {
        return getDatabaseDigestFile().get().getAsFile().toPath();
    }

    protected final Path databaseSchemaPath() {
        return getDatabaseSchemaFile().get().getAsFile().toPath();
    }
}
