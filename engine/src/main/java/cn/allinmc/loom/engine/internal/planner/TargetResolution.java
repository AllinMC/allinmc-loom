package cn.allinmc.loom.engine.internal.planner;

import cn.allinmc.loom.model.BackendCapabilitySnapshot;
import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.JavaAvailability;
import cn.allinmc.loom.model.JavaRoleRequirements;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingResolutionDecision;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.OverlayManifest;
import cn.allinmc.loom.model.PlannerDiagnostic;
import cn.allinmc.loom.model.PlannerDiagnosticCode;
import cn.allinmc.loom.model.PlannerMappingIdentity;
import cn.allinmc.loom.model.PlannerPolicy;
import cn.allinmc.loom.model.PlannerRequest;
import cn.allinmc.loom.model.PlannerResolution;
import cn.allinmc.loom.model.PlannerTargetIdentity;
import cn.allinmc.loom.model.PlannerTargetInput;
import cn.allinmc.loom.model.ResolvedTarget;
import cn.allinmc.loom.model.SkippedTarget;
import cn.allinmc.loom.model.VersionRecord;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 只消费内存快照和显式能力的纯目标解析器。 */
public final class TargetResolution {
    private TargetResolution() {
    }

    public static PlannerResolution resolve(PlannerRequest request) {
        Map<String, List<PlannerTargetInput>> inputsByRecordId = groupInputs(request);
        Map<String, List<VersionRecord>> recordsById = groupRecords(request);
        List<LoomTarget> targets = request.snapshot().targets().stream()
                .sorted(Comparator.comparing(TargetResolution::targetId))
                .toList();
        List<ResolvedTarget> resolved = new ArrayList<>();
        List<SkippedTarget> skipped = new ArrayList<>();
        List<PlannerDiagnostic> diagnostics = new ArrayList<>();

        for (LoomTarget target : targets) {
            String targetId = targetId(target);
            List<PlannerDiagnostic> targetDiagnostics = new ArrayList<>();
            List<VersionRecord> targetRecords = request.database().records().stream()
                    .filter(record -> target.minecraftVersion().equals(record.minecraft()) && target.loader() == record.loader())
                    .sorted(Comparator.comparing(VersionRecord::id))
                    .toList();
            if (countTarget(targets, target) > 1) {
                targetDiagnostics.add(diagnostic(PlannerDiagnosticCode.TARGET_INPUT_DUPLICATE, targetId,
                        "/snapshot/targets", "同一 Minecraft 与 Loader 目标重复声明"));
            }

            VersionRecord record = selectRecord(target, targetRecords, inputsByRecordId, recordsById, targetDiagnostics);
            PlannerTargetInput input = record == null ? null : selectInput(record, inputsByRecordId, targetId, targetDiagnostics);
            if (record == null) {
                if (targetDiagnostics.isEmpty()) {
                    targetDiagnostics.add(diagnostic(PlannerDiagnosticCode.TARGET_UNAVAILABLE, targetId,
                            "/database/records", "请求目标没有可绑定的数据库记录"));
                }
            } else {
                validateRecord(record, input, request, targetId, targetDiagnostics);
            }

            diagnostics.addAll(targetDiagnostics);
            List<PlannerDiagnostic> blocking = targetDiagnostics.stream()
                    .filter(item -> item.code() != PlannerDiagnosticCode.TARGET_UNVERIFIED
                            || !request.policy().allowUnverified())
                    .toList();
            if (record != null && input != null && blocking.isEmpty()) {
                resolved.add(resolvedTarget(record, input, request.javaAvailability()));
            } else {
                skipped.add(new SkippedTarget(targetId, record == null ? null : record.id(), targetDiagnostics));
            }
        }
        return new PlannerResolution(resolved, skipped, diagnostics);
    }

    private static VersionRecord selectRecord(
            LoomTarget target,
            List<VersionRecord> targetRecords,
            Map<String, List<PlannerTargetInput>> inputsByRecordId,
            Map<String, List<VersionRecord>> recordsById,
            List<PlannerDiagnostic> diagnostics) {
        List<VersionRecord> bound = targetRecords.stream()
                .filter(record -> inputsByRecordId.containsKey(record.id()))
                .toList();
        if (bound.size() == 1) {
            if (recordsById.getOrDefault(bound.get(0).id(), List.of()).size() == 1) {
                return bound.get(0);
            }
            diagnostics.add(diagnostic(PlannerDiagnosticCode.TARGET_INPUT_DUPLICATE, targetId(target),
                    "/database/records/" + bound.get(0).id(), "数据库记录 ID 重复，无法唯一绑定目标"));
            return null;
        }
        if (bound.size() > 1) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.TARGET_INPUT_DUPLICATE, targetId(target),
                    "/targetInputs", "同一目标绑定了多个数据库记录"));
            return null;
        }
        if (targetRecords.isEmpty()) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.TARGET_UNAVAILABLE, targetId(target),
                    "/database/records", "请求目标没有数据库记录"));
            return null;
        }
        String targetRecordId = inputsByRecordId.keySet().stream()
                .filter(recordId -> recordsById.getOrDefault(recordId, List.of()).stream()
                        .anyMatch(record -> target.minecraftVersion().equals(record.minecraft())
                                && target.loader() == record.loader()))
                .findFirst().orElse(null);
        if (targetRecordId == null) {
            boolean loaderMismatch = inputsByRecordId.keySet().stream()
                    .flatMap(recordId -> recordsById.getOrDefault(recordId, List.of()).stream())
                    .anyMatch(record -> target.minecraftVersion().equals(record.minecraft()) && target.loader() != record.loader());
            if (loaderMismatch) {
                diagnostics.add(diagnostic(PlannerDiagnosticCode.LOADER_NO_RELEASE, targetId(target),
                        "/targetInputs/recordId", "Planner 输入绑定的 Loader 与请求目标不匹配"));
            } else {
                diagnostics.add(diagnostic(PlannerDiagnosticCode.TARGET_UNAVAILABLE, targetId(target),
                        "/targetInputs", "请求目标没有绑定唯一数据库记录"));
            }
        }
        return null;
    }

    private static PlannerTargetInput selectInput(
            VersionRecord record,
            Map<String, List<PlannerTargetInput>> inputsByRecordId,
            String targetId,
            List<PlannerDiagnostic> diagnostics) {
        List<PlannerTargetInput> inputs = inputsByRecordId.getOrDefault(record.id(), List.of());
        if (inputs.size() != 1) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.TARGET_INPUT_DUPLICATE, targetId,
                    "/targetInputs/" + record.id(), "同一 recordId 的 Planner 输入重复"));
            return null;
        }
        return inputs.get(0);
    }

    private static void validateRecord(
            VersionRecord record,
            PlannerTargetInput input,
            PlannerRequest request,
            String targetId,
            List<PlannerDiagnostic> diagnostics) {
        PlannerPolicy policy = request.policy();
        DatabaseStatus status = record.status();
        boolean statusAllowed = status == DatabaseStatus.UNVERIFIED
                ? policy.allowUnverified()
                : policy.allowedStatuses().contains(status);
        if (status == DatabaseStatus.UNSUPPORTED || !statusAllowed) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.TARGET_STATUS_NOT_ALLOWED, targetId,
                    "/database/records/" + record.id() + "/status", "目标状态不在 Planner 允许集合中"));
        }
        if (status == DatabaseStatus.UNVERIFIED) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.TARGET_UNVERIFIED, targetId,
                    "/database/records/" + record.id() + "/status", "目标仍处于 unverified 状态"));
        }
        if (record.loaderVersion() == null || record.loaderVersion().isBlank()) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.LOADER_NO_RELEASE, targetId,
                    "/database/records/" + record.id() + "/loaderVersion", "数据库记录没有可验证的 Loader 发行版本"));
        }
        validateJava(record.java(), request.javaAvailability(), targetId, record.id(), diagnostics);
        validateMapping(input == null ? null : input.mapping(), targetId, diagnostics);
        validateOverlay(input == null ? null : input.overlay(), record, targetId, diagnostics);
        validateBackend(input == null ? null : input.backend(), record, policy, targetId, diagnostics);
    }

    private static void validateJava(
            JavaRoleRequirements required,
            JavaAvailability available,
            String targetId,
            String recordId,
            List<PlannerDiagnostic> diagnostics) {
        if (required == null) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.JAVA_TOOLCHAIN_MISSING, targetId,
                    "/database/records/" + recordId + "/java", "目标没有完整的 Java 角色要求"));
            return;
        }
        if (available.hostJava() < required.hostMin()) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.JAVA_TOOLCHAIN_MISSING, targetId,
                    "/database/records/" + recordId + "/java/hostMin", "Gradle 主机 Java 不满足目标最低版本"));
        }
        if (required.compiler() != null && !available.compilerJavas().contains(required.compiler())) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.JAVA_TOOLCHAIN_MISSING, targetId,
                    "/database/records/" + recordId + "/java/compiler", "编译 Java 工具链不可用"));
        }
        if (required.runtime() != null && !available.runtimeJavas().contains(required.runtime())) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.JAVA_TOOLCHAIN_MISSING, targetId,
                    "/database/records/" + recordId + "/java/runtime", "运行时 Java 工具链不可用"));
        }
        if (required.worker() != null && !available.workerJavas().contains(required.worker())) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.JAVA_TOOLCHAIN_MISSING, targetId,
                    "/database/records/" + recordId + "/java/worker", "后端 Worker Java 工具链不可用"));
        }
    }

    private static void validateMapping(
            MappingResolutionDecision mapping,
            String targetId,
            List<PlannerDiagnostic> diagnostics) {
        if (mapping == null || mapping.resolution() == null || mapping.resolution().candidate() == null
                || mapping.resolution().candidate().selection() == null || mapping.evaluations().isEmpty()) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.MAPPING_NO_PATH, targetId,
                    "/targetInput/mapping", "没有可用的映射解析路径"));
            return;
        }
        MappingSelection selection = mapping.resolution().candidate().selection();
        if (blank(selection.providerId()) || blank(selection.mappingVersion()) || blank(selection.sourceNamespace())
                || blank(selection.targetNamespace()) || !validSha256(selection.contentSha256())) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.MAPPING_NO_PATH, targetId,
                    "/targetInput/mapping/resolution/candidate/selection", "映射锁定身份不完整"));
        }
    }

    private static void validateOverlay(
            OverlayManifest overlay,
            VersionRecord record,
            String targetId,
            List<PlannerDiagnostic> diagnostics) {
        if (overlay == null) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.OVERLAY_MISSING, targetId,
                    "/targetInput/overlay", "目标没有 Source Overlay manifest"));
            return;
        }
        if (!targetId.equals(overlay.targetId()) || !record.minecraft().equals(overlay.minecraftVersion())
                || record.loader() != overlay.loader() || !validSha256(overlay.contentSha256())) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.OVERLAY_MISSING, targetId,
                    "/targetInput/overlay", "Source Overlay manifest 与目标身份不匹配"));
        }
    }

    private static void validateBackend(
            BackendCapabilitySnapshot backend,
            VersionRecord record,
            PlannerPolicy policy,
            String targetId,
            List<PlannerDiagnostic> diagnostics) {
        if (backend == null && !policy.requireBackend() && policy.requiredBackendCapabilities().isEmpty()) {
            return;
        }
        if (record.backend() == null || record.backend().isBlank() || backend == null) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.BACKEND_CAPABILITY_MISSING, targetId,
                    "/targetInput/backend", "目标没有可用的显式后端能力"));
            return;
        }
        if (!record.backend().equals(backend.backendId())
                || !backend.capabilities().containsAll(policy.requiredBackendCapabilities())) {
            diagnostics.add(diagnostic(PlannerDiagnosticCode.BACKEND_CAPABILITY_MISSING, targetId,
                    "/targetInput/backend/capabilities", "后端未声明目标所需能力"));
        }
    }

    private static ResolvedTarget resolvedTarget(
            VersionRecord record,
            PlannerTargetInput input,
            JavaAvailability javaAvailability) {
        MappingSelection selection = input.mapping().resolution().candidate().selection();
        PlannerMappingIdentity mappingIdentity = new PlannerMappingIdentity(
                selection.providerId(), selection.mappingVersion(), selection.sourceNamespace(),
                selection.targetNamespace(), selection.contentSha256());
        String backendProfile = input.backend() == null
                ? null
                : input.backend().backendId() + "@" + input.backend().profileVersion();
        PlannerTargetIdentity identity = new PlannerTargetIdentity(
                record.minecraft(), record.loader(), record.loaderVersion(), backendProfile, mappingIdentity);
        return new ResolvedTarget(identity, record.id(), record, input.mapping(), input.overlay(), input.backend(), javaAvailability);
    }

    private static Map<String, List<PlannerTargetInput>> groupInputs(PlannerRequest request) {
        Map<String, List<PlannerTargetInput>> grouped = new HashMap<>();
        for (PlannerTargetInput input : request.targetInputs()) {
            grouped.computeIfAbsent(input.recordId(), ignored -> new ArrayList<>()).add(input);
        }
        return grouped;
    }

    private static Map<String, List<VersionRecord>> groupRecords(PlannerRequest request) {
        Map<String, List<VersionRecord>> grouped = new HashMap<>();
        for (VersionRecord record : request.database().records()) {
            grouped.computeIfAbsent(record.id(), ignored -> new ArrayList<>()).add(record);
        }
        return grouped;
    }

    private static int countTarget(List<LoomTarget> targets, LoomTarget candidate) {
        return (int) targets.stream().filter(target -> target.equals(candidate)).count();
    }

    private static String targetId(LoomTarget target) {
        return target.loader().value() + "-" + target.minecraftVersion();
    }

    private static PlannerDiagnostic diagnostic(PlannerDiagnosticCode code, String targetId, String fieldPath, String message) {
        return new PlannerDiagnostic(code, targetId, fieldPath, message);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean validSha256(String value) {
        return value != null && value.matches("[0-9a-fA-F]{64}");
    }
}
