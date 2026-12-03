package cn.allinmc.loom.gradle;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("FR-08B fixture 骨架接线与计划守门")
class LoomBuildFixtureWiringTest {
    private static final String DEFAULT_INPUT = "fixtures/allinmc-loom.planner.json";
    private static final String OUTPUT_ROOT = "build/allinmc-loom";
    private static final String FIXTURE_BUILD = "loomBuildFixture";
    private static final String FIXTURE_CHECK = "loomCheckFixturePlan";
    private static final String NODE_PREFIX = "loomFixtureNode_";
    private static final String PROBE_SCRIPT = "probe-wiring.gradle";
    private static final String WIRING_PROBE = """
            import org.gradle.api.Task

            def taskContainer = tasks
            tasks.register('probeFixtureWiring') {
                doLast {
                    def slotTokens = [%s]
                    def template = [
                        RESOLVE_DATABASE: [],
                        RESOLVE_MAPPING: ['RESOLVE_DATABASE'],
                        RESOLVE_SOURCE_OVERLAY: ['RESOLVE_DATABASE'],
                        RESOLVE_MINECRAFT_ARTIFACTS: ['RESOLVE_DATABASE'],
                        RESOLVE_LOADER_ARTIFACTS: ['RESOLVE_DATABASE'],
                        PREPARE_DEVELOPMENT_CLASSPATH: ['RESOLVE_MAPPING', 'RESOLVE_SOURCE_OVERLAY',
                            'RESOLVE_MINECRAFT_ARTIFACTS', 'RESOLVE_LOADER_ARTIFACTS'],
                        COMPILE: ['PREPARE_DEVELOPMENT_CLASSPATH'],
                        PROCESS_RESOURCES: ['COMPILE'],
                        PROCESS_MIXINS: ['COMPILE'],
                        REMAP: ['COMPILE'],
                        PACKAGE: ['COMPILE', 'REMAP', 'PROCESS_RESOURCES', 'PROCESS_MIXINS'],
                        VERIFY: ['PACKAGE']
                    ]
                    def dependenciesOf = { Task task ->
                        task.taskDependencies.getDependencies(task).collect { it.name } as Set
                    }
                    def check = taskContainer.getByName('loomCheckFixturePlan')
                    def aggregate = taskContainer.getByName('loomBuildFixture')
                    assert dependenciesOf(check) == (['loomPlan'] as Set) : '检查任务只应直接依赖 loomPlan'
                    def accepted = check.outputs.files.singleFile
                    assert accepted.name == 'accepted-plan.json' : '检查应声明已接纳的计划输出'
                    assert accepted.parentFile.parentFile == new File(project.projectDir, 'build/allinmc-loom/fixture-execution') :
                        '已接纳计划应位于本项目调用级 fixture 执行目录'

                    def expectedEdges = [:]
                    def expectedStates = [:]
                    slotTokens.each { slot ->
                        def nodeName = { type -> "loomFixtureNode_${slot}_${type}".toString() }
                        template.each { type, predecessors ->
                            def name = nodeName(type)
                            expectedEdges[name] = (predecessors.collect(nodeName) + ['loomCheckFixturePlan']) as Set
                            expectedStates[name] = new File(accepted.parentFile, "nodes/${slot}/${type}.json")
                        }
                    }
                    def nodes = taskContainer.names.findAll { it.startsWith('loomFixtureNode_') } as Set
                    assert nodes == expectedEdges.keySet() : '每个声明的槽位应恰好注册十二种任务，未声明的组不得出现'
                    expectedEdges.each { name, dependencies ->
                        def node = taskContainer.getByName(name)
                        assert dependenciesOf(node) == dependencies : "节点 ${name} 只能直接依赖同槽位模板前置及检查任务"
                        assert node.inputs.files.files.contains(accepted) : "节点 ${name} 应消费已接纳计划"
                        assert node.outputs.files.singleFile == expectedStates[name] : "节点 ${name} 应独占对应的状态文件"
                    }

                    def states = expectedStates.values() as Set
                    assert dependenciesOf(aggregate) == (nodes + ['loomCheckFixturePlan']) : '聚合应直接消费检查和全部节点输出'
                    assert aggregate.nodeStates.files == states : '聚合的节点状态输入应恰为已声明槽位的全部状态文件'
                    assert (aggregate.nodeStates.buildDependencies.getDependencies(aggregate)*.name as Set) == nodes :
                        '聚合的状态文件集合应保留每个节点输出 Provider 的生产者依赖'
                    assert aggregate.acceptedPlan.get().asFile == accepted : '聚合应取检查任务的已接纳计划'
                    def acceptedInputs = project.files(aggregate.acceptedPlan)
                    assert (acceptedInputs.buildDependencies.getDependencies(aggregate)*.name as Set) == (['loomCheckFixturePlan'] as Set) :
                        '聚合的计划输入 Provider 应由检查任务生产'
                    assert aggregate.inputs.files.files == (states + [accepted]) : '聚合声明的文件输入只应包含节点状态和已接纳计划'
                }
            }
            """;

    @Test
    @DisplayName("未声明目标也可应用插件，畸形 fixture 的 dry-run 不修改输入或创建输出")
    void defaultPluginAndDryRunLeaveFilesUntouched(@TempDir Path projectDir) throws IOException {
        writeGroovyProject(projectDir, "");

        BuildResult help = runner(projectDir, "help", "--configuration-cache").build();
        assertOutcome(help, ":help", TaskOutcome.SUCCESS);
        assertFalse(Files.exists(projectDir.resolve(OUTPUT_ROOT)), "默认 help 不应创建插件输出目录");

        String malformed = "{\"schemaVersion\":";
        Path fixture = projectDir.resolve(DEFAULT_INPUT);
        Files.createDirectories(fixture.getParent());
        Files.writeString(fixture, malformed, UTF_8);
        FileTime lastModified = Files.getLastModifiedTime(fixture);

        BuildResult dryRun = runner(projectDir, FIXTURE_BUILD, "--dry-run", "--configuration-cache").build();

        for (String task : List.of("loomPlan", FIXTURE_CHECK, FIXTURE_BUILD)) {
            assertTrue(dryRun.getOutput().lines().anyMatch(line -> line.equals(":" + task + " SKIPPED")),
                    () -> "dry-run 应列出但不执行任务 " + task + "\n" + dryRun.getOutput());
        }
        assertFalse(dryRun.getOutput().contains(NODE_PREFIX), "无声明时 dry-run 不应调度任何槽位节点");
        assertEquals(malformed, Files.readString(fixture, UTF_8), "dry-run 不应修改畸形 fixture 内容");
        assertEquals(lastModified, Files.getLastModifiedTime(fixture), "dry-run 不应重写畸形 fixture");
        assertFalse(Files.exists(projectDir.resolve(OUTPUT_ROOT)), "dry-run 不应创建计划或 fixture 执行输出");
    }

    @Test
    @DisplayName("零槽位时聚合应只有检查产物，节点文件集合为空")
    void noTargetsWireOnlyTheAcceptedPlan(@TempDir Path projectDir) throws IOException, NoSuchAlgorithmException {
        writeGroovyProject(projectDir, "apply from: 'probe-wiring.gradle'\n");

        assertWiring(projectDir);
    }

    @Test
    @DisplayName("Groovy DSL 同一 Loader 的双版本应各有十二槽，直接边隔离且聚合精确消费二十四份状态")
    void groovyTargetsWireTheExactDirectGraph(@TempDir Path projectDir) throws IOException, NoSuchAlgorithmException {
        writeGroovyProject(projectDir, """
                loom {
                    planner {
                        target('1.20.1', 'fabric')
                        target('1.21.1', 'fabric')
                    }
                }
                apply from: 'probe-wiring.gradle'
                """);

        assertWiring(projectDir, "1.20.1", "1.21.1");
    }

    @Test
    @DisplayName("Kotlin DSL 反序声明同一组目标不应改变节点名、直接边或文件接线")
    void kotlinTargetsInReverseWireTheSameDirectGraph(@TempDir Path projectDir)
            throws IOException, NoSuchAlgorithmException {
        writeProject(projectDir, "build.gradle.kts", """
                plugins { id("cn.allinmc.loom") }
                loom {
                    planner {
                        target("1.21.1", "fabric")
                        target("1.20.1", "fabric")
                    }
                }
                apply(from = "probe-wiring.gradle")
                """);

        assertWiring(projectDir, "1.20.1", "1.21.1");
    }

    @Test
    @DisplayName("同次 loomPlan 发布后改动原字节，检查应失败且阻断所有下游")
    void planModifiedAfterPublicationIsRejected(@TempDir Path projectDir) throws IOException {
        Path fixture = projectDir.resolve("fixtures/custom-planner.json");
        copyValidFixture(fixture);
        writeGroovyProject(projectDir, """
                loom {
                    planner {
                        input.set(layout.projectDirectory.file('fixtures/custom-planner.json'))
                        target('1.20.1', 'fabric')
                        target('1.21.1', 'fabric')
                    }
                }
                tasks.named('loomPlan').configure {
                    // 保持 JSON 形状、调用标识和正文摘要有效，只在原任务发布后改变信封字节。
                    doLast { task ->
                        java.nio.file.Files.writeString(task.output.get().asFile.toPath(), '\\n',
                            java.nio.charset.StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND)
                    }
                }
                """);

        BuildResult result = runner(projectDir, FIXTURE_BUILD, "--configuration-cache").buildAndFail();

        assertCheckRejected(projectDir, result, "code=AICL-EXECUTION-PLAN-INVALID field=");
        List<Path> plans = regularFiles(projectDir.resolve(OUTPUT_ROOT).resolve("plans"));
        assertEquals(1, plans.size(), "同一调用应留下唯一的、已被改动的原始计划文件");
        assertTrue(Files.readString(plans.get(0), UTF_8).endsWith("}\n"), "测试动作应在计划信封后追加换行");
    }

    @ParameterizedTest(name = "[{index}] {0}应使计划检查失败")
    @CsvSource(delimiter = '|', value = {
        "漏声明 | target('1.20.1', 'fabric')",
        "多声明 | target('1.20.1', 'fabric'); target('1.21.1', 'fabric'); target('1.19.4', 'fabric')"
    })
    @DisplayName("声明的槽位须与计划请求一一匹配")
    void mismatchedSlotsFailTheGuard(String scenario, String declarations, @TempDir Path projectDir)
            throws IOException {
        copyValidFixture(projectDir.resolve(DEFAULT_INPUT));
        writeGroovyProject(projectDir, "loom { planner { " + declarations + " } }\n");

        BuildResult result = runner(projectDir, FIXTURE_BUILD, "--configuration-cache").buildAndFail();

        assertCheckRejected(projectDir, result, "code=AICL-EXECUTION-TARGET-MISMATCH field=/content/requestedTargets");
    }

    @ParameterizedTest(name = "[{index}] {0}应在配置阶段遭拒绝")
    @CsvSource(delimiter = '|', value = {
        "重复槽位 | target('1.20.1', 'fabric'); target('1.20.1', 'fabric')",
        "非法版本范围 | target('1.20.+', 'fabric')",
        "非法 Loader | target('1.20.1', 'quilt')"
    })
    @DisplayName("重复或非法槽位声明应阻止 help 进入任务执行")
    void invalidSlotsFailDuringConfiguration(String scenario, String declarations, @TempDir Path projectDir)
            throws IOException {
        writeGroovyProject(projectDir, "loom { planner { " + declarations + " } }\n");

        BuildResult result = runner(projectDir, "help", "--configuration-cache").buildAndFail();

        assertTrue(result.getOutput().contains("code=AICL-EXECUTION-SLOT-INVALID field=loom.planner.target"),
                () -> scenario + "应报告稳定的槽位错误码和 DSL 字段\n" + result.getOutput());
        assertNull(result.task(":help"), "槽位校验应发生于配置阶段，不能执行 help");
        assertFalse(Files.exists(projectDir.resolve(OUTPUT_ROOT)), "配置失败不应创建插件输出目录");
    }

    private static void assertWiring(Path projectDir, String... versions) throws IOException, NoSuchAlgorithmException {
        List<String> tokens = new ArrayList<>();
        for (String version : versions) {
            tokens.add("'" + slotToken(version, "fabric") + "'");
        }
        Files.writeString(projectDir.resolve(PROBE_SCRIPT), WIRING_PROBE.formatted(String.join(", ", tokens)), UTF_8);

        // 仅探针查看已配置任务的公开模型，不把任务模型带入配置缓存或生产动作。
        BuildResult result = runner(projectDir, "probeFixtureWiring", "--no-configuration-cache").build();
        assertOutcome(result, ":probeFixtureWiring", TaskOutcome.SUCCESS);
        assertEquals(1, result.getTasks().size(), "仅应执行探针，不应执行任何生产任务");
        assertFalse(Files.exists(projectDir.resolve(OUTPUT_ROOT)), "读取任务接线不应创建插件输出目录");
    }

    private static String slotToken(String version, String loader) throws NoSuchAlgorithmException {
        // 按规格独立编码，不依赖生产槽位命名代码。
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update("AICL-FIXTURE-SLOT-v1".getBytes(US_ASCII));
        for (String field : List.of(version, loader)) {
            byte[] bytes = field.getBytes(UTF_8);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            digest.update(bytes);
        }
        return "slot-v1-" + HexFormat.of().formatHex(digest.digest());
    }

    private static void assertCheckRejected(Path projectDir, BuildResult result, String diagnostic) throws IOException {
        assertOutcome(result, ":loomPlan", TaskOutcome.SUCCESS);
        assertOutcome(result, ":" + FIXTURE_CHECK, TaskOutcome.FAILED);
        assertTrue(result.getOutput().contains(diagnostic), () -> "检查应报告稳定诊断 " + diagnostic + "\n" + result.getOutput());
        assertNull(result.task(":" + FIXTURE_BUILD), "检查失败后不能运行聚合任务");
        assertTrue(result.getTasks().stream().noneMatch(task -> task.getPath().startsWith(":" + NODE_PREFIX)),
                "检查失败后不能运行任何节点任务");
        assertEquals(List.of(), regularFiles(projectDir.resolve(OUTPUT_ROOT).resolve("fixture-execution")),
                "检查失败后不能发布已接纳计划或节点状态");
    }

    private static void assertOutcome(BuildResult result, String taskPath, TaskOutcome expected) {
        BuildTask task = result.task(taskPath);
        assertNotNull(task, () -> "应有任务结果 " + taskPath + "\n" + result.getOutput());
        assertEquals(expected, task.getOutcome(), "任务结果应符合预期：" + taskPath);
    }

    private static void writeGroovyProject(Path projectDir, String script) throws IOException {
        writeProject(projectDir, "build.gradle", "plugins { id 'cn.allinmc.loom' }\n" + script);
    }

    private static void writeProject(Path projectDir, String buildFile, String script) throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'fixture-wiring'\n", UTF_8);
        Files.writeString(projectDir.resolve(buildFile), script, UTF_8);
    }

    private static void copyValidFixture(Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try (InputStream input = LoomBuildFixtureWiringTest.class.getResourceAsStream("/fixtures/planner-input-valid.json")) {
            assertNotNull(input, "应能读取 FR-08A 的双目标测试资源");
            Files.copy(input, target);
        }
    }

    private static List<Path> regularFiles(Path directory) throws IOException {
        if (Files.notExists(directory)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            return paths.filter(Files::isRegularFile).toList();
        }
    }

    private static GradleRunner runner(Path projectDir, String... arguments) {
        List<String> fullArguments = new ArrayList<>(List.of(arguments));
        fullArguments.addAll(List.of("--offline", "--console=plain"));
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(fullArguments)
                .withPluginClasspath();
    }
}
