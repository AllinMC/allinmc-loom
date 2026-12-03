package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.BackendCapabilitySnapshot;
import cn.allinmc.loom.model.BackendCapabilities;
import cn.allinmc.loom.model.BackendException;
import cn.allinmc.loom.model.BackendRequest;
import cn.allinmc.loom.model.BackendResolution;
import cn.allinmc.loom.model.BackendStep;
import cn.allinmc.loom.model.BackendStepType;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.RemapDecision;
import cn.allinmc.loom.model.ToolchainDescriptor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("FR-10A 后端 SPI 与 fixture resolver 红测")
class BackendResolverTest {
    private static final String BACKEND_ID = "fixture-backend";
    private static final String PROFILE = "v1";
    private static final String TARGET_ID = "fabric-1.21.1";
    private static final Set<String> ALL_CAPABILITIES = Set.of(
            "CLIENT_RUN", "DATA_GENERATION", "JAR_IN_JAR", "METADATA_VALIDATION", "MIXIN_AP",
            "REMAP", "SERVER_RUN", "SOURCE_NAMESPACE");

    @Test
    @DisplayName("请求、能力、工具链和步骤应防御复制并保持稳定排序")
    void modelsAreImmutableAndCanonical() {
        var capabilityNames = new LinkedHashSet<>(List.of("SERVER_RUN", "CLIENT_RUN", "REMAP"));
        var capabilities = new BackendCapabilities(capabilityNames);
        capabilityNames.add("SOURCE_NAMESPACE");

        assertEquals(List.of("CLIENT_RUN", "REMAP", "SERVER_RUN"), capabilities.names(), "能力应按名称稳定排序");
        assertThrows(UnsupportedOperationException.class, () -> capabilities.names().clear(), "能力集合不得暴露可变视图");

        var prerequisites = new ArrayList<>(List.of("compile"));
        var required = new LinkedHashSet<>(List.of("REMAP"));
        var step = new BackendStep(
                "remap",
                BackendStepType.REMAP,
                "compiled-classes",
                "remapped-classes",
                prerequisites,
                required,
                true);
        prerequisites.add("package");
        required.add("CLIENT_RUN");
        assertEquals(List.of("compile"), step.prerequisiteIds(), "步骤应复制前置 ID");
        assertEquals(Set.of("REMAP"), step.requiredCapabilities(), "步骤应复制能力集合");
        assertThrows(UnsupportedOperationException.class, () -> step.prerequisiteIds().clear(), "步骤前置集合不得修改");

        var request = request(true, ALL_CAPABILITIES);
        var projected = request.canonicalProjection();
        assertEquals(projected, request.canonicalProjection(), "相同请求的 canonical 投影必须稳定");
        assertTrue(projected.indexOf("CLIENT_RUN") < projected.indexOf("SERVER_RUN"), "请求集合投影必须稳定排序");
    }

    @Test
    @DisplayName("能力列表构造路径都应拒绝重复、空白和未知名称")
    void capabilitiesRejectInvalidNamesFromEveryConstructor() {
        assertThrows(IllegalArgumentException.class, () -> new BackendCapabilities(List.of("REMAP", "REMAP")));
        assertThrows(IllegalArgumentException.class, () -> new BackendCapabilities(List.of("REMAP", " ")));
        assertThrows(IllegalArgumentException.class, () -> new BackendCapabilities(List.of("UNKNOWN")));
        assertThrows(IllegalArgumentException.class, () -> new BackendCapabilities(Set.of("UNKNOWN")));
    }

    @Test
    @DisplayName("BackendException 只接受已登记的稳定错误码")
    void backendExceptionRejectsUnknownCode() {
        assertThrows(IllegalArgumentException.class,
                () -> new BackendException("AICL-BACKEND-UNKNOWN", "/field", "诊断失败"));
    }

    @Test
    @DisplayName("相同输入仅改变声明顺序时，解析 canonical 投影和步骤顺序不变")
    void sameInputHasStableResolutionProjection() {
        var first = new FixtureBackendRegistry(List.of(fixtureBackend(
                "fixture-backend",
                List.of(
                        step("remap", BackendStepType.REMAP, "classes", "remapped-classes", List.of(), Set.of("REMAP"), false),
                        step("package", BackendStepType.PACKAGE, "remapped-classes", "mod-jar", List.of("remap"), Set.of(), true)),
                ALL_CAPABILITIES,
                RemapDecision.REQUIRED)));
        var second = new FixtureBackendRegistry(List.of(fixtureBackend(
                "fixture-backend",
                List.of(
                        step("remap", BackendStepType.REMAP, "classes", "remapped-classes", List.of(), Set.of("REMAP"), false),
                        step("package", BackendStepType.PACKAGE, "remapped-classes", "mod-jar", List.of("remap"), Set.of(), true)),
                new HashSet<>(ALL_CAPABILITIES),
                RemapDecision.REQUIRED)));

        var firstResolution = resolve(first, request(true, Set.of("SERVER_RUN", "CLIENT_RUN", "REMAP")));
        var secondResolution = resolve(second, request(true, Set.of("REMAP", "CLIENT_RUN", "SERVER_RUN")));

        assertEquals(firstResolution.canonicalProjection(), secondResolution.canonicalProjection(), "相同输入的解析摘要必须相同");
        assertEquals(
                firstResolution.steps().stream().map(BackendStep::id).toList(),
                secondResolution.steps().stream().map(BackendStep::id).toList(),
                "步骤拓扑必须稳定");
    }

    @Test
    @DisplayName("registry 应按 backend ID 排序且拒绝重复 ID")
    void registryRejectsDuplicateBackendIds() {
        var first = fixtureBackend("z-backend", List.of(), ALL_CAPABILITIES, RemapDecision.NOT_REQUIRED);
        var second = fixtureBackend("a-backend", List.of(), ALL_CAPABILITIES, RemapDecision.NOT_REQUIRED);
        var registry = new FixtureBackendRegistry(List.of(first, second));
        assertEquals(List.of("a-backend", "z-backend"), registry.backendIds(), "registry ID 应稳定排序");

        var duplicate = assertThrows(BackendException.class,
                () -> new FixtureBackendRegistry(List.of(first, fixtureBackend("z-backend", List.of(), ALL_CAPABILITIES, RemapDecision.NOT_REQUIRED))));
        assertDiagnostic(duplicate, "AICL-BACKEND-DUPLICATE", "/backends/1/backendId");
    }

    @Test
    @DisplayName("registry 的空列表和空条目都应返回输入错误")
    void registryRejectsEmptyEntries() {
        var empty = assertThrows(BackendException.class, () -> new FixtureBackendRegistry(List.of()));
        assertDiagnostic(empty, "AICL-BACKEND-INPUT-INVALID", "/backends");

        var nullEntry = assertThrows(BackendException.class,
                () -> new FixtureBackendRegistry(Collections.singletonList(null)));
        assertDiagnostic(nullEntry, "AICL-BACKEND-INPUT-INVALID", "/backends/0");
    }

    @Test
    @DisplayName("未知 backend、目标不匹配和 profile 不匹配均应稳定失败")
    void resolverRejectsUnknownAndMismatchedBackend() {
        var registry = new FixtureBackendRegistry(List.of(fixtureBackend(
                BACKEND_ID, List.of(), ALL_CAPABILITIES, RemapDecision.REQUIRED)));

        var unknown = assertThrows(BackendException.class,
                () -> resolve(registry, requestFor("missing-backend", PROFILE, TARGET_ID, true, ALL_CAPABILITIES)));
        assertDiagnostic(unknown, "AICL-BACKEND-NOT-FOUND", "/backendId");
        assertEquals("missing-backend", unknown.diagnostic().backendId());
        assertEquals(TARGET_ID, unknown.diagnostic().targetId());

        var targetMismatch = assertThrows(BackendException.class,
                () -> resolve(registry, requestFor(BACKEND_ID, PROFILE, "fabric-1.20.1", true, ALL_CAPABILITIES)));
        assertDiagnostic(targetMismatch, "AICL-BACKEND-UNSUPPORTED", "/targetId");
        assertEquals(BACKEND_ID, targetMismatch.diagnostic().backendId());
        assertEquals("fabric-1.20.1", targetMismatch.diagnostic().targetId());

        var profileMismatch = assertThrows(BackendException.class,
                () -> resolve(registry, requestFor(BACKEND_ID, "v2", TARGET_ID, true, ALL_CAPABILITIES)));
        assertDiagnostic(profileMismatch, "AICL-BACKEND-UNSUPPORTED", "/profileVersion");
        assertEquals(BACKEND_ID, profileMismatch.diagnostic().backendId());
        assertEquals(TARGET_ID, profileMismatch.diagnostic().targetId());
        assertEquals("v1", profileMismatch.diagnostic().profileVersion());
        assertEquals("fabric", profileMismatch.diagnostic().loader());
    }

    @Test
    @DisplayName("fixture backend 成功结果应包含能力、Java 四角色、remap 决策和稳定拓扑")
    void fixtureBackendResolvesCompletePath() {
        var resolution = resolve(
                new FixtureBackendRegistry(List.of(fixtureBackend(
                        BACKEND_ID,
                        completeSteps(),
                        ALL_CAPABILITIES,
                        RemapDecision.REQUIRED))),
                request(true, ALL_CAPABILITIES));

        assertEquals(BACKEND_ID, resolution.backendId());
        assertEquals(PROFILE, resolution.profileVersion());
        assertEquals(List.copyOf(ALL_CAPABILITIES.stream().sorted().toList()), resolution.capabilities().names());
        assertEquals(new ToolchainDescriptor(17, 21, 21, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"),
                resolution.toolchain(), "成功结果必须保留四角色工具链");
        assertEquals(RemapDecision.REQUIRED, resolution.remapDecision());
        assertEquals(List.of("metadata", "game", "mappings", "compile", "remap", "package", "client", "server"),
                resolution.steps().stream().map(BackendStep::id).toList(), "成功步骤必须为稳定拓扑序");
        assertFalse(resolution.evidence().isEmpty(), "成功结果必须包含可解释 evidence");
    }

    @ParameterizedTest(name = "缺少能力 {0} 应稳定失败")
    @ValueSource(strings = {"CLIENT_RUN", "SERVER_RUN", "REMAP"})
    @DisplayName("fixture backend 缺少必需能力时不得返回可执行结果")
    void missingRequiredCapabilityFails(String missingCapability) {
        var capabilities = new HashSet<>(ALL_CAPABILITIES);
        capabilities.remove(missingCapability);
        var exception = assertThrows(BackendException.class,
                () -> resolve(new FixtureBackendRegistry(List.of(fixtureBackend(
                        BACKEND_ID, completeSteps(), capabilities, RemapDecision.REQUIRED))),
                        request(true, Set.of(missingCapability))));
        assertDiagnostic(exception, "AICL-BACKEND-CAPABILITY-MISSING", "/capabilities");
    }

    @Test
    @DisplayName("Java 四角色任一缺失时应返回稳定工具链诊断")
    void missingJavaRoleFails() {
        var toolchain = new ToolchainDescriptor(17, null, 21, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk");
        var backend = fixtureBackend(BACKEND_ID, completeSteps(), ALL_CAPABILITIES, RemapDecision.REQUIRED, toolchain);
        var exception = assertThrows(BackendException.class,
                () -> resolve(new FixtureBackendRegistry(List.of(backend)), request(true, ALL_CAPABILITIES)));
        assertDiagnostic(exception, "AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/compiler");
    }

    @Test
    @DisplayName("Java 四角色分别缺失或低于要求时都应返回工具链错误")
    void everyJavaRoleMissingOrBelowRequirementFails() {
        List<ToolchainDescriptor> toolchains = List.of(
                new ToolchainDescriptor(null, 21, 21, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"),
                new ToolchainDescriptor(16, 21, 21, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"),
                new ToolchainDescriptor(17, null, 21, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"),
                new ToolchainDescriptor(17, 20, 21, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"),
                new ToolchainDescriptor(17, 21, null, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"),
                new ToolchainDescriptor(17, 21, 20, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"),
                new ToolchainDescriptor(17, 21, 21, null, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"),
                new ToolchainDescriptor(17, 21, 21, 20, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"));
        for (ToolchainDescriptor toolchain : toolchains) {
            BackendException exception = assertThrows(BackendException.class,
                    () -> resolve(new FixtureBackendRegistry(List.of(fixtureBackend(
                            BACKEND_ID, completeSteps(), ALL_CAPABILITIES, RemapDecision.REQUIRED, toolchain))),
                            request(true, ALL_CAPABILITIES)));
            assertEquals("AICL-BACKEND-TOOLCHAIN-MISSING", exception.diagnostic().code());
            assertEquals(BACKEND_ID, exception.diagnostic().backendId());
            assertEquals(TARGET_ID, exception.diagnostic().targetId());
        }
    }

    @Test
    @DisplayName("工具链错误应优先于能力、remap 和步骤错误")
    void toolchainValidationPrecedesLaterChecks() {
        var toolchain = new ToolchainDescriptor(17, null, 21, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk");
        var backend = fixtureBackend(BACKEND_ID,
                List.of(new BackendStep("unknown", "UNKNOWN_STEP", "input", "output", List.of(), Set.of(), false)),
                Set.of("CLIENT_RUN"), RemapDecision.NOT_REQUIRED, toolchain);
        var exception = assertThrows(BackendException.class,
                () -> resolve(new FixtureBackendRegistry(List.of(backend)), request(true, Set.of("REMAP"))));
        assertDiagnostic(exception, "AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/compiler");
        assertEquals(BACKEND_ID, exception.diagnostic().backendId());
        assertEquals(TARGET_ID, exception.diagnostic().targetId());
    }

    @Test
    @DisplayName("remapRequired 与 backend 决策冲突时应稳定失败")
    void remapConflictFails() {
        var backend = fixtureBackend(BACKEND_ID, completeSteps(), ALL_CAPABILITIES, RemapDecision.NOT_REQUIRED);
        var exception = assertThrows(BackendException.class,
                () -> resolve(new FixtureBackendRegistry(List.of(backend)), request(true, Set.of("REMAP"))));
        assertDiagnostic(exception, "AICL-BACKEND-REMAP-CONFLICT", "/remapRequired");
    }

    @Test
    @DisplayName("未知 step、重复 step 和循环依赖均应返回稳定 step 诊断")
    void invalidStepsFailWithStableDiagnostics() {
        var unknown = assertThrows(BackendException.class, () -> new FixtureBackendResolver(
                new FixtureBackendRegistry(List.of(fixtureBackendWithRawStep("UNKNOWN_STEP")))).resolve(request(false, Set.of())));
        assertDiagnostic(unknown, "AICL-BACKEND-STEP-INVALID", "/steps/0/type");

        var duplicate = assertThrows(BackendException.class, () -> resolve(
                new FixtureBackendRegistry(List.of(fixtureBackend(
                        BACKEND_ID,
                        List.of(step("compile", BackendStepType.COMPILE, "sources", "classes", List.of(), Set.of(), false),
                                step("compile", BackendStepType.COMPILE, "sources", "classes", List.of(), Set.of(), false)),
                        ALL_CAPABILITIES,
                        RemapDecision.NOT_REQUIRED))),
                request(false, Set.of())));
        assertDiagnostic(duplicate, "AICL-BACKEND-DUPLICATE", "/steps/1/id");

        var cycle = assertThrows(BackendException.class, () -> resolve(
                new FixtureBackendRegistry(List.of(fixtureBackend(
                        BACKEND_ID,
                        List.of(step("a", BackendStepType.COMPILE, "a-in", "a-out", List.of("b"), Set.of(), false),
                                step("b", BackendStepType.PACKAGE, "b-in", "b-out", List.of("a"), Set.of(), true)),
                        ALL_CAPABILITIES,
                        RemapDecision.NOT_REQUIRED))),
                request(false, Set.of())));
        assertDiagnostic(cycle, "AICL-BACKEND-STEP-CYCLE", "/steps");

        var unknownPrerequisite = assertThrows(BackendException.class, () -> resolve(
                new FixtureBackendRegistry(List.of(fixtureBackend(
                        BACKEND_ID,
                        List.of(step("compile", BackendStepType.COMPILE, "sources", "classes", List.of("missing"), Set.of(), false)),
                        ALL_CAPABILITIES,
                        RemapDecision.NOT_REQUIRED))),
                request(false, Set.of())));
        assertDiagnostic(unknownPrerequisite, "AICL-BACKEND-STEP-INVALID", "/steps/0/prerequisites/0");

        var selfDependency = assertThrows(BackendException.class, () -> resolve(
                new FixtureBackendRegistry(List.of(fixtureBackend(
                        BACKEND_ID,
                        List.of(step("compile", BackendStepType.COMPILE, "sources", "classes", List.of("compile"), Set.of(), false)),
                        ALL_CAPABILITIES,
                        RemapDecision.NOT_REQUIRED))),
                request(false, Set.of())));
        assertDiagnostic(selfDependency, "AICL-BACKEND-STEP-INVALID", "/steps/0/prerequisites/0");

        var duplicatePrerequisite = assertThrows(BackendException.class, () -> resolve(
                new FixtureBackendRegistry(List.of(fixtureBackend(
                        BACKEND_ID,
                        List.of(
                                step("metadata", BackendStepType.RESOLVE_METADATA, "request", "metadata", List.of(), Set.of(), false),
                                step("compile", BackendStepType.COMPILE, "metadata", "classes", List.of("metadata", "metadata"), Set.of(), false)),
                        ALL_CAPABILITIES,
                        RemapDecision.NOT_REQUIRED))),
                request(false, Set.of())));
        assertDiagnostic(duplicatePrerequisite, "AICL-BACKEND-STEP-INVALID", "/steps/1/prerequisites/1");
    }

    @Test
    @DisplayName("SPI 与 fixture engine 不应持有 Gradle、文件、网络或外部进程类型")
    void spiDoesNotCrossGradleOrProcessBoundary() {
        List<Class<?>> types = List.of(
                BackendRequest.class,
                BackendCapabilities.class,
                ToolchainDescriptor.class,
                BackendStep.class,
                BackendResolution.class,
                FixtureBackend.class,
                FixtureBackendRegistry.class,
                FixtureBackendResolver.class);
        for (Class<?> type : types) {
            assertNotNull(type.getCanonicalName());
            for (Field field : type.getDeclaredFields()) {
                assertBoundaryType(field.getType(), type.getName() + " 字段 " + field.getName());
                assertFalse(Modifier.isStatic(field.getModifiers()) && !Modifier.isFinal(field.getModifiers()),
                        type.getName() + " 不得持有静态可变状态");
            }
            for (Method method : type.getDeclaredMethods()) {
                assertBoundaryType(method.getReturnType(), type.getName() + " 方法 " + method.getName());
                for (Class<?> parameter : method.getParameterTypes()) {
                    assertBoundaryType(parameter, type.getName() + " 方法参数 " + method.getName());
                }
            }
        }
    }

    @Test
    @DisplayName("既有 Planner BackendCapabilitySnapshot 仍保持排序、复制和只读行为")
    void plannerCapabilitySnapshotRegression() {
        var capabilities = new HashSet<>(Set.of("run", "compile"));
        var snapshot = new BackendCapabilitySnapshot("fixture-backend", "v1", capabilities, Set.of("package", "compile"), true);
        capabilities.add("unexpected");

        assertEquals(Set.of("compile", "run"), snapshot.capabilities());
        assertEquals(Set.of("compile", "package"), snapshot.plannedNodeTypes());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.capabilities().clear());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.plannedNodeTypes().clear());
    }

    private static BackendRequest request(boolean remapRequired, Set<String> requiredCapabilities) {
        return requestFor(BACKEND_ID, PROFILE, TARGET_ID, remapRequired, requiredCapabilities);
    }

    private static BackendRequest requestFor(
            String backendId,
            String profileVersion,
            String targetId,
            boolean remapRequired,
            Set<String> requiredCapabilities) {
        return new BackendRequest(
                targetId,
                "1.21.1",
                LoaderId.FABRIC,
                "0.16.9",
                backendId,
                profileVersion,
                new JavaRoleRequirements(17, 21, 21, 21),
                "auto",
                remapRequired,
                requiredCapabilities);
    }

    private static BackendResolution resolve(FixtureBackendRegistry registry, BackendRequest request) {
        return new FixtureBackendResolver(registry).resolve(request);
    }

    private static FixtureBackend fixtureBackend(
            String backendId,
            List<BackendStep> steps,
            Set<String> capabilities,
            RemapDecision remapDecision) {
        return fixtureBackend(backendId, steps, capabilities, remapDecision,
                new ToolchainDescriptor(17, 21, 21, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"));
    }

    private static FixtureBackend fixtureBackend(
            String backendId,
            List<BackendStep> steps,
            Set<String> capabilities,
            RemapDecision remapDecision,
            ToolchainDescriptor toolchain) {
        return new FixtureBackend(
                backendId,
                PROFILE,
                Set.of(TARGET_ID),
                Set.of(LoaderId.FABRIC),
                capabilities,
                toolchain,
                steps,
                remapDecision);
    }

    private static FixtureBackend fixtureBackendWithRawStep(String stepType) {
        return FixtureBackend.withRawSteps(
                BACKEND_ID,
                PROFILE,
                TARGET_ID,
                List.of(new BackendStep("unknown", stepType, "input", "output", List.of(), Set.of(), false)),
                ALL_CAPABILITIES,
                new ToolchainDescriptor(17, 21, 21, 21, "host-jdk", "compiler-jdk", "worker-jdk", "runtime-jdk"),
                RemapDecision.NOT_REQUIRED);
    }

    private static List<BackendStep> completeSteps() {
        return List.of(
                step("metadata", BackendStepType.RESOLVE_METADATA, "request", "metadata", List.of(), Set.of("METADATA_VALIDATION"), false),
                step("game", BackendStepType.PREPARE_GAME_ARTIFACT, "metadata", "game", List.of("metadata"), Set.of(), false),
                step("mappings", BackendStepType.RESOLVE_MAPPINGS, "metadata", "mappings", List.of("metadata"), Set.of("SOURCE_NAMESPACE"), false),
                step("compile", BackendStepType.COMPILE, "sources", "classes", List.of("game", "mappings"), Set.of(), false),
                step("remap", BackendStepType.REMAP, "classes", "remapped-classes", List.of("compile"), Set.of("REMAP"), false),
                step("package", BackendStepType.PACKAGE, "remapped-classes", "mod-jar", List.of("remap"), Set.of("JAR_IN_JAR"), true),
                step("client", BackendStepType.RUN_CLIENT, "mod-jar", "client-result", List.of("package"), Set.of("CLIENT_RUN"), false),
                step("server", BackendStepType.RUN_SERVER, "mod-jar", "server-result", List.of("package"), Set.of("SERVER_RUN"), false));
    }

    private static BackendStep step(
            String id,
            BackendStepType type,
            String input,
            String output,
            List<String> prerequisites,
            Set<String> requiredCapabilities,
            boolean publishesArtifact) {
        return new BackendStep(id, type, input, output, prerequisites, requiredCapabilities, publishesArtifact);
    }

    private static void assertDiagnostic(BackendException exception, String code, String fieldPath) {
        assertEquals(code, exception.diagnostic().code());
        assertEquals(fieldPath, exception.diagnostic().fieldPath());
        assertTrue(exception.diagnostic().message().matches("[\\u4e00-\\u9fff].*"), "诊断消息必须包含中文");
        assertFalse(exception.diagnostic().message().matches(".*(?:/home/|[A-Za-z]:\\\\|pid|UUID|java\\s).*") ,
                "诊断不得泄漏路径、PID、UUID 或命令行");
    }

    private static void assertBoundaryType(Class<?> type, String location) {
        String name = type.getName();
        assertFalse(name.startsWith("org.gradle."), location + " 不得引用 Gradle 类型");
        assertFalse(name.equals("java.nio.file.Path") || name.startsWith("java.net."), location + " 不得引用文件或网络类型");
        assertFalse(name.equals("java.lang.Process") || name.equals("java.lang.ProcessBuilder"), location + " 不得引用外部进程类型");
    }
}
