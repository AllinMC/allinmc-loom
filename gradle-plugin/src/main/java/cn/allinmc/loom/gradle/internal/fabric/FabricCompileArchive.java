package cn.allinmc.loom.gradle.internal.fabric;

import cn.allinmc.loom.engine.OverlaySelectedSources;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/** 在编译 Worker 的暂存区合并编译结果和已选中的覆盖层资源。 */
public final class FabricCompileArchive {
    private FabricCompileArchive() {
    }

    public static void writeJar(Path classes, Path output, int release, int workerJavaFeature,
            String overlayDigest, List<OverlaySelectedSources.Resource> resources) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("AllinMC-Compiler-Release", Integer.toString(release));
        manifest.getMainAttributes().putValue("AllinMC-Compiler-Worker-Java-Feature", Integer.toString(workerJavaFeature));
        if (overlayDigest != null) {
            manifest.getMainAttributes().putValue("AllinMC-Overlay-Manifest-Sha256", overlayDigest);
        }
        Map<String, Path> entries = new TreeMap<>();
        try (var paths = Files.walk(classes)) {
            var files = paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).iterator();
            while (files.hasNext()) {
                Path path = files.next();
                entries.put(classes.relativize(path).toString().replace('\\', '/'), path);
            }
        }
        for (var resource : resources) {
            String name = resource.logicalPath();
            String lower = name.toLowerCase(Locale.ROOT);
            if (name.indexOf('\\') >= 0 || hasInvalidSegment(name)
                    || lower.endsWith(".java") || lower.endsWith(".class")
                    || name.equalsIgnoreCase(JarFile.MANIFEST_NAME)
                    || entries.putIfAbsent(name, resource.file()) != null) {
                throw new IOException("Overlay 资源与编译条目冲突或使用保留路径：" + name);
            }
        }
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(output))) {
            JarEntry entry = new JarEntry(JarFile.MANIFEST_NAME);
            entry.setTime(0L);
            jar.putNextEntry(entry);
            manifest.write(jar);
            jar.closeEntry();
            for (var item : entries.entrySet()) {
                entry = new JarEntry(item.getKey());
                entry.setTime(0L);
                jar.putNextEntry(entry);
                Files.copy(item.getValue(), jar);
                jar.closeEntry();
            }
        }
    }

    private static boolean hasInvalidSegment(String name) {
        int start = 0;
        while (true) {
            int separator = name.indexOf('/', start);
            int end = separator < 0 ? name.length() : separator;
            int length = end - start;
            if (length == 0 || (length <= 2 && name.charAt(start) == '.'
                    && (length == 1 || name.charAt(start + 1) == '.'))) {
                return true;
            }
            if (separator < 0) {
                return false;
            }
            start = separator + 1;
        }
    }
}
