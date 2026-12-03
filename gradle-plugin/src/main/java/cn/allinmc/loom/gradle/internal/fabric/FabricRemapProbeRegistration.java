package cn.allinmc.loom.gradle.internal.fabric;

import java.io.File;
import java.util.List;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;

/** 为 TestKit 提供的内部真实 remap Worker 探针，不属于公共 DSL。 */
public final class FabricRemapProbeRegistration {
    private FabricRemapProbeRegistration() {
    }

    public static void register(Project project, File input, File mappings, File output, File result) {
        Configuration toolchain = project.getConfigurations().maybeCreate("fabricToolchain");
        project.getDependencies().add("fabricToolchain", "net.fabricmc:tiny-remapper:0.15.0");
        project.getDependencies().add("fabricToolchain", "net.fabricmc:mapping-io:0.7.1");
        registerTask(project, toolchain, input, mappings, output, result);
    }

    public static void register(
            Project project, File input, File mappings, File output, File result, List<File> toolchainFiles) {
        Configuration toolchain = project.getConfigurations().maybeCreate("fabricToolchain");
        toolchain.getDependencies().clear();
        project.getDependencies().add("fabricToolchain", project.files(toolchainFiles));
        registerTask(project, toolchain, input, mappings, output, result);
    }

    private static void registerTask(
            Project project, Configuration toolchain, File input, File mappings, File output, File result) {
        project.getTasks().register("fabricRemapProbe", FabricRemapProbeTask.class, task -> {
            task.getInput().set(input);
            task.getMappings().set(mappings);
            task.getOutput().set(output);
            task.getResult().set(result);
            task.getToolchainClasspath().from(toolchain);
        });
    }
}
