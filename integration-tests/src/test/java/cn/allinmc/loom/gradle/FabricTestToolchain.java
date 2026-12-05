package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 为 TestKit 生成离线 Fabric 工具链依赖配置。 */
final class FabricTestToolchain {
    private FabricTestToolchain() {
    }

    static String offlineDependenciesScript() {
        List<Path> files = classpathEntries(System.getProperty("java.class.path"))
                .filter(Files::isRegularFile)
                .filter(FabricTestToolchain::isApprovedToolchainJar)
                .distinct()
                .toList();
        assertTrue(
                files.stream().anyMatch(path -> path.getFileName().toString().contains("tiny-remapper-0.15.0")),
                "测试 classpath 必须包含批准的 tiny-remapper 0.15.0");
        assertTrue(
                files.stream().anyMatch(path -> path.getFileName().toString().contains("mapping-io-0.7.1")),
                "测试 classpath 必须包含批准的 mapping-io 0.7.1");
        assertTrue(
                files.stream().anyMatch(path -> path.getFileName().toString().contains("asm-")
                        && path.getFileName().toString().contains("9.9.1")),
                "测试 classpath 必须包含批准的 ASM 9.9.1");

        String fileArguments = files.stream()
                .map(FabricTestToolchain::groovyFile)
                .collect(Collectors.joining(", "));
        return "configurations.named('fabricToolchain').configure {\n"
                + "    dependencies.clear()\n"
                + "}\n"
                + "dependencies {\n"
                + "    add('fabricToolchain', files(" + fileArguments + "))\n"
                + "}\n";
    }

    static Stream<Path> classpathEntries(String classpath) {
        if (classpath.isEmpty()) {
            return Stream.of(Path.of(""));
        }
        char separator = File.pathSeparatorChar;
        // 保留首部和中间的空路径，只略过末尾的空段。
        int end = classpath.length();
        while (end > 0 && classpath.charAt(end - 1) == separator) {
            end--;
        }
        List<String> entries = new ArrayList<>();
        for (int start = 0; start < end;) {
            int next = classpath.indexOf(separator, start);
            int stop = next < 0 ? end : Math.min(end, next);
            entries.add(classpath.substring(start, stop));
            start = stop + 1;
        }
        return entries.stream().map(Path::of);
    }

    private static boolean isApprovedToolchainJar(Path path) {
        String name = path.getFileName().toString();
        return name.contains("tiny-remapper-0.15.0")
                || name.contains("mapping-io-0.7.1")
                || name.contains("asm-") && name.contains("9.9.1");
    }

    /**
     * 生成写入内层测试项目 gradle.properties 的 JDK 工具链配置。
     * 若 CI 环境变量 JAVA_HOME_21_X64 存在，则把其指向的 JDK 21 绝对路径写入
     * org.gradle.java.installations.paths，使内层 TestKit 构建能解析 Java 21 工具链；
     * 本机无此变量时省略 paths（依靠 ~/.jdks 自动检测）。始终禁用 auto-download，
     * 坚持不自动下载、不引入未校验二进制。
     */
    static String jdk21ToolchainGradleProperties() {
        StringBuilder content = new StringBuilder();
        String javaHome21 = System.getenv("JAVA_HOME_21_X64");
        if (javaHome21 != null && !javaHome21.isBlank()) {
            // Gradle properties 文件以 \ 作转义符，Windows 路径须把单反斜杠写为双反斜杠。
            String escaped = javaHome21.replace("\\", "\\\\");
            content.append("org.gradle.java.installations.paths=").append(escaped).append('\n');
        }
        content.append("org.gradle.java.installations.auto-download=false\n");
        return content.toString();
    }

    private static String groovyFile(Path path) {
        String escaped = path.toAbsolutePath().toString().replace("\\", "\\\\").replace("'", "\\'");
        return "file('" + escaped + "')";
    }
}
