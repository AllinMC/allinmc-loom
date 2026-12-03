package cn.allinmc.loom.gradle.internal.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.engine.OverlaySelectedSources.Resource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FabricCompileArchiveTest {
    @TempDir
    Path workspace;

    @Test
    @DisplayName("编译归档拒绝空段、点段和保留名，失败前不落盘")
    void rejectsInvalidResourceEntriesBeforeWriting() throws IOException {
        Path classes = Files.createDirectory(workspace.resolve("classes"));
        Path resource = Files.writeString(workspace.resolve("resource"), "资源");
        Path output = workspace.resolve("compile.jar");
        var names = List.of("", "/a", "a/", "a//b", ".", "..", "a/./b", "a/../b", "a/.", "a/..", "a\\b",
                "a/A.JAVA", "A.Class", "meta-inf/manifest.mf");
        for (String name : names) {
            var exception = assertThrows(IOException.class,
                    () -> FabricCompileArchive.writeJar(classes, output, 17, 17, null, List.of(new Resource(name, resource))),
                    "非法条目必须被拒绝：" + name);
            assertTrue(exception.getMessage().endsWith("：" + name), "失败应保留被拒绝的条目名：" + name);
            assertFalse(Files.exists(output), "不能创建包含非法逻辑路径的归档：" + name);
        }
    }

    @Test
    @DisplayName("编译归档按原名排序并保留合法的点号和其他字面字符")
    void preservesLiteralResourceNames() throws IOException {
        Path classes = Files.createDirectory(workspace.resolve("classes"));
        Files.writeString(classes.resolve("Example.class"), "编译结果");
        Path resource = Files.writeString(workspace.resolve("resource"), "资源");
        Path output = workspace.resolve("compile.jar");
        var names = List.of("assets/.../中文+probe[1].txt", "assets/.hidden");
        FabricCompileArchive.writeJar(classes, output, 17, 21, "digest",
                names.stream().map(name -> new Resource(name, resource)).toList());
        try (var jar = new JarFile(output.toFile())) {
            assertEquals(List.of(JarFile.MANIFEST_NAME, "Example.class", names.get(0), names.get(1)),
                    jar.stream().map(JarEntry::getName).toList(), "除固定首项清单外应按原名排序");
            assertEquals("digest", jar.getManifest().getMainAttributes().getValue("AllinMC-Overlay-Manifest-Sha256"),
                    "清单应保留覆盖层摘要");
        }
    }
}
