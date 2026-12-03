package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.fabric.server.FabricServerRun;
import java.nio.file.Path;
import java.time.Duration;

/** 在独占调用目录内监督可信模组的 Linux 服务端验收，不提供通用命令或沙箱。 */
public final class FabricServerRunner {
    private final FabricServerRun implementation;

    public FabricServerRunner() {
        this(Duration.ofSeconds(240), Duration.ofSeconds(30), 4 * 1024 * 1024, 16 * 1024, 21);
    }

    FabricServerRunner(Duration startupTimeout, Duration stopTimeout, int logLimit, int lineLimit,
            int requiredJavaFeature) {
        implementation = new FabricServerRun(startupTimeout, stopTimeout, logLimit, lineLimit, requiredJavaFeature);
    }

    /** 由显式选中的运行工具链提供，不向报告写入启动器路径。 */
    public record JavaIdentity(int feature, String vendor, String runtimeVersion) {
    }

    public void run(FabricServerInputs inputs, Path launcher, JavaIdentity java, String invocationId, String targetToken) {
        implementation.run(inputs, launcher, java, invocationId, targetToken);
    }
}
