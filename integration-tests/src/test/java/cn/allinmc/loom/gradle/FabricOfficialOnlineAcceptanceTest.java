package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import groovy.json.JsonSlurper;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "AICL_FABRIC_ONLINE_TEST", matches = "1")
@DisplayName("FR-10B Fabric 官方来源联网构建验收")
class FabricOfficialOnlineAcceptanceTest {
    private static final String UPDATE_TASK = ":loomUpdateFabricMappingLock";
    private static final List<String> BUILD_TASKS = List.of(
            ":loomFabricPrepare", ":loomFabricCompile", ":loomFabricRemap",
            ":loomFabricPackage", ":loomFabricPublish", ":loomBuildFabric");
    private static final String MAPPING_COORDINATE = "net.fabricmc:intermediary:1.21.11";
    private static final String MOD_CLASS = "example/OfficialInputsMod.class";

    @Test
    @DisplayName("显式更新应生成远程锁，正式构建应只读重放并发布可追溯的 Java 21 构件")
    void officialInputsProduceCommittedJava21Artifact(@TempDir Path projectDir) throws Exception {
        writeProject(projectDir);
        Path lockFile = projectDir.resolve("gradle/allinmc-loom.fabric-mapping.lock");
        assertFalse(Files.exists(lockFile), "新项目不得预置正式映射锁");
        BuildResult update = runner(projectDir, UPDATE_TASK).build();
        assertSucceeded(update, UPDATE_TASK);
        assertNull(update.task(":loomFabricPrepare"), "显式更新锁不应准备游戏构件");
        assertTrue(Files.isRegularFile(lockFile), "显式更新应生成正式映射锁");
        byte[] lockBytes = Files.readAllBytes(lockFile);
        FileTime lockTime = Files.getLastModifiedTime(lockFile);
        Map<?, ?> lock = readObject(lockFile);
        String mappingSha256 = assertOfficialLock(lock);

        BuildResult build = runner(projectDir, ":loomBuildFabric").build();
        for (String task : BUILD_TASKS) {
            assertSucceeded(build, task);
        }
        assertNull(build.task(UPDATE_TASK), "正式构建不能调度映射锁更新");
        assertArrayEquals(lockBytes, Files.readAllBytes(lockFile), "正式构建不得改写远程锁内容");
        assertEquals(lockTime, Files.getLastModifiedTime(lockFile), "正式构建不得重写同内容的远程锁");
        assertFalse(Files.exists(projectDir.resolve("gradle/allinmc-loom.lock")), "正式构建不得生成旧映射锁");

        Path buildRoot = projectDir.resolve("build/allinmc-loom");
        Path compileJar = onlyFile(buildRoot, "compile.jar");
        Path invocation = compileJar.getParent();
        String sourcesIdentity = assertOfficialSources(readObject(onlyFile(invocation, "sources.json")), mappingSha256);
        Map<?, ?> remap = readObject(onlyFile(invocation, "remap-result.json"));
        assertEquals("COMPLETED", remap.get("status"), "真实重映射必须完成而不是直通");
        assertEquals("PROCESS", remap.get("isolation"), "真实重映射必须通过独立 Worker 执行");
        assertEquals("intermediary", remap.get("namespace"), "真实重映射应使用目标命名空间");
        assertEquals(mappingSha256, remap.get("mappingSha256"), "真实重映射应使用锁定映射");

        assertJava21Jar(compileJar);
        Path packageJar = onlyFile(invocation, "package.jar");
        Attributes attributes = assertJava21Jar(packageJar);
        assertEquals("intermediary", attributes.getValue("AllinMC-Namespace"), "打包应记录目标命名空间");
        assertEquals("tiny-v2-sha256:" + mappingSha256, attributes.getValue("AllinMC-Mapping-Identity"),
                "打包来源应绑定正式映射锁中的 Tiny 摘要");
        assertEquals(sourcesIdentity, attributes.getValue("AllinMC-Prepared-Sources-Sha256"),
                "打包来源应绑定同一次调用的官方准备事实");
        assertCommitted(invocation, packageJar, mappingSha256, sourcesIdentity);
    }

    @Test
    @DisplayName("隔离项目复用配置缓存时，正式来源覆盖层应实际重建并提交字节一致的构件")
    void officialInputsApplySourceOverlay(@TempDir Path projectDir) throws Exception {
        writeOverlayProject(projectDir);
        Map<Path, FileSnapshot> originals = new LinkedHashMap<>();
        snapshotTree(projectDir.resolve("src"), originals);
        Path lockFile = projectDir.resolve("gradle/allinmc-loom.fabric-mapping.lock");
        assertFalse(Files.exists(lockFile), "覆盖层项目不得预置正式映射锁");
        BuildResult update = runner(projectDir, UPDATE_TASK).build();
        assertSucceeded(update, UPDATE_TASK);
        assertNull(update.task(":loomFabricPrepare"), "显式更新锁不应准备游戏构件");
        assertNull(update.task(":loomResolveSources"), "显式更新锁不应解析源覆盖层");
        assertTrue(Files.isRegularFile(lockFile), "显式更新应生成正式映射锁");
        byte[] lockBytes = Files.readAllBytes(lockFile);
        FileTime lockTime = Files.getLastModifiedTime(lockFile);
        String mappingSha256 = assertOfficialLock(readObject(lockFile));

        GradleRunner buildRunner = runner(projectDir, ":loomBuildFabric");
        List<String> arguments = new ArrayList<>(buildRunner.getArguments());
        arguments.add("--rerun-tasks");
        buildRunner.withArguments(arguments);
        Path buildRoot = projectDir.resolve("build/allinmc-loom");
        Path fabricRoot = buildRoot.resolve("fabric");
        Path overlayRoot = buildRoot.resolve("sources");
        BuildResult firstBuild = buildRunner.build();
        long firstFinishedMillis = System.currentTimeMillis();
        assertTrue(firstBuild.getOutput().contains("Configuration cache entry stored."), "首跑应保存配置缓存");
        assertTrue(firstBuild.getOutput().contains("Isolated Projects is an incubating feature."),
                "正式构建应实际启用仍处于孵化阶段的项目隔离");
        assertOverlayBuildSucceeded(firstBuild, lockFile, lockBytes, lockTime);
        Path firstInvocation = onlyFile(fabricRoot, "compile.jar").getParent();
        Path firstOverlay = overlayRoot.resolve(firstInvocation.getFileName());
        OverlayBuildEvidence first = assertOverlayInvocation(projectDir, firstInvocation, mappingSha256);
        snapshotTree(firstInvocation, originals);
        snapshotTree(firstOverlay, originals);
        snapshotTree(first.commitManifest().getParent(), originals);
        originals.put(first.publishedArtifact(), FileSnapshot.read(first.publishedArtifact()));

        awaitNextZipTick(firstFinishedMillis);
        BuildResult secondBuild = buildRunner.build();
        assertTrue(secondBuild.getOutput().contains("Configuration cache entry reused."), "二跑应复用配置缓存");
        assertOverlayBuildSucceeded(secondBuild, lockFile, lockBytes, lockTime);
        Path secondInvocation = findSecondInvocation(fabricRoot, firstInvocation);
        assertNotEquals(firstInvocation.getFileName(), secondInvocation.getFileName(), "两次构建必须使用不同的调用 ID");
        OverlayBuildEvidence second = assertOverlayInvocation(projectDir, secondInvocation, mappingSha256);
        assertNotEquals(first.commitManifest(), second.commitManifest(), "两次应分别提交自己的发布清单");
        assertEquals(first.sourcesIdentity(), second.sourcesIdentity(), "正式准备事实身份不得漂移");
        assertEquals(-1L, Files.mismatch(firstInvocation.resolve("sources/sources.json"),
                secondInvocation.resolve("sources/sources.json")), "两次准备记录的正式来源和构件事实必须一致");
        assertEquals(first.overlayIdentity(), second.overlayIdentity(), "相同源树的规范覆盖层身份不得漂移");
        assertEquals(-1L, Files.mismatch(firstOverlay.resolve("sources-manifest.json"),
                overlayRoot.resolve(secondInvocation.getFileName()).resolve("sources-manifest.json")),
                "同一源树应生成字节一致的覆盖层清单");
        assertEquals(first.compileSha256(), second.compileSha256(), "相同真实输入的 compile.jar 摘要应一致");
        assertEquals(first.remapSha256(), second.remapSha256(), "跨时刻执行的 remap.jar 摘要应一致");
        assertEquals(first.packageSha256(), second.packageSha256(), "跨时刻执行的 package.jar 摘要应一致");
        assertFilesUnchanged(projectDir, originals);

        // 此证据只覆盖构件构建与发布，不代表游戏运行或冒烟验收通过。
        System.out.println("FR-10B 正式 Overlay 双跑：首跑 CC=保存、任务=SUCCESS、发布=COMMITTED；"
                + "二跑 CC=复用、任务=SUCCESS、发布=COMMITTED；相同 SHA-256：映射=" + mappingSha256
                + "，准备事实=" + first.sourcesIdentity() + "，Overlay=" + first.overlayIdentity()
                + "，compile=" + first.compileSha256() + "，remap=" + first.remapSha256()
                + "，package/发布对象=" + first.packageSha256());
    }

    private static void assertOverlayBuildSucceeded(BuildResult build, Path lockFile, byte[] lockBytes, FileTime lockTime)
            throws IOException {
        assertSucceeded(build, ":loomResolveSources");
        for (String task : BUILD_TASKS) {
            assertSucceeded(build, task);
        }
        assertNull(build.task(UPDATE_TASK), "正式构建不能调度映射锁更新");
        assertNull(build.task(":loomUpdateLock"), "正式构建不能调度旧映射锁更新");
        assertArrayEquals(lockBytes, Files.readAllBytes(lockFile), "覆盖层构建不得改写正式映射锁内容");
        assertEquals(lockTime, Files.getLastModifiedTime(lockFile), "覆盖层构建不得重写同内容的正式映射锁");
        assertFalse(Files.exists(lockFile.resolveSibling("allinmc-loom.lock")), "正式构建不得生成旧映射锁");
    }

    private static Path findSecondInvocation(Path fabricRoot, Path firstInvocation) throws IOException {
        try (var paths = Files.list(fabricRoot)) {
            List<Path> invocations = paths.filter(path -> Files.isRegularFile(path.resolve("compile.jar"))).toList();
            assertEquals(2, invocations.size(), "首跑与二跑应各自产生并保留 compile.jar");
            assertTrue(invocations.contains(firstInvocation), "二跑后必须保留首跑工作区");
            return invocations.stream().filter(path -> !path.equals(firstInvocation)).findFirst().orElseThrow();
        }
    }

    private static OverlayBuildEvidence assertOverlayInvocation(Path projectDir, Path invocation, String mappingSha256)
            throws IOException, NoSuchAlgorithmException {
        Path buildRoot = projectDir.resolve("build/allinmc-loom");
        Path overlayWorkspace = buildRoot.resolve("sources").resolve(invocation.getFileName());
        String overlaySha256 = assertOverlayManifest(readObject(overlayWorkspace.resolve("sources-manifest.json")));
        String overlayIdentity = "overlay:sha256:" + overlaySha256;
        Path prepared = invocation.resolve("sources");
        Map<?, ?> sources = readObject(prepared.resolve("sources.json"));
        String sourcesIdentity = assertOfficialSources(sources, mappingSha256);
        assertPreparedArtifacts(prepared, sources, mappingSha256);

        Path metadata = projectDir.resolve("src/shared/fabric.mod.json");
        Path resource = projectDir.resolve("src/target/overlay-marker.txt");
        Path compileJar = invocation.resolve("compile.jar");
        Attributes compile = assertJava21Jar(compileJar);
        assertEquals(overlaySha256, compile.getValue("AllinMC-Overlay-Manifest-Sha256"), "编译应消费同次调用的覆盖层清单");
        assertOverlayResources(compileJar, metadata, resource);
        String compileSha256 = sha256(compileJar);
        Path remapJar = invocation.resolve("remap.jar");
        String remapSha256 = sha256(remapJar);
        assertOfficialRemap(readObject(invocation.resolve("remap-result.json")), mappingSha256,
                compileSha256, remapSha256, Files.size(remapJar));
        assertOverlayResources(remapJar, metadata, resource);

        Path packageJar = invocation.resolve("package.jar");
        Attributes attributes = assertJava21Jar(packageJar);
        assertOverlayResources(packageJar, metadata, resource);
        assertEquals("intermediary", attributes.getValue("AllinMC-Namespace"), "覆盖层构件应记录目标命名空间");
        assertEquals("tiny-v2-sha256:" + mappingSha256, attributes.getValue("AllinMC-Mapping-Identity"),
                "覆盖层构件应绑定正式 Tiny 映射摘要");
        assertEquals(sourcesIdentity, attributes.getValue("AllinMC-Prepared-Sources-Sha256"),
                "覆盖层构件应绑定同次调用的官方准备事实");
        assertEquals(overlayIdentity, attributes.getValue("AllinMC-Overlay-Identity"), "打包应绑定规范覆盖层摘要");
        assertEquals("remap-sha256:" + remapSha256, attributes.getValue("AllinMC-Remap-Identity"), "打包应绑定实际重映射归档");
        String packageSha256 = sha256(packageJar);
        Path manifest = assertCommitted(invocation, packageSha256, mappingSha256, sourcesIdentity);
        Path publicationRoot = buildRoot.resolve("fabric-published");
        assertEquals(publicationRoot.resolve("manifests").resolve(invocation.getFileName()), manifest.getParent(),
                "应在本次调用目录下提交发布清单");
        Map<?, ?> committed = readObject(manifest);
        Map<?, ?> summary = readObject(manifest.resolveSibling(committed.get("target") + ".fabric-summary.json"));
        assertEquals(overlayIdentity, summary.get("overlayIdentity"), "发布摘要应传递同一规范覆盖层身份");
        Map<?, ?> artifact = assertInstanceOf(Map.class, committed.get("artifact"), "清单应引用已发布对象");
        Path relativePath = Path.of(assertInstanceOf(String.class, artifact.get("relativePath"), "应记录发布对象相对路径"));
        Path publishedArtifact = publicationRoot.resolve(relativePath).normalize();
        assertTrue(!relativePath.isAbsolute() && publishedArtifact.startsWith(publicationRoot), "发布对象必须位于发布根下");
        assertEquals(packageSha256, artifact.get("sha256"), "清单应绑定实际打包构件摘要");
        assertEquals(-1L, Files.mismatch(packageJar, publishedArtifact), "最终发布对象必须与本次打包构件字节相同");
        return new OverlayBuildEvidence(sourcesIdentity, overlayIdentity, compileSha256, remapSha256, packageSha256,
                manifest, publishedArtifact);
    }

    private static String assertOverlayManifest(Map<?, ?> overlay) {
        assertEquals("fabric-1.21.11", overlay.get("targetId"), "覆盖层清单应绑定真实目标");
        assertEquals("1.21.11", overlay.get("minecraftVersion"), "覆盖层清单应绑定精确游戏版本");
        assertEquals("fabric", overlay.get("loader"), "覆盖层清单应绑定 Fabric");
        List<?> selected = assertInstanceOf(List.class, overlay.get("selected"), "应记录覆盖层选中文件");
        List<?> shadowed = assertInstanceOf(List.class, overlay.get("shadowed"), "应记录被覆盖的低层文件");
        assertTrue(selected.stream().anyMatch(entry -> entry instanceof Map<?, ?> record
                && "example/OfficialInputsMod.java".equals(record.get("logicalPath"))
                && "target".equals(record.get("layer"))), "编译视图应选择目标层的官方 API 源码");
        assertTrue(shadowed.stream().anyMatch(entry -> entry instanceof Map<?, ?> record
                && "example/OfficialInputsMod.java".equals(record.get("logicalPath"))
                && "shared".equals(record.get("layer"))), "无法编译的 shared 同路径源码必须被覆盖");
        return assertDigest(overlay.get("contentSha256"), 64, "规范覆盖层内容");
    }

    private static void assertPreparedArtifacts(Path prepared, Map<?, ?> sources, String mappingSha256)
            throws IOException, NoSuchAlgorithmException {
        assertEquals(mappingSha256, sha256(prepared.resolve("mappings.tiny")), "准备的 Tiny 文件实际摘要应匹配正式锁");
        List<?> artifacts = assertInstanceOf(List.class, sources.get("artifacts"), "应列出真实编译输入");
        for (Object item : artifacts) {
            Map<?, ?> artifact = assertInstanceOf(Map.class, item, "应记录真实编译输入事实");
            String name = assertInstanceOf(String.class, artifact.get("fileName"), "应记录编译输入文件名");
            assertTrue(name.length() == 7 && name.endsWith(".jar")
                            && name.substring(0, 3).chars().allMatch(digit -> digit >= '0' && digit <= '9'),
                    "classpath 事实应使用本次准备目录内的 JAR 文件名");
            Path jar = prepared.resolve("classpath").resolve(name);
            Number length = assertInstanceOf(Number.class, artifact.get("length"), "应记录编译输入长度");
            assertEquals(length.longValue(), Files.size(jar), "实际编译输入长度应匹配准备事实：" + name);
            assertEquals(artifact.get("sha256"), sha256(jar), "实际编译输入摘要应匹配准备事实：" + name);
        }
    }

    private static void assertOfficialRemap(
            Map<?, ?> remap, String mappingSha256, String compileSha256, String remapSha256, long outputSize) {
        assertEquals("COMPLETED", remap.get("status"), "覆盖层产物必须完成真实重映射");
        assertEquals("PROCESS", remap.get("isolation"), "覆盖层产物必须通过独立 Worker 重映射");
        assertEquals("intermediary", remap.get("namespace"), "覆盖层产物应重映射到目标命名空间");
        assertEquals("tiny-remapper:0.15.0|mapping-io:0.7.1", remap.get("toolchainIdentity"), "应使用既定重映射工具链");
        assertEquals(mappingSha256, remap.get("mappingSha256"), "覆盖层产物应使用正式锁定映射");
        assertEquals(compileSha256, remap.get("inputSha256"), "重映射结果应绑定本次实际编译归档");
        assertEquals(remapSha256, remap.get("outputSha256"), "重映射结果摘要应绑定实际归档");
        Number recordedSize = assertInstanceOf(Number.class, remap.get("outputSize"), "应记录重映射归档长度");
        assertEquals(outputSize, recordedSize.longValue(), "重映射结果长度应与实际归档一致");
    }

    private static void writeOverlayProject(Path projectDir) throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'fabric-official-overlay-acceptance'\n");
        Files.writeString(projectDir.resolve("gradle.properties"), FabricTestToolchain.jdk21ToolchainGradleProperties());
        Files.writeString(projectDir.resolve("build.gradle"), """
                plugins { id 'cn.allinmc.loom' }
                loom {
                    minecraft { version = '1.21.11' }
                    loaders { fabric() }
                    sources {
                        versionFamily = '1.21'
                        targetId = 'fabric-1.21.11'
                        shared('src/shared')
                        target('fabric-1.21.11', 'src/target')
                    }
                    fabricBuild {
                        enabled = true
                        mode = 'real'
                        targetNamespace = 'intermediary'
                        compilerRelease = 21
                    }
                }
                """ + FabricTestToolchain.offlineDependenciesScript());
        Path shared = Files.createDirectories(projectDir.resolve("src/shared/example"));
        Path target = Files.createDirectories(projectDir.resolve("src/target/example"));
        Files.writeString(shared.resolve("OfficialInputsMod.java"), """
                package example;

                public final class OfficialInputsMod {
                    private MustNeverCompileSharedSource missing;
                }
                """);
        Files.writeString(target.resolve("OfficialInputsMod.java"), """
                package example;

                import net.fabricmc.api.ModInitializer;
                import net.minecraft.client.main.Main;

                public final class OfficialInputsMod implements ModInitializer {
                    @Override
                    public void onInitialize() {
                    }

                    public Class<?> clientEntrypointType() {
                        return Main.class;
                    }
                }
                """);
        Files.writeString(projectDir.resolve("src/shared/fabric.mod.json"), """
                {
                    "schemaVersion": 1,
                    "id": "official_overlay_acceptance",
                    "version": "1.0.0",
                    "environment": "*",
                    "entrypoints": { "main": ["example.OfficialInputsMod"] },
                    "depends": {
                        "fabricloader": ">=0.20.1",
                        "minecraft": "1.21.11",
                        "java": ">=21"
                    }
                }
                """);
        Files.writeString(projectDir.resolve("src/shared/overlay-marker.txt"), "shared resource must not win\n");
        Files.writeString(projectDir.resolve("src/target/overlay-marker.txt"), "target resource selected\n");
    }

    private static void assertOverlayResources(Path artifact, Path metadata, Path resource) throws IOException {
        try (JarFile jar = new JarFile(artifact.toFile())) {
            for (Path source : List.of(metadata, resource)) {
                String name = source.getFileName().toString();
                var entry = jar.getJarEntry(name);
                assertNotNull(entry, "构件应保留已选择的资源：" + name);
                assertEquals(1L, jar.stream().filter(candidate -> name.equals(candidate.getName())).count(),
                        "构件必须只包含单一资源条目：" + name);
                try (var input = jar.getInputStream(entry)) {
                    assertArrayEquals(Files.readAllBytes(source), input.readAllBytes(), "资源内容应来自选中的源文件：" + name);
                }
            }
            assertNull(jar.getJarEntry("example/OfficialInputsMod.java"), "构件不得混入 Java 源文件");
        }
    }

    private static void writeProject(Path projectDir) throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'fabric-official-acceptance'\n");
        Files.writeString(projectDir.resolve("gradle.properties"), FabricTestToolchain.jdk21ToolchainGradleProperties());
        Files.writeString(projectDir.resolve("build.gradle"), """
                plugins { id 'cn.allinmc.loom' }
                loom {
                    minecraft { version = '1.21.11' }
                    loaders { fabric() }
                    fabricBuild {
                        enabled = true
                        mode = 'real'
                        targetNamespace = 'intermediary'
                        compilerRelease = 21
                        sourceRoots = ['src/main/java']
                    }
                }
                """ + FabricTestToolchain.offlineDependenciesScript());
        Path source = Files.createDirectories(projectDir.resolve("src/main/java/example"));
        Files.writeString(source.resolve("OfficialInputsMod.java"), """
                package example;

                import net.fabricmc.api.ModInitializer;
                import net.minecraft.client.main.Main;

                public final class OfficialInputsMod implements ModInitializer {
                    @Override
                    public void onInitialize() {
                    }

                    public Class<?> clientEntrypointType() {
                        return Main.class;
                    }
                }
                """);
    }

    private static GradleRunner runner(Path projectDir, String task) {
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(task, "--configuration-cache", "--no-build-cache", "--console=plain",
                        "-Dorg.gradle.unsafe.isolated-projects=true");
    }

    private static void assertSucceeded(BuildResult result, String taskPath) {
        BuildTask task = result.task(taskPath);
        assertNotNull(task, () -> "应执行任务 " + taskPath + "，输出：\n" + result.getOutput());
        assertEquals(TaskOutcome.SUCCESS, task.getOutcome(), "任务必须实际成功执行：" + taskPath);
    }

    private static String assertOfficialLock(Map<?, ?> lock) {
        assertEquals(2, lock.get("schemaVersion"), "应使用正式映射锁格式");
        assertEquals("1.21.11", lock.get("minecraftVersion"), "锁应绑定精确 Minecraft 版本");
        assertEquals("0.20.1", lock.get("loaderVersion"), "锁应绑定精确 Fabric Loader 版本");
        assertEquals(MAPPING_COORDINATE, lock.get("coordinate"), "锁应绑定官方 Intermediary 坐标");
        assertEquals(List.of("official", "intermediary"), lock.get("transformationPath"), "锁应记录实际转换路径");
        assertEquals("https://meta.fabricmc.net/v2/versions/intermediary/1.21.11", lock.get("metaUri"),
                "锁应记录 Fabric Meta 官方源");
        String archiveUri = "https://maven.fabricmc.net/net/fabricmc/intermediary/1.21.11/intermediary-1.21.11-v2.jar";
        assertEquals(archiveUri, lock.get("archiveUri"), "锁应记录 Fabric Maven 官方归档");
        assertEquals(archiveUri + ".sha256", lock.get("sidecarUri"), "锁应记录官方归档校验来源");
        assertDigest(lock.get("archiveSha256"), 64, "映射归档");
        return assertDigest(lock.get("mappingSha256"), 64, "Tiny 映射");
    }

    private static String assertOfficialSources(Map<?, ?> sources, String mappingSha256) {
        assertEquals("1.21.11", sources.get("minecraftVersion"), "应准备精确的 Minecraft 版本");
        assertEquals("0.20.1", sources.get("loaderVersion"), "应准备精确的 Fabric Loader 版本");
        assertEquals(MAPPING_COORDINATE, sources.get("mappingCoordinate"), "来源事实应绑定 Intermediary 坐标");
        assertEquals(mappingSha256, sources.get("mappingSha256"), "来源事实应证明重放了正式锁中的映射");
        assertEquals("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json", sources.get("manifestSource"),
                "应记录正式 Mojang manifest 来源");
        assertMetadata(sources.get("versionMetadata"), "piston-meta.mojang.com");
        assertMetadata(sources.get("fabricMetadata"), "meta.fabricmc.net");
        List<?> artifacts = assertInstanceOf(List.class, sources.get("artifacts"), "应记录已校验的编译输入");
        assertTrue(artifacts.size() >= 2, "编译输入必须包含官方 client 和 Fabric Loader");
        Map<?, ?> client = assertArtifact(artifacts.get(0), "com.mojang:minecraft:1.21.11:client");
        assertHost(client.get("source"), "piston-data.mojang.com");
        Map<?, ?> loader = assertArtifact(artifacts.get(1), "net.fabricmc:fabric-loader:0.20.1");
        assertHost(loader.get("source"), "maven.fabricmc.net");
        assertEquals(loader.get("source") + ".sha256", sources.get("loaderChecksumSource"),
                "应记录 Loader 构件的官方校验来源");
        return assertDigest(sources.get("identity"), 64, "官方准备事实");
    }

    private static void assertMetadata(Object metadata, String host) {
        Map<?, ?> document = assertInstanceOf(Map.class, metadata, "应记录官方元数据文件");
        assertHost(document.get("source"), host);
        assertDigest(document.get("sha256"), 64, "官方元数据");
    }

    private static void assertHost(Object source, String host) {
        URI uri = URI.create(assertInstanceOf(String.class, source, "应记录来源地址"));
        assertEquals("https", uri.getScheme(), "官方来源必须使用 HTTPS");
        assertEquals(host, uri.getHost(), "应记录预期的官方来源");
    }

    private static Map<?, ?> assertArtifact(Object artifact, String coordinate) {
        Map<?, ?> record = assertInstanceOf(Map.class, artifact, "应记录官方构件事实");
        assertEquals(coordinate, record.get("coordinate"), "应记录精确构件坐标");
        assertDigest(record.get("sha256"), 64, coordinate);
        Number length = assertInstanceOf(Number.class, record.get("length"), "应记录已验证构件长度");
        assertTrue(length.longValue() > 0, "已验证的构件不能为空");
        return record;
    }

    private static Attributes assertJava21Jar(Path artifact) throws IOException {
        try (JarFile jar = new JarFile(artifact.toFile())) {
            var manifest = jar.getManifest();
            assertNotNull(manifest, "构件必须包含清单：" + artifact);
            Attributes attributes = manifest.getMainAttributes();
            assertEquals("21", attributes.getValue("AllinMC-Compiler-Release"), "应以 Java 21 为目标编译");
            assertEquals("21", attributes.getValue("AllinMC-Compiler-Worker-Java-Feature"), "编译 Worker 应实际使用 JDK 21");
            var classEntry = jar.getJarEntry(MOD_CLASS);
            assertNotNull(classEntry, "应包含实际编译的模组类：" + artifact);
            try (var input = new DataInputStream(jar.getInputStream(classEntry))) {
                assertEquals(0xcafebabe, input.readInt(), "模组条目必须是有效 Class 格式");
                assertEquals(0, input.readUnsignedShort(), "模组不应依赖 Java 预览功能");
                assertEquals(65, input.readUnsignedShort(), "模组字节码的主版本必须为 Java 21");
            }
            return attributes;
        }
    }

    private static void assertCommitted(
            Path invocation, Path packageJar, String mappingSha256, String sourcesIdentity)
            throws IOException, NoSuchAlgorithmException {
        assertCommitted(invocation, sha256(packageJar), mappingSha256, sourcesIdentity);
    }

    private static Path assertCommitted(
            Path invocation, String packageSha256, String mappingSha256, String sourcesIdentity) throws IOException {
        Map<?, ?> publish = readObject(onlyFile(invocation, "publish.json"));
        assertEquals("COMMITTED", publish.get("status"), "发布任务应返回 COMMITTED");
        assertEquals(packageSha256, publish.get("artifactSha256"), "发布结果应绑定同次调用的打包构件");
        Path manifest = Path.of(assertInstanceOf(String.class, publish.get("manifest"), "应记录已提交清单路径"));
        Map<?, ?> committed = readObject(manifest);
        assertEquals("COMMITTED", committed.get("status"), "实际发布清单应提交 COMMITTED");
        assertEquals(invocation.getFileName().toString(), committed.get("invocationId"), "清单应属于同一次构建调用");
        String target = assertInstanceOf(String.class, committed.get("target"), "已提交清单应记录目标");
        Map<?, ?> summary = readObject(manifest.resolveSibling(target + ".fabric-summary.json"));
        assertEquals("tiny-v2-sha256:" + mappingSha256, summary.get("mappingIdentity"),
                "发布摘要应绑定锁定的 Tiny 映射摘要");
        assertEquals("official-pinned-sources-sha256:" + sourcesIdentity, summary.get("provenanceIdentity"),
                "发布摘要应绑定同次调用的真实准备事实，而非本地预览来源");
        return manifest;
    }

    private static void awaitNextZipTick(long firstFinishedMillis) throws InterruptedException {
        // 首跑结束已晚于原始归档写入；只在尚未进入下一个 ZIP 两秒时间格时等待。
        long nextTickMillis = (Math.floorDiv(firstFinishedMillis, 2_000L) + 1L) * 2_000L;
        long waitStartedNanos = System.nanoTime();
        while (System.currentTimeMillis() < nextTickMillis) {
            assertTrue(System.nanoTime() - waitStartedNanos < TimeUnit.SECONDS.toNanos(5),
                    "墙钟未能在五秒内进入下一个 ZIP 两秒时间格");
            Thread.sleep(25);
        }
    }

    private static void snapshotTree(Path root, Map<Path, FileSnapshot> snapshots)
            throws IOException, NoSuchAlgorithmException {
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                snapshots.put(path, FileSnapshot.read(path));
            }
        }
    }

    private static void assertFilesUnchanged(Path projectDir, Map<Path, FileSnapshot> originals)
            throws IOException, NoSuchAlgorithmException {
        for (var entry : originals.entrySet()) {
            Path path = entry.getKey();
            assertTrue(Files.isRegularFile(path), () -> "应保留项目源文件和首跑产物：" + projectDir.relativize(path));
            assertEquals(entry.getValue(), FileSnapshot.read(path),
                    () -> "二跑不得改写项目源文件或首跑产物：" + projectDir.relativize(path));
        }
    }

    private static String sha256(Path path) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = new DigestInputStream(Files.newInputStream(path), digest)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static Path onlyFile(Path root, String name) throws IOException {
        try (var paths = Files.walk(root)) {
            List<Path> matches = paths.filter(path -> path.getFileName().toString().equals(name))
                    .filter(Files::isRegularFile)
                    .toList();
            assertEquals(1, matches.size(), () -> "应在 " + root + " 下找到唯一的 " + name + "，实际为：" + matches);
            return matches.get(0);
        }
    }

    private static Map<?, ?> readObject(Path path) throws IOException {
        return assertInstanceOf(Map.class, new JsonSlurper().parseText(Files.readString(path)),
                "应读取 JSON 对象：" + path);
    }

    private static String assertDigest(Object value, int digits, String label) {
        String digest = assertInstanceOf(String.class, value, "缺少摘要：" + label);
        assertTrue(digest.matches("[0-9a-f]{" + digits + "}"), "应记录小写十六进制摘要：" + label);
        return digest;
    }

    private record OverlayBuildEvidence(
            String sourcesIdentity, String overlayIdentity, String compileSha256, String remapSha256,
            String packageSha256, Path commitManifest, Path publishedArtifact) {
    }

    private record FileSnapshot(String sha256, FileTime modifiedTime) {
        private static FileSnapshot read(Path path) throws IOException, NoSuchAlgorithmException {
            return new FileSnapshot(FabricOfficialOnlineAcceptanceTest.sha256(path), Files.getLastModifiedTime(path));
        }
    }
}
