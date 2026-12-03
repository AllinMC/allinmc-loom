package cn.allinmc.loom.gradle.internal.fabric;

import java.io.File;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;
import org.gradle.workers.WorkQueue;
import org.gradle.workers.WorkerExecutor;

/** 仅供真实 remap TestKit 探针使用的 process-isolated 任务。 */
@DisableCachingByDefault(because = "探针报告包含本次 Gradle 主进程和 Worker 的进程标识")
public abstract class FabricRemapProbeTask extends DefaultTask {
    @Inject
    protected abstract WorkerExecutor getWorkerExecutor();

    @InputFile
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getInput();

    @InputFile
    @PathSensitive(PathSensitivity.ABSOLUTE)
    public abstract RegularFileProperty getMappings();

    @OutputFile
    public abstract RegularFileProperty getOutput();

    @OutputFile
    public abstract RegularFileProperty getResult();

    @Classpath
    public abstract ConfigurableFileCollection getToolchainClasspath();

    @TaskAction
    public void executeProbe() {
        File input = getInput().getAsFile().get();
        File mappings = getMappings().getAsFile().get();
        File output = getOutput().getAsFile().get();
        File result = getResult().getAsFile().get();
        long hostPid = ProcessHandle.current().pid();
        WorkQueue queue = getWorkerExecutor().processIsolation(spec -> spec.getClasspath().from(getToolchainClasspath()));
        queue.submit(FabricRemapWorkAction.class, parameters -> {
            parameters.getInput().fileValue(input);
            parameters.getMappings().fileValue(mappings);
            parameters.getOutput().fileValue(output);
            parameters.getResult().fileValue(result);
            parameters.getHostPid().set(hostPid);
            parameters.getNamespace().set("named");
        });
    }
}
