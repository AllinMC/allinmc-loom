package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.BackendException;
import cn.allinmc.loom.model.BackendRequest;
import cn.allinmc.loom.model.BackendResolution;
import cn.allinmc.loom.model.BackendStep;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.RemapDecision;
import cn.allinmc.loom.model.ToolchainDescriptor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** 对 fixture backend 执行纯值、确定性的支持性解析。 */
public final class FixtureBackendResolver {
    private final FixtureBackendRegistry registry;

    public FixtureBackendResolver(FixtureBackendRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("registry 不能为空");
        }
        this.registry = registry;
    }

    public BackendResolution resolve(BackendRequest request) {
        if (request == null) {
            throw failure("AICL-BACKEND-INPUT-INVALID", "/request", "后端请求不能为空", null, null);
        }
        FixtureBackend backend = registry.find(request.backendId());
        if (backend == null) {
            throw failure("AICL-BACKEND-NOT-FOUND", "/backendId", "未找到请求的后端", request, null);
        }
        if (!backend.targetIds().contains(request.targetId())) {
            throw failure("AICL-BACKEND-UNSUPPORTED", "/targetId", "后端不支持请求的目标", request, backend);
        }
        if (!backend.profileVersion().equals(request.profileVersion())) {
            throw failure("AICL-BACKEND-UNSUPPORTED", "/profileVersion", "后端 profile 与请求不匹配", request, backend);
        }
        if (!backend.loaders().contains(request.loader())) {
            throw failure("AICL-BACKEND-UNSUPPORTED", "/loader", "后端不支持请求的 Loader", request, backend);
        }
        validateToolchain(request.javaRequirements(), backend.toolchain(), request, backend);
        validateCapabilities(request, backend);
        if (request.remapRequired() != (backend.remapDecision() == RemapDecision.REQUIRED)) {
            throw failure("AICL-BACKEND-REMAP-CONFLICT", "/remapRequired", "请求的重映射决策与后端不一致", request, backend);
        }
        List<BackendStep> orderedSteps = validateAndOrderSteps(backend, request);
        List<String> evidence = List.of(
                "fixture backend=" + backend.backendId(),
                "profile=" + backend.profileVersion(),
                "capabilities=" + backend.capabilities().names(),
                "steps=" + orderedSteps.stream().map(BackendStep::id).toList());
        return new BackendResolution(backend.backendId(), backend.profileVersion(), backend.capabilities(),
                backend.toolchain(), backend.remapDecision(), orderedSteps, evidence);
    }

    private static void validateCapabilities(BackendRequest request, FixtureBackend backend) {
        for (String capability : request.requiredCapabilities()) {
            if (!backend.capabilities().contains(capability)) {
                throw failure("AICL-BACKEND-CAPABILITY-MISSING", "/capabilities", "后端缺少请求能力", request, backend);
            }
        }
    }

    private static void validateToolchain(
            JavaRoleRequirements required,
            ToolchainDescriptor actual,
            BackendRequest request,
            FixtureBackend backend) {
        if (actual.hostJava() == null) {
            throw failure("AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/host", "后端缺少主机 Java", request, backend);
        }
        if (actual.compilerJava() == null) {
            throw failure("AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/compiler", "后端缺少编译 Java", request, backend);
        }
        if (actual.workerJava() == null) {
            throw failure("AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/worker", "后端缺少 Worker Java", request, backend);
        }
        if (actual.runtimeJava() == null) {
            throw failure("AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/runtime", "后端缺少运行时 Java", request, backend);
        }
        if (missing(actual.hostId())) {
            throw failure("AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/hostId", "后端缺少主机 Java 身份", request, backend);
        }
        if (missing(actual.compilerId())) {
            throw failure("AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/compilerId", "后端缺少编译 Java 身份", request, backend);
        }
        if (missing(actual.workerId())) {
            throw failure("AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/workerId", "后端缺少 Worker Java 身份", request, backend);
        }
        if (missing(actual.runtimeId())) {
            throw failure("AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/runtimeId", "后端缺少运行时 Java 身份", request, backend);
        }
        if (actual.hostJava() < required.hostMin()) {
            throw failure("AICL-BACKEND-TOOLCHAIN-MISSING", "/toolchain/host", "主机 Java 版本不足", request, backend);
        }
        compare(required.compiler(), actual.compilerJava(), "/toolchain/compiler", "编译 Java 版本不足", request, backend);
        compare(required.worker(), actual.workerJava(), "/toolchain/worker", "Worker Java 版本不足", request, backend);
        compare(required.runtime(), actual.runtimeJava(), "/toolchain/runtime", "运行时 Java 版本不足", request, backend);
    }

    private static void compare(
            Integer required,
            Integer actual,
            String field,
            String message,
            BackendRequest request,
            FixtureBackend backend) {
        if (required != null && actual < required) {
            throw failure("AICL-BACKEND-TOOLCHAIN-MISSING", field, message, request, backend);
        }
    }

    private static List<BackendStep> validateAndOrderSteps(FixtureBackend backend, BackendRequest request) {
        List<BackendStep> steps = backend.steps();
        Map<String, BackendStep> byId = new HashMap<>();
        for (int index = 0; index < steps.size(); index++) {
            BackendStep step = steps.get(index);
            if (step.type() == null) {
                throw failure("AICL-BACKEND-STEP-INVALID", "/steps/" + index + "/type", "步骤类型未知", request, backend);
            }
            if (byId.putIfAbsent(step.id(), step) != null) {
                throw failure("AICL-BACKEND-DUPLICATE", "/steps/" + index + "/id", "步骤 ID 重复", request, backend);
            }
            for (String capability : step.requiredCapabilities()) {
                if (!backend.capabilities().contains(capability)) {
                    throw failure("AICL-BACKEND-CAPABILITY-MISSING", "/steps/" + index + "/requiredCapabilities",
                            "步骤所需能力缺失", request, backend);
                }
            }
        }

        Map<String, Integer> inDegree = new TreeMap<>();
        Map<String, Set<String>> dependents = new TreeMap<>();
        for (int index = 0; index < steps.size(); index++) {
            BackendStep step = steps.get(index);
            int knownPrerequisites = 0;
            Set<String> seen = new HashSet<>();
            for (int prerequisiteIndex = 0; prerequisiteIndex < step.prerequisiteIds().size(); prerequisiteIndex++) {
                String prerequisite = step.prerequisiteIds().get(prerequisiteIndex);
                if (!seen.add(prerequisite)) {
                    throw failure("AICL-BACKEND-STEP-INVALID", "/steps/" + index + "/prerequisites/" + prerequisiteIndex,
                            "步骤前置依赖重复", request, backend);
                }
                if (step.id().equals(prerequisite)) {
                    throw failure("AICL-BACKEND-STEP-INVALID", "/steps/" + index + "/prerequisites/" + prerequisiteIndex,
                            "步骤不得依赖自身", request, backend);
                }
                if (!byId.containsKey(prerequisite)) {
                    throw failure("AICL-BACKEND-STEP-INVALID", "/steps/" + index + "/prerequisites/" + prerequisiteIndex,
                            "步骤前置依赖不存在", request, backend);
                }
                knownPrerequisites++;
                dependents.computeIfAbsent(prerequisite, ignored -> new TreeSet<>()).add(step.id());
            }
            inDegree.put(step.id(), knownPrerequisites);
        }

        TreeSet<String> ready = new TreeSet<>();
        inDegree.forEach((id, degree) -> {
            if (degree == 0) {
                ready.add(id);
            }
        });
        List<BackendStep> ordered = new ArrayList<>();
        while (!ready.isEmpty()) {
            String id = ready.pollFirst();
            ordered.add(byId.get(id));
            for (String dependent : dependents.getOrDefault(id, Collections.emptySet())) {
                int degree = inDegree.merge(dependent, -1, Integer::sum);
                if (degree == 0) {
                    ready.add(dependent);
                }
            }
        }
        if (ordered.size() != steps.size()) {
            throw failure("AICL-BACKEND-STEP-CYCLE", "/steps", "步骤前置依赖存在循环", request, backend);
        }
        return List.copyOf(ordered);
    }

    private static boolean missing(String value) {
        return value == null || value.isBlank();
    }

    private static BackendException failure(
            String code,
            String fieldPath,
            String message,
            BackendRequest request,
            FixtureBackend backend) {
        String backendId = backend == null ? request == null ? null : request.backendId() : backend.backendId();
        String targetId = request == null ? null : request.targetId();
        String profileVersion = backend == null
                ? request == null ? null : request.profileVersion()
                : backend.profileVersion();
        String loader = request == null || request.loader() == null ? null : request.loader().value();
        return new BackendException(code, fieldPath, message, backendId, targetId, profileVersion, loader);
    }
}
