package cn.allinmc.loom.gradle;

import cn.allinmc.loom.gradle.internal.fixture.FixtureTaskRegistration;
import org.gradle.api.file.RegularFileProperty;

/** 规划器演练输入和目标槽位声明。 */
public abstract class PlannerSpec {
    private FixtureTaskRegistration fixtureTasks;

    public abstract RegularFileProperty getInput();

    /** 声明一个本地演练目标，并在配置阶段注册其固定任务骨架。 */
    public void target(String minecraftVersion, String loaderId) {
        if (fixtureTasks == null) {
            throw new IllegalStateException("规划器 fixture 任务尚未初始化");
        }
        fixtureTasks.registerTarget(minecraftVersion, loaderId);
    }

    void attachFixtureTasks(FixtureTaskRegistration registration) {
        fixtureTasks = registration;
    }
}
