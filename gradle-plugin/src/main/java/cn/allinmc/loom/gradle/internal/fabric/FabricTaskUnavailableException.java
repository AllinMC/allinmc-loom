package cn.allinmc.loom.gradle.internal.fabric;

import org.gradle.api.GradleException;

/** 正式 Fabric 任务链尚未具备完整输入时的稳定失败。 */
final class FabricTaskUnavailableException extends GradleException {
    private static final long serialVersionUID = 1L;

    FabricTaskUnavailableException(String step) {
        super("AICL-FABRIC-TASK-UNAVAILABLE: 正式 Fabric 任务链尚未接入真实 " + step);
    }
}
