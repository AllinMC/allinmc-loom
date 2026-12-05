package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import groovy.json.JsonOutput;
import groovy.json.JsonSlurper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

@DisplayName("FR-10B Fabric Worker 真实输入边界")
class FabricWorkerInputsTest {
    @TempDir
    Path projectDir;

    @BeforeEach
    void writeFixture() throws Exception {
        Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'fabric-worker-inputs'\n");
        Files.writeString(projectDir.resolve("gradle.properties"), FabricTestToolchain.jdk21ToolchainGradleProperties());
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                "a/A", null, "java/lang/Object", null);
        writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "m", "()V", null, null).visitEnd();
        writer.visitEnd();
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(projectDir.resolve("input.jar")))) {
            jar.putNextEntry(new JarEntry("a/A.class"));
            jar.write(writer.toByteArray());
            jar.closeEntry();
        }
        Files.writeString(projectDir.resolve("build.gradle"), """
                import cn.allinmc.loom.gradle.internal.fabric.FabricCompileTask
                import cn.allinmc.loom.gradle.internal.fabric.FabricRemapTask
                import cn.allinmc.loom.gradle.internal.fabric.FabricRemapWorkAction
                import javax.inject.Inject
                import org.gradle.workers.WorkerExecutor

                plugins { id 'cn.allinmc.loom' }

                abstract class RawRemap extends DefaultTask {
                    @Inject abstract WorkerExecutor getWorkers()
                    @TaskAction void run() {
                        def base = project.layout.projectDirectory
                        def tools = project.configurations.fabricToolchain
                        workers.processIsolation { classpath.from(tools) }.submit(FabricRemapWorkAction) {
                            input.set(base.file('input.jar'))
                            mappings.set(base.file('mappings.tiny'))
                            output.set(base.file('output.jar'))
                            result.set(base.file('result.json'))
                            hostPid.set(ProcessHandle.current().pid())
                            namespace.set('intermediary')
                        }
                    }
                }

                tasks.register('rawRemap', RawRemap)
                def preparedDirectory = layout.buildDirectory.dir('prepared')
                def prepare = tasks.register('prepareFixture', Sync) {
                    from(layout.projectDirectory.dir('fixture'))
                    into(preparedDirectory)
                }
                def preparedFacts = preparedDirectory.map { it.file('sources.json') }
                def preparedMappings = preparedDirectory.map { it.file('mappings.tiny') }
                def classpathDirectory = preparedDirectory.map { it.dir('classpath') }
                def javacArg = providers.gradleProperty('javacArg').getOrNull()
                def compiled = tasks.register('checkedCompile', FabricCompileTask) {
                    dependsOn(prepare)
                    fabricBuildEnabled.set(true)
                    preparedSources.set(preparedFacts)
                    preparedClasspath.set(classpathDirectory)
                    sourceFiles.from('src')
                    compilerRelease.set(21)
                    compilerArguments.set(javacArg == null ? [] : [javacArg])
                    output.set(layout.projectDirectory.file('compile.jar'))
                }
                tasks.register('checkedRemap', FabricRemapTask) {
                    dependsOn(prepare)
                    fabricBuildEnabled.set(true)
                    preparedSources.set(preparedFacts)
                    preparedClasspath.set(classpathDirectory)
                    toolchainClasspath.from(configurations.fabricToolchain)
                    inputArtifact.set(compiled.flatMap { it.output })
                    mappingFile.set(preparedMappings)
                    targetNamespace.set('intermediary')
                    output.set(layout.projectDirectory.file('output.jar'))
                    result.set(layout.projectDirectory.file('result.json'))
                }
                """ + FabricTestToolchain.offlineDependenciesScript());
    }

    @Test
    @DisplayName("独立 remap Worker 接受请求绑定的 official 到 intermediary 映射")
    void workerRemapsExactIntermediaryTarget() throws Exception {
        Path mappings = Files.writeString(projectDir.resolve("mappings.tiny"),
                "tiny\t2\t0\tofficial\tintermediary\nc\ta/A\tb/B\n");
        runner().build();

        Path output = projectDir.resolve("output.jar");
        try (JarFile jar = new JarFile(output.toFile())) {
            assertNotNull(jar.getJarEntry("b/B.class"), "映射后的类应进入输出");
        }
        Map<?, ?> result = readResult();
        assertEquals("COMPLETED", result.get("status"), "Worker 应写入成功结果");
        assertEquals("intermediary", result.get("namespace"), "结果命名空间必须与实际映射一致");
        assertEquals(sha256(projectDir.resolve("input.jar")), result.get("inputSha256"), "必须记录输入摘要");
        assertEquals(sha256(mappings), result.get("mappingSha256"), "必须记录映射摘要");
        assertEquals(sha256(output), result.get("outputSha256"), "必须记录输出摘要");
    }

    @Test
    @DisplayName("映射实际目标为 named 时拒绝 intermediary 请求并清理失败输出")
    void workerRejectsTargetNamespaceMismatch() throws Exception {
        Files.writeString(projectDir.resolve("mappings.tiny"), "tiny\t2\t0\tofficial\tnamed\nc\ta/A\tb/B\n");
        runner().buildAndFail();

        assertFalse(Files.exists(projectDir.resolve("output.jar")), "失败不得留下输出 JAR");
        assertEquals("FAILED", readResult().get("status"), "失败结果不得记录为成功");
    }

    @Test
    @DisplayName("正式编译和重映射使用已验证的类路径，但不将该类路径写入模组产物")
    void checkedWorkersUseVerifiedHierarchy() throws Exception {
        writePreparedFixture();
        assertFalse(Files.exists(projectDir.resolve("build/prepared")), "准备类路径必须仅在上游任务执行时生成");
        GradleRunner runner = checkedRunner("checkedRemap");
        var first = runner.build();
        assertTrue(first.getOutput().contains("Configuration cache entry stored."), "首次运行应写入配置缓存");
        try (var paths = Files.walk(projectDir.resolve("build/prepared"))) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
        for (String name : List.of("compile.jar", "output.jar", "result.json")) {
            Files.delete(projectDir.resolve(name));
        }
        var second = runner.build();
        assertTrue(second.getOutput().contains("Configuration cache entry reused."), "二次运行应复用配置缓存");
        assertEquals(TaskOutcome.SUCCESS, second.task(":prepareFixture").getOutcome(),
                "复用缓存时上游必须重新创建准备类路径");

        try (JarFile jar = new JarFile(projectDir.resolve("compile.jar").toFile())) {
            var attributes = jar.getManifest().getMainAttributes();
            assertEquals("21", attributes.getValue("AllinMC-Compiler-Release"), "编译 release 必须为 21");
            assertEquals("21", attributes.getValue("AllinMC-Compiler-Worker-Java-Feature"), "编译 Worker 必须使用 Java 21");
            assertEquals(0L, jar.getJarEntry(JarFile.MANIFEST_NAME).getTime(), "中间 JAR manifest 应使用固定时间戳");
        }
        try (JarFile jar = new JarFile(projectDir.resolve("output.jar").toFile())) {
            assertNull(jar.getJarEntry("a/A.class"), "官方类不应进入模组产物");
            assertNull(jar.getJarEntry("b/B.class"), "重映射依赖也不应进入模组产物");
            var entry = jar.getJarEntry("Example.class");
            assertNotNull(entry, "模组类应进入产物");
            List<String> methods = new ArrayList<>();
            try (var input = jar.getInputStream(entry)) {
                new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public void visit(int version, int access, String name, String signature, String superName,
                            String[] interfaces) {
                        assertEquals(List.of("b/B"), List.of(interfaces), "已验证类路径的接口引用应被重映射");
                    }

                    @Override
                    public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                            String[] exceptions) {
                        methods.add(name);
                        return null;
                    }
                }, ClassReader.SKIP_CODE);
            }
            assertEquals(List.of("<init>", "n"), methods, "继承映射应传播到模组的实现方法");
        }
    }

    @Test
    @DisplayName("正式编译拒绝用户 javac 参数且未生成中间产物")
    void checkedCompileRejectsArguments() throws Exception {
        writePreparedFixture();
        var failure = checkedRunner("checkedCompile", "-PjavacArg=-Xplugin:unapproved").buildAndFail();
        assertTrue(failure.getOutput().contains("AICL-FABRIC-COMPILE-OPTIONS"), "应在提交 Worker 前拒绝参数");
        assertFalse(Files.exists(projectDir.resolve("compile.jar")), "配置失败不得生成中间 JAR");
    }

    @Test
    @DisplayName("正式重映射拒绝和准备事实不一致的实际映射摘要")
    void checkedRemapRejectsMappingDrift() throws Exception {
        writePreparedFixture();
        Files.copy(projectDir.resolve("input.jar"), projectDir.resolve("compile.jar"));
        Files.writeString(projectDir.resolve("fixture/mappings.tiny"), "tiny\t2\t0\tofficial\tintermediary\nc\ta/A\tc/C\n");
        var failure = checkedRunner("checkedRemap", "-x", "checkedCompile").buildAndFail();
        assertTrue(failure.getOutput().contains("AICL-FABRIC-REMAP-MAPPING"), "应在提交 Worker 前拒绝漂移映射");
        assertFalse(Files.exists(projectDir.resolve("output.jar")), "摘要失配不得生成输出 JAR");
        assertFalse(Files.exists(projectDir.resolve("result.json")), "摘要失配不得运行 Worker 写入结果");
    }

    @Test
    @DisplayName("正式编译拒绝准备目录中未列入报告的额外文件")
    void checkedCompileRejectsExtraClasspathEntry() throws Exception {
        writePreparedFixture();
        Files.writeString(projectDir.resolve("fixture/classpath/unreported.txt"), "不应忽略的额外输入");
        var failure = checkedRunner("checkedCompile").buildAndFail();
        assertTrue(failure.getOutput().contains("classpath 文件数量与源码事实不一致"), "不能按扩展名过滤额外条目");
        assertFalse(Files.exists(projectDir.resolve("compile.jar")), "准备目录含额外条目时不得生成中间 JAR");
    }

    @Test
    @DisplayName("正式重映射重新校验已知名称和长度的类路径实际摘要")
    void checkedRemapRejectsTamperedClasspathJar() throws Exception {
        writePreparedFixture();
        Files.copy(projectDir.resolve("input.jar"), projectDir.resolve("compile.jar"));
        Path jar = projectDir.resolve("fixture/classpath/001.jar");
        byte[] contents = Files.readAllBytes(jar);
        // 改最后一个 ZIP 注释字节，保持归档可读、文件名和长度不变。
        contents[contents.length - 1] ^= 1;
        Files.write(jar, contents);
        var failure = checkedRunner("checkedRemap", "-x", "checkedCompile").buildAndFail();
        assertTrue(failure.getOutput().contains("构件 SHA-256 与声明不一致"),
                () -> "类路径工件应核对实际 SHA-256：" + failure.getOutput());
        assertFalse(Files.exists(projectDir.resolve("output.jar")), "摘要失配不得生成重映射 JAR");
        assertFalse(Files.exists(projectDir.resolve("result.json")), "摘要失配不得提交 Worker");
    }

    private void writePreparedFixture() throws Exception {
        Path fixture = Files.createDirectory(projectDir.resolve("fixture"));
        Path classpath = Files.createDirectory(fixture.resolve("classpath"));
        Path game = Files.copy(projectDir.resolve("input.jar"), classpath.resolve("000.jar"));
        Path loader = classpath.resolve("001.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(loader))) {
            jar.setComment("fixture");
            jar.putNextEntry(new JarEntry("loader-marker.txt"));
            jar.closeEntry();
        }
        Path sources = Files.createDirectory(projectDir.resolve("src"));
        Files.writeString(sources.resolve("Example.java"), "public class Example implements a.A { public void m() {} }\n");
        Path mapping = Files.writeString(fixture.resolve("mappings.tiny"),
                "tiny\t2\t0\tofficial\tintermediary\nc\ta/A\tb/B\n\tm\t()V\tm\tn\n");
        String manifest = "https://piston-meta.mojang.com/manifest.json";
        String gameUrl = "https://piston-data.mojang.com/client.jar";
        String loaderUrl = "https://maven.fabricmc.net/fabric-loader.jar";
        Map<String, Object> facts = new TreeMap<>();
        facts.put("artifacts", List.of(artifact(game, "com.mojang:minecraft:1.21.11:client", gameUrl),
                artifact(loader, "net.fabricmc:fabric-loader:0.20.1", loaderUrl)));
        facts.put("fabricMetadata", new TreeMap<>(Map.of("source", "https://meta.fabricmc.net/meta", "sha256", "1".repeat(64))));
        facts.put("loaderChecksumSource", loaderUrl + ".sha256");
        facts.put("loaderVersion", "0.20.1");
        facts.put("manifestSource", manifest);
        facts.put("mappingCoordinate", "net.fabricmc:intermediary:1.21.11");
        facts.put("mappingSha256", sha256(mapping));
        facts.put("minecraftVersion", "1.21.11");
        facts.put("schema", 1);
        facts.put("server", new TreeMap<>(Map.of("source", "https://piston-data.mojang.com/server.jar",
                "sha1", "2".repeat(40), "length", 1)));
        facts.put("versionMetadata", new TreeMap<>(Map.of("source", manifest, "sha256", "3".repeat(64))));
        String body = JsonOutput.toJson(facts);
        // 与报告契约一致：排好序的正文用于摘要，identity 字段追加在最后。
        String wire = body.substring(0, body.length() - 1) + ",\"identity\":\""
                + sha256(body.getBytes(StandardCharsets.UTF_8)) + "\"}";
        Files.writeString(fixture.resolve("sources.json"), wire);
    }

    private static Map<String, Object> artifact(Path jar, String coordinate, String source) throws Exception {
        return new TreeMap<>(Map.of("fileName", jar.getFileName().toString(), "coordinate", coordinate,
                "source", source, "sha256", sha256(jar), "length", Files.size(jar)));
    }

    private GradleRunner checkedRunner(String... tasks) {
        var arguments = new ArrayList<>(List.of(tasks));
        arguments.addAll(List.of("--offline", "--configuration-cache", "--no-build-cache", "--console=plain"));
        return GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath().withArguments(arguments);
    }

    private GradleRunner runner() {
        return GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()
                .withArguments("rawRemap", "--offline", "--no-configuration-cache", "--no-build-cache", "--console=plain");
    }

    private Map<?, ?> readResult() throws Exception {
        return (Map<?, ?>) new JsonSlurper().parseText(Files.readString(projectDir.resolve("result.json")));
    }

    private static String sha256(Path path) throws Exception {
        return sha256(Files.readAllBytes(path));
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
