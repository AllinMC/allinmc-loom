package cn.allinmc.loom.model;

import java.util.Optional;

/** Fabric fixture 执行结果，不表示真实构件已经生成。 */
public record FabricBuildResult(
        boolean success, ManifestResult manifest, Optional<Artifact> artifact, Status status) {
    public FabricBuildResult(boolean success, ManifestResult manifest, Optional<Artifact> artifact) {
        this(success, manifest, artifact, success ? Status.FIXTURE_ONLY : Status.FAILED);
    }

    public FabricBuildResult {
        if (manifest == null || artifact == null || status == null) {
            throw new IllegalArgumentException("构建结果的状态、清单和构件字段不能为空");
        }
        artifact = artifact.isEmpty() ? Optional.empty() : Optional.of(artifact.get());
        if (status == Status.FIXTURE_ONLY
                && (!success || manifest.isCommitted() || artifact.isPresent())) {
            throw new IllegalArgumentException("fixture-only 结果必须成功、未提交且不含构件");
        }
        if (status == Status.FAILED && (success || manifest.isCommitted() || artifact.isPresent())) {
            throw new IllegalArgumentException("失败结果不得提交清单或携带构件");
        }
    }

    public static FabricBuildResult failed() {
        return new FabricBuildResult(false, new ManifestResult(false), Optional.empty(), Status.FAILED);
    }

    public static FabricBuildResult fixtureOnly() {
        return new FabricBuildResult(true, new ManifestResult(false), Optional.empty(), Status.FIXTURE_ONLY);
    }

    public boolean isUnverified() {
        return status == Status.FIXTURE_ONLY;
    }

    public enum Status {
        FIXTURE_ONLY,
        FAILED
    }

    /** 清单发布状态的最小纯值投影。 */
    public record ManifestResult(boolean isCommitted) {
    }
}
