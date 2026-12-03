package cn.allinmc.loom.gradle.internal.fabric;

import cn.allinmc.loom.engine.OverlaySelectedSources;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkAction;
import org.gradle.workers.WorkParameters;

/** 在独立 Worker JVM 中运行 Java compiler 并生成中间 JAR。 */
public abstract class FabricCompileWorkAction implements WorkAction<FabricCompileWorkAction.Parameters> {
    public interface Parameters extends WorkParameters {
        ListProperty<String> getSourceRoots();

        Property<String> getOverlaySources();

        Property<String> getOverlayManifest();

        ListProperty<String> getClasspath();

        Property<Integer> getCompilerRelease();

        ListProperty<String> getCompilerArguments();

        Property<Boolean> getReal();

        RegularFileProperty getOutput();
    }

    @Override
    public void execute() {
        Parameters parameters = getParameters();
        Path output = parameters.getOutput().getAsFile().get().toPath().toAbsolutePath().normalize();
        Path staging = null;
        try {
            int release = parameters.getCompilerRelease().get();
            int workerJava = Runtime.version().feature();
            boolean real = parameters.getReal().get();
            List<String> arguments = parameters.getCompilerArguments().get();
            if (real && (release != 21 || workerJava != 21 || !arguments.isEmpty())) {
                throw new IllegalArgumentException("正式 compiler Worker 必须使用 Java 21 和内置 javac 参数");
            }
            if (workerJava < release) {
                throw new IllegalStateException("compiler Worker Java 版本低于要求的 release");
            }
            List<Path> sourceRoots = parameters.getSourceRoots().get().stream()
                    .map(Path::of)
                    .map(path -> path.toAbsolutePath().normalize())
                    .toList();
            String overlaySources = parameters.getOverlaySources().getOrNull();
            String overlayManifest = parameters.getOverlayManifest().getOrNull();
            if ((overlaySources == null) != (overlayManifest == null)
                    || (overlaySources != null && (!real || !sourceRoots.isEmpty()))) {
                throw new IllegalArgumentException("选中目录与清单必须成对提供，仅正式编译可用且不能与直接源根共存");
            }
            var selection = overlaySources == null ? null
                    : OverlaySelectedSources.verify(Path.of(overlaySources), Path.of(overlayManifest));
            List<Path> sources = selection == null ? sourceFiles(sourceRoots) : selection.javaFiles();
            if (sources.isEmpty()) {
                throw new IllegalStateException("未声明可编译的 Java 源文件");
            }
            Files.createDirectories(output.getParent());
            staging = Files.createTempDirectory(output.getParent(), ".fabric-compile-");
            Path classes = Files.createDirectory(staging.resolve("classes"));
            javac(sources, classes, release, parameters.getClasspath().get(), arguments, real);
            Path stagedJar = staging.resolve("output.jar");
            FabricCompileArchive.writeJar(classes, stagedJar, release, workerJava,
                    selection == null ? null : selection.contentSha256(),
                    selection == null ? List.of() : selection.resources());
            if (real) {
                Files.move(stagedJar, output);
            } else {
                Files.move(stagedJar, output, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception exception) {
            throw new IllegalStateException("AICL-FABRIC-COMPILE-FAILED: Java compiler Worker 执行失败", exception);
        } finally {
            deleteTree(staging);
        }
    }

    private static void javac(List<Path> sources, Path classes, int release, List<String> classpath,
            List<String> arguments, boolean real) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("compiler Worker 没有 Java compiler");
        }
        List<String> options = new ArrayList<>(List.of("--release", Integer.toString(release), "-d", classes.toString()));
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            if (real) {
                List<Path> jars = classpath.stream().map(Path::of).toList();
                rejectManifestClasspath(jars);
                manager.setLocationFromPaths(StandardLocation.CLASS_PATH, jars);
                manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
                options.addAll(List.of("-proc:none", "-implicit:none"));
            } else {
                if (!classpath.isEmpty()) {
                    options.addAll(List.of("-classpath", String.join(File.pathSeparator, classpath)));
                }
                options.addAll(arguments);
            }
            Boolean success = compiler.getTask(null, manager, null, options, null,
                    manager.getJavaFileObjectsFromPaths(sources)).call();
            if (!Boolean.TRUE.equals(success)) {
                throw new IllegalStateException("Java compiler 返回失败");
            }
        }
    }

    private static void rejectManifestClasspath(List<Path> jars) throws IOException {
        for (Path path : jars) {
            try (JarFile jar = new JarFile(path.toFile(), false)) {
                Manifest manifest = jar.getManifest();
                String classpath = manifest == null ? null : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
                if (classpath != null && !classpath.isBlank()) {
                    throw new IOException("正式编译不允许 JAR manifest 扩展已验证类路径");
                }
            }
        }
    }

    private static List<Path> sourceFiles(List<Path> roots) throws IOException {
        List<Path> files = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("source root 不是普通目录：" + root);
            }
            try (var paths = Files.walk(root)) {
                paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                        .filter(path -> path.getFileName().toString().endsWith(".java"))
                        .forEach(files::add);
            }
        }
        files.sort(Comparator.naturalOrder());
        return List.copyOf(files);
    }

    private static void deleteTree(Path root) {
        if (root == null || Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 原始 compiler 诊断优先于清理异常。
                }
            });
        } catch (IOException ignored) {
            // 原始 compiler 诊断优先于清理异常。
        }
    }
}
