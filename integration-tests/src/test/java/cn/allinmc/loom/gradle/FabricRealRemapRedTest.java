package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import groovy.json.JsonSlurper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("FR-10B 真实 remap process-isolated Worker 红测")
class FabricRealRemapRedTest {
    @Test
    @DisplayName("真实 remap 必须在独立 Worker JVM 中完成并保留非 class 资源")
    void remapUsesProcessIsolationAndPreservesResources(@TempDir Path projectDir) throws Exception {
        Path input = createInputJar(projectDir);
        Path mappings = projectDir.resolve("mappings.tiny");
        Files.writeString(
                mappings,
                "tiny\t2\t0\tofficial\tnamed\n"
                        + "c\ta/A\tb/B\n",
                StandardCharsets.UTF_8);
        Path output = projectDir.resolve("output.jar");
        Path result = projectDir.resolve("remap-result.json");
        String toolchainFiles = toolchainFiles().stream()
                .map(path -> "file('" + path.toString().replace("'", "\\\\'") + "')")
                .collect(java.util.stream.Collectors.joining(", "));
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                "rootProject.name = 'fabric-real-remap-probe'\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "plugins { id 'cn.allinmc.loom' }\n"
                        + "import cn.allinmc.loom.gradle.internal.fabric.FabricRemapProbeRegistration\n"
                        + "repositories { maven { url = uri('https://maven.fabricmc.net/') }; mavenCentral() }\n"
                        + "FabricRemapProbeRegistration.register(project, file('" + input + "'), file('" + mappings
                        + "'), file('" + output + "'), file('" + result + "'), [" + toolchainFiles + "])\n",
                StandardCharsets.UTF_8);

        GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments("fabricRemapProbe", "--offline", "--no-build-cache", "--console=plain")
                .build();

        assertTrue(Files.isRegularFile(output), "真实 remap 应发布输出 JAR");
        assertTrue(Files.isRegularFile(result), "真实 remap 应发布结构化结果");
        Map<?, ?> facts = parseObject(result);
        assertEquals("PROCESS", facts.get("isolation"), "真实 remap 必须使用 processIsolation");
        assertTrue(
                ((Number) facts.get("workerPid")).longValue() != ((Number) facts.get("hostPid")).longValue(),
                "Worker PID 必须与 host PID 不同");
        assertEquals("named", facts.get("namespace"), "输出命名空间必须是 named");
        assertEquals("COMPLETED", facts.get("status"), "真实 remap 必须报告完成状态");
        assertTrue(String.valueOf(facts.get("toolchainIdentity")).contains("tiny-remapper:0.15.0"),
                "结果必须记录 tiny-remapper 版本");

        try (JarFile jar = new JarFile(output.toFile())) {
            assertTrue(jar.getEntry("b/B.class") != null, "class 应重映射到 named 命名空间");
            assertTrue(jar.getEntry("data/resource.txt") != null, "非 class 资源必须保留");
            assertTrue(jar.getEntry("a/A.class") == null, "旧命名空间 class 不应残留");
        }
    }

    private static List<Path> toolchainFiles() {
        List<Path> files = FabricTestToolchain.classpathEntries(System.getProperty("java.class.path"))
                .filter(Files::isRegularFile)
                .filter(path -> {
                    String name = path.getFileName().toString();
                    return name.contains("tiny-remapper-0.15.0")
                            || name.contains("mapping-io-0.7.1")
                            || name.contains("asm-") && name.contains("9.9.1");
                })
                .distinct()
                .toList();
        assertTrue(files.stream().anyMatch(path -> path.getFileName().toString().contains("tiny-remapper-0.15.0")),
                "测试 classpath 必须包含批准的 tiny-remapper 0.15.0");
        assertTrue(files.stream().anyMatch(path -> path.getFileName().toString().contains("mapping-io-0.7.1")),
                "测试 classpath 必须包含批准的 mapping-io 0.7.1");
        return files;
    }

    private static Path createInputJar(Path projectDir) throws Exception {
        Path source = projectDir.resolve("source/a/A.java");
        Path classes = projectDir.resolve("classes");
        Files.createDirectories(source.getParent());
        Files.createDirectories(classes);
        Files.writeString(
                source,
                "package a; public final class A { public String value() { return \"fixture\"; } }\n",
                StandardCharsets.UTF_8);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("测试运行时必须提供 Java compiler");
        }
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            manager.setLocation(StandardLocation.CLASS_OUTPUT, java.util.List.of(classes.toFile()));
            Iterable<? extends JavaFileObject> units = manager.getJavaFileObjects(source.toFile());
            if (!compiler.getTask(null, manager, null, java.util.List.of("-source", "17", "-target", "17"), null, units)
                    .call()) {
                throw new IllegalStateException("无法编译真实 remap fixture");
            }
        }
        Path input = projectDir.resolve("input.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(input), manifest)) {
            addEntry(jar, "a/A.class", Files.readAllBytes(classes.resolve("a/A.class")));
            addEntry(jar, "data/resource.txt", "resource".getBytes(StandardCharsets.UTF_8));
        }
        return input;
    }

    private static void addEntry(JarOutputStream jar, String name, byte[] bytes) throws IOException {
        jar.putNextEntry(new JarEntry(name));
        jar.write(bytes);
        jar.closeEntry();
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> parseObject(Path file) throws IOException {
        Object value = new JsonSlurper().parseText(Files.readString(file, StandardCharsets.UTF_8));
        return (Map<?, ?>) value;
    }
}
