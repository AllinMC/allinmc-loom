package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import groovy.json.JsonOutput;
import groovy.json.JsonSlurper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

@DisplayName("FR-10B 正式 Fabric 任务链的离线 Overlay 合同")
class FabricOverlayPipelineTest {
    private static final String MOD_METADATA = """
            {
              "schemaVersion": 1,
              "id": "overlay_contract",
              "version": "1.0.0",
              "custom": { "preserved": "目标层原始内容" }
            }
            """;
    private static final List<String> DOWNSTREAM = List.of(
            ":loomFabricCompile", ":loomFabricRemap", ":loomFabricPackage", ":loomFabricPublish", ":loomBuildFabric");
    private static final String FORCED_PUBLISH_FAILURE = "TEST-OVERLAY-PUBLISH-FAILURE";

    @TempDir
    Path projectDir;

    @BeforeEach
    void writeProject() throws Exception {
        Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'fabric-overlay-contract'\n");
        Files.writeString(projectDir.resolve("gradle.properties"), FabricTestToolchain.jdk21ToolchainGradleProperties());
        writePreparedFixture();
        for (String layer : List.of("shared", "version", "loader", "target")) {
            Path root = Files.createDirectories(projectDir.resolve("src/" + layer));
            // 匹配的低层源码故意不可编译，证明不能把所有根直接送入编译器。
            String source = layer.equals("target")
                    ? "public class Example implements a.A { public void m() {} }\n"
                    : "这不是可编译的 Java：" + layer + "\n";
            Files.writeString(root.resolve("Example.java"), source);
            Path data = Files.createDirectories(root.resolve("data"));
            Files.writeString(data.resolve("selected.txt"), layer + "\n");
        }
        Files.writeString(projectDir.resolve("src/target/fabric.mod.json"), MOD_METADATA);
        Files.writeString(projectDir.resolve("build.gradle"), """
                plugins { id 'cn.allinmc.loom' }
                loom {
                    minecraft { version = '1.21.11' }
                    loaders { fabric() }
                    sources {
                        versionFamily = '1.21'
                        targetId = 'fabric-1.21.11'
                        shared('src/shared')
                        versioned('1.21', 'src/version')
                        versioned('1.20', 'src/unmatched-version')
                        loader('fabric', 'src/loader')
                        loader('forge', 'src/unmatched-loader')
                        target('fabric-1.21.11', 'src/target')
                        target('forge-1.21.11', 'src/unmatched-target')
                    }
                    fabricBuild {
                        enabled = true
                        mode = 'real'
                        compilerRelease = 21
                        targetNamespace = 'intermediary'
                    }
                }
                // 仅测试替换官方准备动作：合成报告不是公网来源验收或离线缓存能力。
                tasks.named('loomFabricPrepare') { setActions([]) }
                def fixtureFacts = layout.projectDirectory.file('fixture/sources.json')
                def fixtureClasspath = layout.projectDirectory.dir('fixture/classpath')
                def fixtureMappings = layout.projectDirectory.file('fixture/mappings.tiny')
                tasks.named('loomFabricCompile') {
                    preparedSources.set(fixtureFacts)
                    preparedClasspath.set(fixtureClasspath)
                }
                tasks.named('loomFabricRemap') {
                    preparedSources.set(fixtureFacts)
                    preparedClasspath.set(fixtureClasspath)
                    mappingFile.set(fixtureMappings)
                    toolchainClasspath.setFrom(configurations.fabricToolchain)
                }
                tasks.named('loomFabricPackage') { preparedSources.set(fixtureFacts) }
                tasks.named('loomFabricPublish') { preparedSources.set(fixtureFacts) }
                """ + FabricTestToolchain.offlineDependenciesScript());
    }

    @Test
    @DisplayName("未声明直接源根时正式构建只编译目标层并贯通资源、元数据和 Overlay 身份，项目隔离下复用配置缓存")
    void overlaySelectionReachesCommittedArtifactAndReusesCache() throws Exception {
        GradleRunner runner = runner("loomBuildFabric");
        BuildResult first = runner.build();
        assertTrue(first.getOutput().contains("Configuration cache entry stored."), "首跑应保存配置缓存");
        assertPipelineSucceeded(first);
        assertOverlayArtifacts();
        Object firstDigest = readObject(onlyFile("sources-manifest.json")).get("contentSha256");
        // 删除本测试自己的输出，验证缓存复用后会重新创建调用级产物。
        try (var paths = Files.walk(projectDir.resolve("build"))) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }

        // 改变选中内容强制复用缓存后的实际执行，而非仅观察已存在产物。
        Files.writeString(projectDir.resolve("src/target/data/selected.txt"), "target-after-cache\n");
        BuildResult second = runner.build();
        assertTrue(second.getOutput().contains("Configuration cache entry reused."), "二跑应复用配置缓存");
        assertPipelineSucceeded(second);
        assertOverlayArtifacts();
        assertFalse(firstDigest.equals(readObject(onlyFile("sources-manifest.json")).get("contentSha256")),
                "选中资源变化后应重新计算 Overlay 身份");
        assertNoLockUpdates(first);
        assertNoLockUpdates(second);
    }

    @Test
    @DisplayName("保留首跑产物时，配置缓存复用应在独立工作区重建且不改写已提交构件")
    void reusedConfigurationKeepsPreviousInvocationOutputs() throws Exception {
        GradleRunner runner = runner("loomBuildFabric");
        BuildResult first = runner.build();
        assertTrue(first.getOutput().contains("Configuration cache entry stored."), "首跑应保存配置缓存");
        assertPipelineSucceeded(first);
        assertNoLockUpdates(first);

        Path firstOverlay = onlyFile("sources-manifest.json");
        Path firstPublish = onlyFile("publish.json");
        String firstDigest = (String) readObject(firstOverlay).get("contentSha256");
        Path firstCommit = assertCommitted(firstPublish, "overlay:sha256:" + firstDigest);
        Path firstArtifact = publishedArtifact(firstCommit);
        assertEquals(sha256(firstPublish.resolveSibling("package.jar")), sha256(firstArtifact),
                "首跑发布对象应与打包构件一致");
        Map<Path, FileSnapshot> originals = new TreeMap<>();
        for (Path path : List.of(firstOverlay, firstOverlay.resolveSibling("selected/data/selected.txt"),
                firstPublish.resolveSibling("compile.jar"), firstPublish.resolveSibling("remap.jar"),
                firstPublish.resolveSibling("package.jar"), firstPublish, firstCommit,
                firstCommit.resolveSibling(readObject(firstCommit).get("target") + ".fabric-summary.json"), firstArtifact)) {
            originals.put(path, FileSnapshot.read(path));
        }

        // 只修改选中资源；保留首跑工作区、发布对象和配置缓存。
        Files.writeString(projectDir.resolve("src/target/data/selected.txt"), "target-with-previous-invocation\n");
        assertAll(
                () -> {
                    BuildResult second = runner.build();
                    assertTrue(second.getOutput().contains("Configuration cache entry reused."), "二跑应复用配置缓存");
                    assertPipelineSucceeded(second);
                    assertNoLockUpdates(second);

                    Path secondOverlay = otherInvocationFile(firstOverlay);
                    Path secondPublish = otherInvocationFile(firstPublish);
                    String secondDigest = (String) readObject(secondOverlay).get("contentSha256");
                    assertNotEquals(firstDigest, secondDigest, "修改选中资源后应生成新的 Overlay 摘要");
                    Path secondCommit = assertCommitted(secondPublish, "overlay:sha256:" + secondDigest);
                    assertNotEquals(firstCommit.getParent(), secondCommit.getParent(), "发布清单应使用独立调用目录");
                    Path secondArtifact = publishedArtifact(secondCommit);
                    assertNotEquals(firstArtifact, secondArtifact, "内容变化应发布另一个不可变对象");
                    assertEquals(sha256(secondPublish.resolveSibling("package.jar")), sha256(secondArtifact),
                            "二跑发布对象应与本次打包构件一致");
                    try (JarFile jar = new JarFile(secondArtifact.toFile())) {
                        assertSelectedEntries(jar);
                    }
                },
                () -> {
                    List<Path> changed = new ArrayList<>();
                    for (var entry : originals.entrySet()) {
                        Path path = entry.getKey();
                        if (!Files.isRegularFile(path) || !entry.getValue().equals(FileSnapshot.read(path))) {
                            changed.add(projectDir.relativize(path));
                        }
                    }
                    assertTrue(changed.isEmpty(), () -> "二跑不得改写或删除首跑产物：" + changed);
                });
    }

    @Test
    @DisplayName("跨 ZIP 时间粒度重复构建时，正式重映射与打包应产出相同字节")
    void formalRemapArchivesStayStableAcrossBuildTimes() throws Exception {
        GradleRunner runner = runner("loomBuildFabric", "--rerun-tasks");
        Path fixture = projectDir.resolve("fixture");
        Map<Path, FileSnapshot> originals = new TreeMap<>();
        for (String name : List.of("sources.json", "mappings.tiny", "classpath/000.jar", "classpath/001.jar")) {
            Path input = fixture.resolve(name);
            originals.put(input, FileSnapshot.read(input));
        }

        BuildResult first = runner.build();
        long firstFinishedMillis = System.currentTimeMillis();
        assertTrue(first.getOutput().contains("Configuration cache entry stored."), "首跑应保存配置缓存");
        assertPipelineSucceeded(first);
        assertNoLockUpdates(first);
        assertFilesUnchanged(originals);

        Path firstOverlay = onlyFile("sources-manifest.json");
        Path firstPublish = onlyFile("publish.json");
        Path firstWorkspace = firstPublish.getParent();
        String overlayIdentity = "overlay:sha256:" + readObject(firstOverlay).get("contentSha256");
        Path firstCommit = assertCommitted(firstPublish, overlayIdentity);
        Path firstArtifact = assertPublishedPackage(firstPublish, firstCommit);
        Path firstSummary = firstCommit.resolveSibling(readObject(firstCommit).get("target") + ".fabric-summary.json");
        for (Path path : List.of(firstOverlay, firstOverlay.resolveSibling("selected/Example.java"),
                firstOverlay.resolveSibling("selected/data/selected.txt"), firstOverlay.resolveSibling("selected/fabric.mod.json"),
                firstWorkspace.resolve("compile.jar"), firstWorkspace.resolve("remap.jar"),
                firstWorkspace.resolve("remap-result.json"), firstWorkspace.resolve("package.jar"), firstPublish,
                firstCommit, firstSummary, firstArtifact)) {
            originals.put(path, FileSnapshot.read(path));
        }

        awaitZipTimeAdvance(firstFinishedMillis);
        BuildResult second = runner.build();
        assertTrue(second.getOutput().contains("Configuration cache entry reused."), "二跑应复用配置缓存");
        assertPipelineSucceeded(second);
        assertNoLockUpdates(second);
        assertFilesUnchanged(originals);

        Path secondOverlay = otherInvocationFile(firstOverlay);
        Path secondPublish = otherInvocationFile(firstPublish);
        Path secondWorkspace = secondPublish.getParent();
        assertNotEquals(firstOverlay.getParent(), secondOverlay.getParent(), "两轮应使用独立的 Overlay 工作区");
        assertNotEquals(firstWorkspace, secondWorkspace, "两轮应使用独立的 Fabric 工作区");
        assertEquals(originals.get(firstOverlay).sha256(), sha256(secondOverlay), "相同输入应生成相同的 Overlay 清单");
        Path secondCommit = assertCommitted(secondPublish, overlayIdentity);
        assertNotEquals(firstCommit.getParent(), secondCommit.getParent(), "两轮应分别提交自己的发布清单");
        assertPublishedPackage(secondPublish, secondCommit);

        assertEquals(originals.get(firstWorkspace.resolve("compile.jar")).sha256(), sha256(secondWorkspace.resolve("compile.jar")),
                "相同的准备输入与选中源应生成相同的 compile.jar 字节");
        assertAll(
                () -> assertEquals(originals.get(firstWorkspace.resolve("remap.jar")).sha256(),
                        sha256(secondWorkspace.resolve("remap.jar")), "跨时刻执行的 remap.jar 应有相同的 SHA-256"),
                () -> assertEquals(originals.get(firstWorkspace.resolve("package.jar")).sha256(),
                        sha256(secondWorkspace.resolve("package.jar")), "跨时刻执行的 package.jar 应有相同的 SHA-256"));
    }

    @Test
    @DisplayName("同项目同目标的两次独立 Gradle 调用应同时到达发布，并各自提交可验证构件")
    void independentConcurrentInvocationsCommitSameTarget() throws Exception {
        Path gate = Files.createDirectory(projectDir.resolve("publish-rendezvous"));
        Files.writeString(projectDir.resolve("build.gradle"), publishRendezvousScript(), StandardOpenOption.APPEND);
        GradleRunner leftRunner = concurrentRunner(gate, "left");
        GradleRunner rightRunner = concurrentRunner(gate, "right");
        Path release = gate.resolve("release");
        Path publicationRoot = projectDir.resolve("build/allinmc-loom/fabric-published");

        try (var control = new LoomFixtureWorkerRendezvous()) {
            var leftRun = control.start("左侧 Fabric 调用", leftRunner, true);
            var rightRun = control.start("右侧 Fabric 调用", rightRunner, true);
            PublishArrival left;
            PublishArrival right;
            String overlayDigest;
            String artifactDigest;
            try {
                // 两个独立进程均停在原发布动作之前，才允许从空发布根继续。
                awaitBothAtPublish(control, gate);
                left = PublishArrival.read(gate, "left");
                right = PublishArrival.read(gate, "right");
                assertSeparateInvocations(left, right);
                assertTrue(Files.notExists(publicationRoot.resolve("objects"))
                        && Files.notExists(publicationRoot.resolve("manifests")), "同时放行前不应存在发布对象或清单");
                overlayDigest = overlayDigest(left);
                assertEquals(overlayDigest, overlayDigest(right), "相同输入应生成相同的 Overlay 摘要");
                artifactDigest = sha256(fabricWorkspace(left).resolve("package.jar"));
                assertEquals(artifactDigest, sha256(fabricWorkspace(right).resolve("package.jar")),
                        "两次实际打包应生成相同的构件字节");
            } finally {
                Files.createFile(release);
            }

            for (BuildResult result : List.of(leftRun.result(), rightRun.result())) {
                assertTrue(result.getOutput().contains("Configuration cache entry stored."), "两个独立调用应各自保存配置缓存");
                assertPipelineSucceeded(result);
                assertNoLockUpdates(result);
            }
            assertEquals(2, filesNamed("sources-manifest.json").size(), "应保留两份独立的 Overlay 清单");
            assertEquals(2, filesNamed("publish.json").size(), "应保留两份独立的发布结果");
            String overlayIdentity = "overlay:sha256:" + overlayDigest;
            Path leftCommit = assertConcurrentCommit(left, overlayIdentity);
            Path rightCommit = assertConcurrentCommit(right, overlayIdentity);
            assertNotEquals(leftCommit, rightCommit, "独立调用不得覆盖同一发布清单");
            Path leftArtifact = publishedArtifact(leftCommit);
            Path rightArtifact = publishedArtifact(rightCommit);
            for (Path artifact : List.of(leftArtifact, rightArtifact)) {
                assertEquals(artifactDigest, sha256(artifact), "两个发布清单均应引用完整且匹配的构件");
                try (JarFile jar = new JarFile(artifact.toFile())) {
                    assertSelectedEntries(jar);
                }
            }
            assertPublicationStorage(publicationRoot, leftCommit, rightCommit, leftArtifact, rightArtifact, artifactDigest);
        }
    }

    @Test
    @DisplayName("同目标并发中一侧在发布前失败时，仍在会合点的另一侧应独立提交")
    void concurrentPublishFailureDoesNotBlockPeer() throws Exception {
        Path gate = Files.createDirectory(projectDir.resolve("publish-rendezvous"));
        Files.writeString(projectDir.resolve("build.gradle"), publishRendezvousScript(), StandardOpenOption.APPEND);
        GradleRunner failingRunner = concurrentRunner(gate, "left", true);
        GradleRunner healthyRunner = concurrentRunner(gate, "right");
        Path publicationRoot = projectDir.resolve("build/allinmc-loom/fabric-published");

        try (var control = new LoomFixtureWorkerRendezvous()) {
            var failingRun = control.start("故障 Fabric 调用", failingRunner, false);
            var healthyRun = control.start("健康 Fabric 调用", healthyRunner, true);
            PublishArrival failing;
            PublishArrival healthy;
            FileSnapshot healthyPackage;
            String healthyOverlay;
            try {
                awaitBothAtPublish(control, gate);
                failing = PublishArrival.read(gate, "left");
                healthy = PublishArrival.read(gate, "right");
                assertSeparateInvocations(failing, healthy);
                healthyOverlay = overlayDigest(healthy);
                Path packageJar = fabricWorkspace(healthy).resolve("package.jar");
                healthyPackage = FileSnapshot.read(packageJar);

                // 只放行故障侧，拿到失败结果后才允许健康侧真正发布。
                Files.createFile(gate.resolve("left.release"));
                assertForcedPublishFailure(failingRun.result());
                assertFalse(healthyRun.future().isDone(), "故障侧退出时健康调用仍应留在发布会合点");
                assertEquals(healthyPackage, FileSnapshot.read(packageJar), "故障侧不得删除或改写健康侧打包产物");
                assertTrue(filesNamed("publish.json").isEmpty(), "失败和仍在等待的调用都不得写成功发布结果");
                assertTrue(Files.notExists(publicationRoot.resolve("objects"))
                        && Files.notExists(publicationRoot.resolve("manifests")), "健康侧放行前不得有发布对象或清单");
            } finally {
                Files.createFile(gate.resolve("release"));
            }

            BuildResult success = healthyRun.result();
            assertTrue(success.getOutput().contains("Configuration cache entry stored."), "健康调用应保存独立配置缓存");
            assertPipelineSucceeded(success);
            assertNoLockUpdates(success);
            Path commit = assertConcurrentCommit(healthy, "overlay:sha256:" + healthyOverlay);
            Path artifact = publishedArtifact(commit);
            assertEquals(healthyPackage.sha256(), sha256(artifact), "健康侧应发布自己在会合前生成的构件");
            try (JarFile jar = new JarFile(artifact.toFile())) {
                assertSelectedEntries(jar);
            }
            assertEquals(fabricWorkspace(healthy).resolve("publish.json"), onlyFile("publish.json"),
                    "仅健康调用可以留下成功发布结果");
            assertTrue(Files.notExists(publicationRoot.resolve("manifests").resolve(failing.invocationId())),
                    "故障侧不得留下发布清单");
            assertTrue(Files.notExists(publicationRoot.resolve("invocations").resolve(failing.invocationId())),
                    "发布前失败不得认领故障侧的发布对象目录");
        }
    }

    @Test
    @DisplayName("匹配层出现多个 Fabric 元数据候选时应在准备前失败，不能编译或提交发布清单")
    void metadataCollisionStopsPreparationAndPublication() throws Exception {
        Files.writeString(projectDir.resolve("src/shared/fabric.mod.json"), "{\"id\":\"lower_candidate\"}\n");
        BuildResult failure = runner("loomBuildFabric").buildAndFail();

        assertTrue(failure.getOutput().contains("AICL-OVERLAY-METADATA-COLLISION"),
                () -> "应报告 Overlay 元数据冲突，而非编译空输入或网络错误：\n" + failure.getOutput());
        assertNotNull(failure.task(":loomResolveSources"), "正式构建应先解析 Overlay");
        assertEquals(TaskOutcome.FAILED, failure.task(":loomResolveSources").getOutcome(), "冲突应由 Overlay 解析失败");
        assertNull(failure.task(":loomFabricPrepare"), "Overlay 冲突不得进入官方准备任务");
        for (String task : DOWNSTREAM) {
            assertNull(failure.task(task), "Overlay 冲突不得运行下游任务 " + task);
        }
        assertTrue(filesNamed("compile.jar").isEmpty(), "失败不得生成编译产物");
        assertTrue(filesNamed("publish.json").isEmpty(), "失败不得生成成功发布报告");
        assertFalse(Files.exists(projectDir.resolve("build/allinmc-loom/fabric-published")), "失败不得提交不可变发布清单");
        assertNoLockUpdates(failure);
    }

    @Test
    @DisplayName("显式非空直接源根应绕过冲突 Overlay，构件和发布均绑定实际编译摘要")
    void explicitSourceRootsBypassOverlay() throws Exception {
        Files.writeString(projectDir.resolve("src/shared/fabric.mod.json"), "{\"id\":\"unused_collision\"}\n");
        Path direct = Files.createDirectories(projectDir.resolve("direct"));
        Files.writeString(direct.resolve("Direct.java"), "public class Direct implements a.A { public void m() {} }\n");
        Files.writeString(projectDir.resolve("build.gradle"),
                "\nloom.fabricBuild.sourceRoots = ['direct']\n", java.nio.file.StandardOpenOption.APPEND);

        BuildResult result = runner("loomBuildFabric").build();
        assertNull(result.task(":loomResolveSources"), "显式非空源根不得调度 Overlay");
        for (String task : DOWNSTREAM) {
            assertNotNull(result.task(task), "直接源根仍应执行正式任务链 " + task);
            assertEquals(TaskOutcome.SUCCESS, result.task(task).getOutcome(), "直接源根应成功执行 " + task);
        }
        assertTrue(filesNamed("sources-manifest.json").isEmpty(), "直接源根不得生成 Overlay manifest");
        Path compileJar = onlyFile("compile.jar");
        String compileDigest = sha256(compileJar);
        try (JarFile jar = new JarFile(compileJar.toFile())) {
            assertNotNull(jar.getJarEntry("Direct.class"), "直接声明的源码应被编译");
            assertNull(jar.getJarEntry("Example.class"), "Overlay 源码不得混入直接编译");
            assertNull(jar.getManifest().getMainAttributes().getValue("AllinMC-Overlay-Manifest-Sha256"),
                    "直接编译不得伪装为 Overlay 审计输入");
        }

        Path packageJar = onlyFile("package.jar");
        String directIdentity = "source-roots:compiled-sha256:" + compileDigest;
        try (JarFile jar = new JarFile(packageJar.toFile())) {
            var attributes = jar.getManifest().getMainAttributes();
            assertEquals("compile-sha256:" + compileDigest, attributes.getValue("AllinMC-Compile-Identity"),
                    "正式包的编译身份应绑定实际编译构件");
            assertEquals(directIdentity, attributes.getValue("AllinMC-Overlay-Identity"),
                    "直接根身份应包含实际 compile.jar 的完整 SHA-256");
            assertNotNull(jar.getJarEntry("Direct.class"), "直接根类应进入最终包");
            for (String entry : List.of("Example.class", "data/selected.txt", "fabric.mod.json")) {
                assertNull(jar.getJarEntry(entry), "Overlay 类、资源和元数据不得混入直接根构件：" + entry);
            }
        }
        Path commit = assertCommitted(onlyFile("publish.json"), directIdentity);
        Path published = publishedArtifact(commit);
        var publishedFacts = (Map<?, ?>) readObject(commit).get("artifact");
        assertEquals(sha256(published), publishedFacts.get("sha256"), "已提交清单应绑定发布对象的实际 SHA-256");
        assertEquals(-1L, Files.mismatch(packageJar, published), "发布对象应与已核验的直接根打包构件逐字节一致");
        assertNoLockUpdates(result);
    }

    private void assertOverlayArtifacts() throws Exception {
        Path manifest = onlyFile("sources-manifest.json");
        Map<?, ?> facts = readObject(manifest);
        Object digest = facts.get("contentSha256");
        assertTrue(digest instanceof String && ((String) digest).matches("[0-9a-f]{64}"), "Overlay manifest 应含正文摘要");
        String identity = "overlay:sha256:" + digest;
        assertFalse(Files.readString(manifest).contains(projectDir.toString()), "Overlay manifest 不得泄漏机器路径");
        try (JarFile jar = new JarFile(onlyFile("compile.jar").toFile())) {
            var attributes = jar.getManifest().getMainAttributes();
            assertEquals("21", attributes.getValue("AllinMC-Compiler-Release"), "应使用 Java 21 release");
            assertEquals("21", attributes.getValue("AllinMC-Compiler-Worker-Java-Feature"), "编译 Worker 应使用 Java 21");
            assertEquals(digest, attributes.getValue("AllinMC-Overlay-Manifest-Sha256"), "编译审计应绑定同一 Overlay 摘要");
            assertSelectedEntries(jar);
        }
        try (JarFile jar = new JarFile(onlyFile("package.jar").toFile())) {
            assertEquals(identity, jar.getManifest().getMainAttributes().getValue("AllinMC-Overlay-Identity"),
                    "正式 package 应绑定同一 Overlay 身份");
            assertSelectedEntries(jar);
        }
        assertCommitted(identity);
        for (String layer : List.of("shared", "version", "loader")) {
            assertEquals("这不是可编译的 Java：" + layer + "\n",
                    Files.readString(projectDir.resolve("src/" + layer + "/Example.java")), "低层源树不得被修改");
        }
        assertEquals(MOD_METADATA, Files.readString(projectDir.resolve("src/target/fabric.mod.json")), "原始元数据不得被修改");
    }

    private void assertSelectedEntries(JarFile jar) throws IOException {
        assertNotNull(jar.getJarEntry("Example.class"), "只有可编译的目标层同名源码应进入产物");
        assertNull(jar.getJarEntry("a/A.class"), "已验证官方类路径不得混入模组产物");
        assertNull(jar.getJarEntry("b/B.class"), "重映射依赖不得混入模组产物");
        JarEntry resource = jar.getJarEntry("data/selected.txt");
        assertNotNull(resource, "应保留选中资源的逻辑路径");
        try (var input = jar.getInputStream(resource)) {
            assertArrayEquals(Files.readAllBytes(projectDir.resolve("src/target/data/selected.txt")), input.readAllBytes(),
                    "同名资源只能保留目标层原始字节");
        }
        assertEquals(1L, jar.stream().filter(entry -> entry.getName().equals("data/selected.txt")).count(), "不得重复打入同名资源");
        assertEquals(1L, jar.stream().filter(entry -> entry.getName().equals("fabric.mod.json")).count(), "元数据只能有一份");
        JarEntry metadata = jar.getJarEntry("fabric.mod.json");
        assertNotNull(metadata, "单份 Fabric 元数据应进入产物");
        try (var input = jar.getInputStream(metadata)) {
            assertArrayEquals(MOD_METADATA.getBytes(StandardCharsets.UTF_8), input.readAllBytes(), "不得重写或隐式合并元数据");
        }
        assertNull(jar.getJarEntry("Example.java"), "源文件不得作为资源写入产物");
    }

    private void assertCommitted(String overlayIdentity) throws Exception {
        assertCommitted(onlyFile("publish.json"), overlayIdentity);
    }

    private Path assertCommitted(Path publishFile, String overlayIdentity) throws Exception {
        Map<?, ?> publish = readObject(publishFile);
        assertEquals("COMMITTED", publish.get("status"), "正式链应提交不可变产物");
        assertEquals(sha256(publishFile.resolveSibling("package.jar")), publish.get("artifactSha256"),
                "发布应绑定本次 package 字节");
        Path manifest = Path.of((String) publish.get("manifest"));
        Map<?, ?> committed = readObject(manifest);
        assertEquals("COMMITTED", committed.get("status"), "实际发布清单应提交成功");
        Path summaryFile = manifest.resolveSibling(committed.get("target") + ".fabric-summary.json");
        Map<?, ?> summary = readObject(summaryFile);
        assertEquals(overlayIdentity, summary.get("overlayIdentity"), "2F 发布摘要必须绑定 package 的 Overlay 身份");
        return manifest;
    }

    private Path publishedArtifact(Path manifest) throws IOException {
        var artifact = (Map<?, ?>) readObject(manifest).get("artifact");
        return projectDir.resolve("build/allinmc-loom/fabric-published").resolve((String) artifact.get("relativePath"));
    }

    private Path assertPublishedPackage(Path publishFile, Path commit) throws Exception {
        Path artifact = publishedArtifact(commit);
        String artifactSha256 = sha256(artifact);
        var artifactFacts = (Map<?, ?>) readObject(commit).get("artifact");
        assertEquals(artifactSha256, artifactFacts.get("sha256"), "提交清单应绑定已发布对象的实际摘要");
        assertEquals(sha256(publishFile.resolveSibling("package.jar")), artifactSha256,
                "已发布对象应与本次打包构件的实际字节一致");
        try (JarFile jar = new JarFile(artifact.toFile())) {
            assertSelectedEntries(jar);
        }
        return artifact;
    }

    private static void awaitZipTimeAdvance(long firstFinishedMillis) throws InterruptedException {
        // 至少跨过完整的两秒 ZIP 时间粒度；墙钟回拨时用单调时钟限制等待。
        long earliestStartMillis = firstFinishedMillis + 2_000L;
        long waitStartedNanos = System.nanoTime();
        while (System.currentTimeMillis() < earliestStartMillis) {
            assertTrue(System.nanoTime() - waitStartedNanos < TimeUnit.SECONDS.toNanos(10),
                    "墙钟未能在十秒内跨过首跑结束后的 ZIP 两秒时间粒度");
            Thread.sleep(25);
        }
    }

    private void assertFilesUnchanged(Map<Path, FileSnapshot> originals) throws Exception {
        for (var entry : originals.entrySet()) {
            Path path = entry.getKey();
            assertTrue(Files.isRegularFile(path), () -> "应保留准备输入或首跑产物：" + projectDir.relativize(path));
            assertEquals(entry.getValue(), FileSnapshot.read(path),
                    () -> "不得改写准备输入或首跑产物：" + projectDir.relativize(path));
        }
    }

    private static void assertPipelineSucceeded(BuildResult result) {
        assertNotNull(result.task(":loomResolveSources"), "无直接源根时应由正式注册链调度 Overlay");
        assertEquals(TaskOutcome.SUCCESS, result.task(":loomResolveSources").getOutcome(), "应重新物化当前选中内容");
        assertNotNull(result.task(":loomFabricPrepare"), "保留真实正式准备节点");
        for (String task : DOWNSTREAM) {
            assertNotNull(result.task(task), "应执行正式下游任务 " + task);
            assertEquals(TaskOutcome.SUCCESS, result.task(task).getOutcome(), "正式任务应成功 " + task);
        }
    }

    private void assertForcedPublishFailure(BuildResult failure) {
        assertTrue(failure.getOutput().contains(FORCED_PUBLISH_FAILURE), "故障侧应执行测试注入，而不是因其他环境问题失败");
        for (String path : List.of(":loomResolveSources", ":loomFabricCompile", ":loomFabricRemap", ":loomFabricPackage")) {
            assertNotNull(failure.task(path), "发布前应运行 " + path);
            assertEquals(TaskOutcome.SUCCESS, failure.task(path).getOutcome(), "发布前应成功 " + path);
        }
        var publish = failure.task(":loomFabricPublish");
        assertNotNull(publish, "故障应发生在发布任务");
        assertEquals(TaskOutcome.FAILED, publish.getOutcome(), "受控测试故障应只使故障侧发布任务失败");
        assertNull(failure.task(":loomBuildFabric"), "发布失败不得继续执行本次聚合任务");
        assertNoLockUpdates(failure);
    }
    private void assertNoLockUpdates(BuildResult result) {
        assertNull(result.task(":loomUpdateFabricMappingLock"), "普通构建不得更新正式映射锁");
        assertNull(result.task(":loomUpdateLock"), "普通构建不得更新旧映射锁");
        assertFalse(Files.exists(projectDir.resolve("gradle/allinmc-loom.fabric-mapping.lock")), "合成准备不得伪造正式映射锁");
    }

    private void writePreparedFixture() throws Exception {
        Path fixture = Files.createDirectory(projectDir.resolve("fixture"));
        Path classpath = Files.createDirectory(fixture.resolve("classpath"));
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                "a/A", null, "java/lang/Object", null);
        writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "m", "()V", null, null).visitEnd();
        writer.visitEnd();
        Path game = classpath.resolve("000.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(game))) {
            jar.putNextEntry(new JarEntry("a/A.class"));
            jar.write(writer.toByteArray());
            jar.closeEntry();
        }
        Path loader = classpath.resolve("001.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(loader))) {
            jar.putNextEntry(new JarEntry("loader-marker.txt"));
            jar.closeEntry();
        }
        Path mapping = Files.writeString(fixture.resolve("mappings.tiny"),
                "tiny\t2\t0\tofficial\tintermediary\nc\ta/A\tb/B\n\tm\t()V\tm\tn\n");
        // 复用 FabricWorkerInputsTest 的合成验证格式，不访问这些来源地址。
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
        String wire = body.substring(0, body.length() - 1) + ",\"identity\":\""
                + sha256(body.getBytes(StandardCharsets.UTF_8)) + "\"}";
        Files.writeString(fixture.resolve("sources.json"), wire);
    }

    private static Map<String, Object> artifact(Path jar, String coordinate, String source) throws Exception {
        return new TreeMap<>(Map.of("fileName", jar.getFileName().toString(), "coordinate", coordinate,
                "source", source, "sha256", sha256(jar), "length", Files.size(jar)));
    }

    private static String publishRendezvousScript() {
        return """

                def participant = providers.gradleProperty('overlayPublishParticipant').get()
                def forcedFailure = providers.gradleProperty('overlayPublishFailure').getOrElse('false') == 'true'
                def arrival = layout.projectDirectory.file('publish-rendezvous/' + participant + '.identity').asFile
                def entered = layout.projectDirectory.file('publish-rendezvous/' + participant + '.entered').asFile
                def individualRelease = layout.projectDirectory.file('publish-rendezvous/' + participant + '.release').asFile
                def release = layout.projectDirectory.file('publish-rendezvous/release').asFile
                tasks.named('loomFabricPublish') {
                    doFirst { task ->
                        java.nio.file.Files.writeString(arrival.toPath(),
                            task.invocationId.get() + ' ' + ProcessHandle.current().pid(),
                            java.nio.file.StandardOpenOption.CREATE_NEW)
                        java.nio.file.Files.createFile(entered.toPath())
                        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(90)
                        while (!release.isFile() && !individualRelease.isFile()) {
                            if (System.nanoTime() - deadline >= 0) {
                                throw new GradleException('等待并发发布会合超时')
                            }
                            Thread.sleep(25)
                        }
                        if (forcedFailure) {
                            throw new GradleException('%s：测试夹具在真实发布动作前中止本次调用')
                        }
                    }
                }
                """.formatted(FORCED_PUBLISH_FAILURE);
    }

    private GradleRunner concurrentRunner(Path gate, String participant) throws IOException {
        return concurrentRunner(gate, participant, false);
    }

    private GradleRunner concurrentRunner(Path gate, String participant, boolean forcedFailure) throws IOException {
        Path testKitHome = Files.createDirectory(gate.resolve(participant + "-testkit"));
        Path projectCache = Files.createDirectory(gate.resolve(participant + "-project-cache"));
        return runner("loomBuildFabric", "--project-cache-dir", projectCache.toString(),
                "-PoverlayPublishParticipant=" + participant, "-PoverlayPublishFailure=" + forcedFailure)
                .withTestKitDir(testKitHome.toFile());
    }

    private static void awaitBothAtPublish(LoomFixtureWorkerRendezvous control, Path gate)
            throws IOException, InterruptedException {
        control.await("两次 Fabric 调用到达发布", () -> Files.isRegularFile(gate.resolve("left.entered"))
                && Files.isRegularFile(gate.resolve("right.entered")), Boolean::booleanValue);
    }

    private static void assertSeparateInvocations(PublishArrival first, PublishArrival second) {
        assertNotEquals(first.pid(), second.pid(), "两个 TestKit 调用应在不同 Gradle 进程内执行");
        assertNotEquals(first.invocationId(), second.invocationId(), "同一项目的独立调用不得共享工作区 ID");
    }

    private Path fabricWorkspace(PublishArrival arrival) {
        return projectDir.resolve("build/allinmc-loom/fabric").resolve(arrival.invocationId());
    }

    private String overlayDigest(PublishArrival arrival) throws IOException {
        Path workspace = projectDir.resolve("build/allinmc-loom/sources").resolve(arrival.invocationId());
        return (String) readObject(workspace.resolve("sources-manifest.json")).get("contentSha256");
    }

    private Path assertConcurrentCommit(PublishArrival arrival, String overlayIdentity) throws Exception {
        Path commit = assertCommitted(fabricWorkspace(arrival).resolve("publish.json"), overlayIdentity);
        assertEquals(arrival.invocationId(), readObject(commit).get("invocationId"), "发布清单应绑定会合的实际调用");
        return commit;
    }

    private static void assertPublicationStorage(Path root, Path leftCommit, Path rightCommit,
            Path leftArtifact, Path rightArtifact, String digest) throws IOException {
        var leftFacts = (Map<?, ?>) readObject(leftCommit).get("artifact");
        var rightFacts = (Map<?, ?>) readObject(rightCommit).get("artifact");
        List<Path> commits = List.of(leftCommit, rightCommit);
        List<Path> artifacts = List.of(leftArtifact, rightArtifact);
        List<Map<?, ?>> facts = List.of(leftFacts, rightFacts);
        Path sharedObject = root.resolve("objects/sha256").resolve(digest.substring(0, 2)).resolve(digest + ".jar");
        for (int index = 0; index < commits.size(); index++) {
            Path artifact = artifacts.get(index);
            if ("SHARED".equals(facts.get(index).get("storageKind"))) {
                assertEquals(sharedObject, artifact, "共享引用应使用同一个内容寻址终点");
            } else {
                assertEquals("PRIVATE", facts.get(index).get("storageKind"), "发布范围必须明确为共享或私有");
                Path owner = root.resolve("invocations").resolve(commits.get(index).getParent().getFileName());
                assertTrue(artifact.startsWith(owner), "降级的私有构件只能位于自己的调用目录");
                assertNotEquals(artifacts.get(1 - index), artifact, "不能跨调用共享私有副本");
            }
        }
    }
    private GradleRunner runner(String... tasks) {
        List<String> arguments = new ArrayList<>(List.of(tasks));
        arguments.addAll(List.of("--offline", "--configuration-cache", "--no-build-cache", "--console=plain",
                "--max-workers=2", "-Dorg.gradle.unsafe.isolated-projects=true"));
        return GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath().withArguments(arguments);
    }

    private List<Path> filesNamed(String name) throws IOException {
        Path build = projectDir.resolve("build");
        if (!Files.exists(build)) {
            return List.of();
        }
        try (var files = Files.walk(build)) {
            return files.filter(Files::isRegularFile).filter(path -> path.getFileName().toString().equals(name)).toList();
        }
    }

    private Path onlyFile(String name) throws IOException {
        List<Path> matches = filesNamed(name);
        assertEquals(1, matches.size(), () -> "应存在唯一 " + name + "，实际为：" + matches);
        return matches.get(0);
    }

    private Path otherInvocationFile(Path previous) throws IOException {
        List<Path> matches = filesNamed(previous.getFileName().toString());
        assertEquals(2, matches.size(), () -> "首跑和二跑应各自保留文件：" + matches);
        assertTrue(matches.contains(previous), () -> "首跑路径应保留：" + projectDir.relativize(previous));
        return matches.stream().filter(path -> !previous.equals(path)).findFirst().orElseThrow();
    }

    private static Map<?, ?> readObject(Path path) throws IOException {
        return (Map<?, ?>) new JsonSlurper().parseText(Files.readString(path));
    }

    private static String sha256(Path file) throws Exception {
        return sha256(Files.readAllBytes(file));
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private record PublishArrival(String invocationId, long pid) {
        private static PublishArrival read(Path gate, String participant) throws IOException {
            String[] fields = Files.readString(gate.resolve(participant + ".identity")).split(" ", -1);
            assertEquals(2, fields.length, "会合标记应同时记录调用 ID 和 Gradle 进程 ID");
            return new PublishArrival(UUID.fromString(fields[0]).toString(), Long.parseLong(fields[1]));
        }
    }
    private record FileSnapshot(String sha256, FileTime modifiedTime) {
        private static FileSnapshot read(Path path) throws Exception {
            return new FileSnapshot(FabricOverlayPipelineTest.sha256(path), Files.getLastModifiedTime(path));
        }
    }
}
