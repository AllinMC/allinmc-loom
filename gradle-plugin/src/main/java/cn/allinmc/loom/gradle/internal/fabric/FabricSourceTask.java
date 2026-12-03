package cn.allinmc.loom.gradle.internal.fabric;

import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.work.DisableCachingByDefault;
import org.gradle.workers.WorkerExecutor;

/** 正式来源节点共享的执行守卫。 */
@DisableCachingByDefault(because = "正式来源任务基类只提供执行守卫，不产生独立的可缓存输出")
public abstract class FabricSourceTask extends DefaultTask {
    @Inject
    protected abstract WorkerExecutor getWorkerExecutor();

    @Input
    public abstract Property<Boolean> getFabricBuildEnabled();

    @Input
    public abstract Property<String> getSourceProblem();

    @Input
    public abstract Property<Boolean> getOffline();

    protected final boolean sourceAccessAllowed() {
        if (!getFabricBuildEnabled().getOrElse(false)) {
            return false;
        }
        String problem = getSourceProblem().get();
        if (!problem.isEmpty()) {
            throw new GradleException("AICL-BACKEND-UNSUPPORTED: " + problem);
        }
        if (getOffline().get()) {
            throw new GradleException("AICL-FABRIC-OFFLINE: 当前调用没有可离线复用的 Fabric 来源，请使用联网构建");
        }
        return true;
    }
}
