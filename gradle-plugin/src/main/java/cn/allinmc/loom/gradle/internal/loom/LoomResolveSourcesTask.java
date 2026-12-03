package cn.allinmc.loom.gradle.internal.loom;

import cn.allinmc.loom.engine.OverlayManifestSerializer;
import cn.allinmc.loom.engine.OverlaySelectedSources;
import cn.allinmc.loom.engine.SourceOverlayResolver;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.OverlayRequest;
import cn.allinmc.loom.model.ResourceStrategy;
import cn.allinmc.loom.model.SourceLayer;
import cn.allinmc.loom.model.SourceRoot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 在任务执行阶段解析 Source Overlay 并写出稳定 manifest。 */
@DisableCachingByDefault(because = "Phase 3 暂不声明 manifest 的可复用缓存语义")
public abstract class LoomResolveSourcesTask extends DefaultTask {
    @Input
    public abstract Property<String> getTargetId();

    @Input
    public abstract Property<String> getMinecraftVersion();

    @Input
    public abstract Property<String> getVersionFamily();

    @Input
    public abstract Property<String> getLoaderId();

    @Input
    public abstract ListProperty<String> getSharedRoots();

    @Input
    public abstract MapProperty<String, String> getVersionedRoots();

    @Input
    public abstract MapProperty<String, String> getLoaderRoots();

    @Input
    public abstract MapProperty<String, String> getTargetRoots();

    /**
     * 完整追踪所有声明根内的文件内容和相对路径。
     *
     * <p>根声明仍由上面的稳定字符串输入承载；这里使用 Optional 保留缺失根进入任务动作的边界，
     * 由 SourceOverlayResolver 返回 AICL-OVERLAY-ROOT-MISSING。
     */
    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSourceFiles();

    @OutputFile
    public abstract RegularFileProperty getManifestFile();

    @OutputDirectory
    @Optional
    public abstract DirectoryProperty getSelectedDirectory();

    @TaskAction
    public void resolveSources() {
        List<SourceRoot> roots = new ArrayList<>();
        List<String> shared = new ArrayList<>(getSharedRoots().getOrElse(List.of()));
        shared.sort(String::compareTo);
        for (int index = 0; index < shared.size(); index++) {
            roots.add(new SourceRoot(
                    SourceLayer.SHARED, "shared", "shared:" + index, shared.get(index), Path.of(shared.get(index))));
        }
        String versionFamily = getVersionFamily().getOrElse("");
        getVersionedRoots().getOrElse(Map.of()).entrySet().stream()
                .filter(entry -> entry.getKey().equals(versionFamily))
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> roots.add(new SourceRoot(
                        SourceLayer.VERSION_FAMILY, entry.getKey(), "version-family:" + entry.getKey(),
                        entry.getValue(), Path.of(entry.getValue()))));
        String loaderId = getLoaderId().getOrElse("");
        getLoaderRoots().getOrElse(Map.of()).entrySet().stream()
                .filter(entry -> entry.getKey().equals(loaderId))
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> roots.add(new SourceRoot(
                        SourceLayer.LOADER, entry.getKey(), "loader:" + entry.getKey(),
                        entry.getValue(), Path.of(entry.getValue()))));
        String targetId = getTargetId().getOrElse("");
        getTargetRoots().getOrElse(Map.of()).entrySet().stream()
                .filter(entry -> entry.getKey().equals(targetId))
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> roots.add(new SourceRoot(
                        SourceLayer.TARGET, entry.getKey(), "target:" + entry.getKey(),
                        entry.getValue(), Path.of(entry.getValue()))));

        if (getSelectedDirectory().isPresent()) {
            try {
                Path selected = resolvedPath(getSelectedDirectory().get().getAsFile().toPath());
                Path manifestPath = resolvedPath(getManifestFile().get().getAsFile().toPath());
                for (SourceRoot root : roots) {
                    Path source = resolvedPath(root.path());
                    if (selected.startsWith(source) || source.startsWith(selected) || manifestPath.startsWith(source)) {
                        throw new IOException("输出路径与声明源根重叠");
                    }
                }
                OverlaySelectedSources.clear(getSelectedDirectory().get().getAsFile().toPath(),
                        getManifestFile().get().getAsFile().toPath());
            } catch (IOException exception) {
                throw new IllegalStateException("AICL-OVERLAY-OUTPUT: 无法清理选中视图", exception);
            }
        }

        LoaderId loader = LoaderId.tryParse(getLoaderId().getOrElse(""))
                .orElseThrow(() -> new IllegalArgumentException("loaderId 必须是 fabric、forge 或 neoforge"));
        OverlayRequest request = new OverlayRequest(
                targetId,
                getMinecraftVersion().getOrElse(""),
                versionFamily,
                loader,
                roots,
                Map.of("metadata", ResourceStrategy.ERROR_ON_METADATA_COLLISION));
        var resolver = new SourceOverlayResolver();
        if (getSelectedDirectory().isPresent()) {
            var selection = resolver.resolveSelection(request);
            try {
                OverlaySelectedSources.materialize(selection, getSelectedDirectory().get().getAsFile().toPath(),
                        getManifestFile().get().getAsFile().toPath());
            } catch (IOException exception) {
                throw new IllegalStateException("AICL-OVERLAY-OUTPUT: 无法物化选中视图", exception);
            }
            getLogger().lifecycle("AllinMC Loom Source Overlay 已解析：{} 个选中文件", selection.manifest().selected().size());
        } else {
            var manifest = resolver.resolve(request);
            try {
                OverlayManifestSerializer.write(getManifestFile().get().getAsFile().toPath(), manifest);
            } catch (IOException exception) {
                throw new IllegalStateException("无法写入 Source Overlay manifest：" + exception.getMessage(), exception);
            }
            getLogger().lifecycle("AllinMC Loom Source Overlay 已解析：{} 个选中文件", manifest.selected().size());
        }
    }

    private static Path resolvedPath(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        Path existing = absolute;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            throw new IOException("无法确定输出路径的实际祖先目录");
        }
        return existing.toRealPath().resolve(existing.relativize(absolute)).normalize();
    }
}
