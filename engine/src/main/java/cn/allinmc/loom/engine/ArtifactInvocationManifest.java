package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.diagnostics.DiagnosticPaths;
import java.util.regex.Pattern;

/** 表示一次调用与一个目标的不可变构件清单。 */
public record ArtifactInvocationManifest(
        int schema,
        String invocationId,
        String targetToken,
        Status status,
        Artifact artifact,
        Inputs inputs,
        Diagnostic diagnostic) {
    private static final Pattern UUID = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(?![A-Za-z0-9])");
    private static final Pattern PID = Pattern.compile("(?i)(?:\\bpid\\b|\\bprocess(?:Id| ID)?\\b)\\s*[=:]?\\s*\\d+");
    private static final Pattern TIMESTAMP = Pattern.compile(
            "(?:\\b\\d{4}-\\d{2}-\\d{2}(?:[T ]\\d{2}:\\d{2}(?::\\d{2}(?:\\.\\d{1,9})?)?(?:Z|[+-]\\d{2}:?\\d{2})?)?\\b|\\b\\d{10,13}\\b)");

    public ArtifactInvocationManifest {
        if (schema != 1) {
            throw ArtifactManifestException.of(
                    ArtifactManifestException.VERSION_CODE, "schema", "只支持清单版本 1");
        }
        invocationId = ArtifactPathRules.token(invocationId, "invocationId");
        targetToken = ArtifactPathRules.token(targetToken, "targetToken");
        if (status == null) {
            throw ArtifactManifestException.of(
                    ArtifactManifestException.FORMAT_CODE, "status", "状态不能为空");
        }
        if (inputs != null && inputs.targetIdentity() != null
                && !targetToken.equals(inputs.targetIdentity())) {
            throw ArtifactManifestException.of(
                    ArtifactManifestException.SEMANTICS_CODE,
                    "inputs.targetIdentity",
                    "目标身份必须与清单目标一致");
        }
        if (status == Status.FAILED && diagnostic == null) {
            throw ArtifactManifestException.of(
                    ArtifactManifestException.SEMANTICS_CODE,
                    "diagnostic",
                    "失败状态必须包含诊断");
        }
        if (status != Status.FAILED && diagnostic != null) {
            throw ArtifactManifestException.of(
                    ArtifactManifestException.SEMANTICS_CODE,
                    "diagnostic",
                    "非失败状态不得包含诊断");
        }
        if ((status == Status.VERIFIED || status == Status.COMMITTED) && artifact == null) {
            throw ArtifactManifestException.of(
                    ArtifactManifestException.SEMANTICS_CODE,
                    "artifact",
                    "已验证或已提交状态必须包含构件");
        }
        if (artifact != null) {
            validateArtifactRange(artifact, invocationId, targetToken);
        }
    }

    private static void validateArtifactRange(Artifact artifact, String invocationId, String targetToken) {
        String path = artifact.relativePath();
        String digest = artifact.sha256();
        if (artifact.storageKind() == ArtifactPublicationResult.StorageKind.SHARED) {
            String expected = "objects/sha256/" + digest.substring(0, 2) + "/" + digest + ".jar";
            if (!expected.equals(path)) {
                throw ArtifactManifestException.of(
                        ArtifactManifestException.SEMANTICS_CODE,
                        "artifact.relativePath",
                        "共享构件路径必须由摘要派生");
            }
        } else {
            String prefix = "invocations/" + invocationId + "/targets/" + targetToken + "/outputs/artifact-";
            if (!path.startsWith(prefix) || !path.equals(prefix + digest + ".jar")) {
                throw ArtifactManifestException.of(
                        ArtifactManifestException.SEMANTICS_CODE,
                        "artifact.relativePath",
                        "私有构件路径必须位于当前目标 outputs 且由摘要派生");
            }
        }
    }

    public enum Status {
        PREPARED,
        VERIFIED,
        COMMITTED,
        FAILED
    }

    public record Artifact(
            ArtifactPublicationResult.StorageKind storageKind,
            String relativePath,
            String sha256,
            long size) {
        public Artifact {
            if (storageKind == null) {
                throw ArtifactManifestException.of(
                        ArtifactManifestException.FORMAT_CODE, "artifact.storageKind", "存储范围不能为空");
            }
            relativePath = ArtifactPathRules.relativePath(relativePath, "artifact.relativePath");
            sha256 = ArtifactPathRules.digest(sha256, "artifact.sha256");
            if (size <= 0) {
                throw ArtifactManifestException.of(
                        ArtifactManifestException.FORMAT_CODE, "artifact.size", "构件大小必须是正整数");
            }
        }
    }

    public record Inputs(String inputKey, String planSha256, String targetIdentity) {
        public Inputs {
            if (inputKey != null) {
                inputKey = ArtifactPathRules.digest(inputKey, "inputs.inputKey");
            }
            if (planSha256 != null) {
                planSha256 = ArtifactPathRules.digest(planSha256, "inputs.planSha256");
            }
            if (targetIdentity != null) {
                targetIdentity = ArtifactPathRules.token(targetIdentity, "inputs.targetIdentity");
            }
        }
    }

    public record Diagnostic(String code, String fieldPath, String message) {
        public Diagnostic {
            code = ArtifactPathRules.text(code, "diagnostic.code", 128);
            fieldPath = ArtifactPathRules.text(fieldPath, "diagnostic.fieldPath", 512);
            message = ArtifactPathRules.text(message, "diagnostic.message", 4096);
            if (UUID.matcher(message).find() || DiagnosticPaths.containsManifestOrLockPath(message)
                    || PID.matcher(message).find()
                    || TIMESTAMP.matcher(message).find()) {
                throw ArtifactManifestException.of(
                        ArtifactManifestException.SEMANTICS_CODE,
                        "diagnostic.message",
                        "诊断消息不得包含机器路径、进程标识、随机标识或时间信息");
            }
        }
    }
}
