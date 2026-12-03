package cn.allinmc.loom.gradle.internal.fixture;

import cn.allinmc.loom.engine.FixtureExecutionException;
import cn.allinmc.loom.engine.FixtureExecutionPlan;
import cn.allinmc.loom.engine.PlannerFixtureLoader;
import cn.allinmc.loom.model.PlannerRequest;
import java.nio.file.Path;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 守门任务仅发布本次调用中通过重放与槽位绑定校验的原计划字节。 */
@DisableCachingByDefault(because = "受检计划只在本次调用的工作区中有效")
public abstract class LoomCheckFixturePlanTask extends DefaultTask {
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getPlan();

    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getFixture();

    @Input
    public abstract Property<String> getExpectedPlanId();

    @Input
    public abstract Property<Integer> getMaxWorkers();

    @Input
    public abstract Property<Integer> getMaxProcesses();

    @Input
    public abstract ListProperty<String> getDeclaredTargets();

    @Internal
    public abstract DirectoryProperty getWorkspace();

    @OutputFile
    public abstract RegularFileProperty getAcceptedPlan();

    @TaskAction
    public void checkPlan() {
        // 即使计划没有节点，仍要求两种容量都经受管配置校验。
        getMaxWorkers().get();
        getMaxProcesses().get();
        String expectedPlanId = getExpectedPlanId().get();
        var workspace = FixtureTaskFiles.workspace(FixtureGradlePaths.path(getWorkspace()), expectedPlanId);
        var accepted = workspace.acceptedPlan(FixtureGradlePaths.path(getAcceptedPlan()));
        byte[] original = FixtureTaskFiles.readPlan(FixtureGradlePaths.path(getPlan()));
        PlannerRequest request = loadFixture(FixtureGradlePaths.path(getFixture()));
        var slots = FixtureTaskFiles.declaredSlots(getDeclaredTargets().get(),
                "AICL-EXECUTION-TARGET-MISMATCH", "/content/requestedTargets");
        FixtureExecutionPlan.verify(original, request, expectedPlanId, slots);
        accepted.publish(original);
    }

    private static PlannerRequest loadFixture(Path path) {
        try {
            return PlannerFixtureLoader.load(path);
        } catch (IllegalArgumentException | SecurityException exception) {
            throw new FixtureExecutionException(FixtureTaskFiles.PLAN_INVALID, "/content",
                    "无法从本次调用的已声明 fixture 重放计划");
        }
    }
}
