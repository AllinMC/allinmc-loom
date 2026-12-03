package cn.allinmc.loom.gradle.internal.service;

import java.util.UUID;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/** 为当前 Gradle 调用提供唯一工作区标识，不承担锁或去重职责。 */
public abstract class InvocationWorkspaceService
        implements BuildService<BuildServiceParameters.None>, AutoCloseable {
    private final String workspaceId = UUID.randomUUID().toString();

    public String getWorkspaceId() {
        return workspaceId;
    }

    @Override
    public void close() {
        // 工作区生命周期由任务输出和 Gradle 管理。
    }
}
