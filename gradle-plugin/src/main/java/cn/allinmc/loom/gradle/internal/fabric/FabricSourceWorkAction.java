package cn.allinmc.loom.gradle.internal.fabric;

import cn.allinmc.loom.engine.FabricMappingLockWorkflow;
import cn.allinmc.loom.engine.FabricSourcePreparation;
import cn.allinmc.loom.engine.JdkFabricExecutionTransport;
import java.nio.file.Path;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkAction;
import org.gradle.workers.WorkParameters;

/** 在任务执行期处理正式来源；不从 Gradle DSL 接收 URL 或 HTTP 客户端。 */
public abstract class FabricSourceWorkAction implements WorkAction<FabricSourceWorkAction.Parameters> {

    public interface Parameters extends WorkParameters {
        Property<Boolean> getRefreshLock();

        RegularFileProperty getMappingLock();

        DirectoryProperty getOutputDirectory();
    }

    @Override
    public void execute() {
        var transport = JdkFabricExecutionTransport.forOfficialArtifacts();
        Path mappingLock = getParameters().getMappingLock().get().getAsFile().toPath();
        if (getParameters().getRefreshLock().get()) {
            new FabricMappingLockWorkflow(transport).resolveAndWrite(mappingLock);
        } else {
            Path output = getParameters().getOutputDirectory().get().getAsFile().toPath();
            new FabricSourcePreparation(transport).prepare(mappingLock, output);
        }
    }

    /** 正式准备单独接收可选缓存根；锁更新不接收这些输入。 */
    public abstract static class Prepare implements WorkAction<Prepare.Parameters> {
        private static final Logger LOGGER = Logging.getLogger(Prepare.class);

        public interface Parameters extends WorkParameters {
            RegularFileProperty getMappingLock();

            DirectoryProperty getOutputDirectory();

            Property<String> getWcpeCacheDirectory();

            Property<String> getWcpeGradleUserHome();
        }

        @Override
        public void execute() {
            var parameters = getParameters();
            Path mappingLock = parameters.getMappingLock().get().getAsFile().toPath();
            Path output = parameters.getOutputDirectory().get().getAsFile().toPath();
            new FabricSourcePreparation(JdkFabricExecutionTransport.forOfficialArtifacts()).prepare(
                    mappingLock, output, parameters.getWcpeCacheDirectory().getOrNull(),
                    parameters.getWcpeGradleUserHome().getOrNull(), LOGGER::info);
        }
    }
}
