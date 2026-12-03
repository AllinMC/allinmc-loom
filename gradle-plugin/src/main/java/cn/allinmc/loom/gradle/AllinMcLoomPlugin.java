package cn.allinmc.loom.gradle;

import cn.allinmc.loom.api.LoomApi;
import cn.allinmc.loom.engine.EngineBoundary;
import cn.allinmc.loom.gradle.internal.fabric.FabricTaskRegistration;
import cn.allinmc.loom.gradle.internal.fixture.FixtureExecutionBudgets;
import cn.allinmc.loom.gradle.internal.fixture.FixtureTaskRegistration;
import cn.allinmc.loom.gradle.internal.loom.AbstractLoomMappingTask;
import cn.allinmc.loom.gradle.internal.loom.LoomPlanTask;
import cn.allinmc.loom.gradle.internal.loom.LoomResolveSourcesTask;
import cn.allinmc.loom.gradle.internal.loom.LoomUpdateDatabaseTask;
import cn.allinmc.loom.gradle.internal.loom.LoomUpdateLockTask;
import cn.allinmc.loom.gradle.internal.loom.LoomValidateDatabaseTask;
import cn.allinmc.loom.gradle.internal.loom.LoomValidationTask;
import cn.allinmc.loom.gradle.internal.service.InvocationWorkspaceService;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.file.Directory;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Provider;

/** AllinMC Loom 的公开 Gradle 插件入口。 */
public final class AllinMcLoomPlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        if (!LoomApi.PLUGIN_ID.equals(EngineBoundary.pluginId())) {
            throw new IllegalStateException("插件身份常量不一致");
        }
        LoomExtension extension =
                project.getExtensions().create(LoomApi.EXTENSION_NAME, LoomExtension.class, project.getObjects());
        extension.getPlanner().getInput().convention(
                project.getLayout().getProjectDirectory().file("fixtures/allinmc-loom.planner.json"));
        DatabaseSpec database = extension.getDatabase();
        SourceSpec sources = extension.getSources();
        Path projectDirectory = project.getProjectDir().toPath();
        database.getSnapshot().convention(
                project.getLayout().getProjectDirectory().file("gradle/allinmc-loom.database.json"));
        database.getDigest().convention(
                project.getLayout().getProjectDirectory().file("gradle/allinmc-loom.database.json.sha256"));
        database.getSchema().convention(
                project.getLayout().getProjectDirectory().file("schemas/target.schema.json"));
        database.getSummary().convention(
                project.getLayout().getBuildDirectory().file("reports/allinmc-loom/version-database-summary.json"));
        Path lockPath = projectDirectory.resolve("gradle/allinmc-loom.lock");
        var updateLockTask = project.getTasks().register(
                "loomUpdateLock",
                LoomUpdateLockTask.class,
                task -> {
                    task.setGroup("allinmc loom");
                    task.setDescription("显式重新选择并更新项目映射锁");
                    configureMappingTask(task, extension, database, project, projectDirectory, lockPath);
                });
        project.getTasks()
                .register(
                        "loomValidate",
                        LoomValidationTask.class,
                        task -> {
                            task.setGroup("allinmc loom");
                            task.setDescription("校验 loom DSL 并只读重放映射锁");
                            configureMappingTask(task, extension, database, project, projectDirectory, lockPath);
                            task.mustRunAfter(updateLockTask);
                        });
        project.getTasks()
                .register(
                        "loomValidateDatabase",
                        LoomValidateDatabaseTask.class,
                        task -> {
                            task.setGroup("allinmc loom");
                            task.setDescription("校验本地版本数据库快照、摘要和 Schema");
                            task.getSnapshotFile().set(database.getSnapshot());
                            task.getDigestFile().set(database.getDigest());
                            task.getSchemaFile().set(database.getSchema());
                            task.getSummaryFile().set(database.getSummary());
                        });
        var services = project.getGradle().getSharedServices();
        Provider<InvocationWorkspaceService> workspaceService = services.registerIfAbsent(
                "allinmcLoomInvocationWorkspace", InvocationWorkspaceService.class, spec -> {});
        Provider<String> planId = workspaceService.map(InvocationWorkspaceService::getWorkspaceId);
        Provider<String> planWorkspacePath = planId.map(id -> "allinmc-loom/plans/" + id);
        var planTask = project.getTasks()
                .register(
                        "loomPlan",
                        LoomPlanTask.class,
                        task -> {
                            task.setGroup("allinmc loom");
                            task.setDescription("在任务执行阶段生成确定性的构建计划");
                            task.getInput().set(extension.getPlanner().getInput());
                            task.getPlanId().set(planId);
                            task.getOutput().set(project.getLayout().getBuildDirectory()
                                    .dir(planWorkspacePath)
                                    .map(directory -> directory.file("build-plan.json")));
                        });
        ExecutionSpec execution = extension.getExecution();
        var fixtureTasks = new FixtureTaskRegistration(
                project.getTasks(), project.getLayout().getBuildDirectory(), planTask, planId, execution);
        extension.getPlanner().attachFixtureTasks(fixtureTasks);
        extension.getFabricBuild().getPublicationRoot().convention(
                project.getLayout().getBuildDirectory().dir("allinmc-loom/fabric-published"));
        extension.getFabricBuild().getMappingLock().convention(
                project.getLayout().getProjectDirectory().file("gradle/allinmc-loom.fabric-mapping.lock"));
        String projectPath = project.getPath();
        // 首次注册时 Gradle 即采样容量；这里只补本项目既有节点的服务用量，不改任务图。
        project.afterEvaluate(ignored -> fixtureTasks.bindBudgetUsage(
                FixtureExecutionBudgets.register(services, projectPath, execution)::declareUse));
        Provider<String> workspacePath = workspaceService
                .map(InvocationWorkspaceService::getWorkspaceId)
                .map(id -> "allinmc-loom/database/" + id);
        Provider<Directory> sourceWorkspace = project.getLayout().getBuildDirectory()
                .dir(planId.map(id -> "allinmc-loom/sources/" + id));
        var resolveSources = project.getTasks()
                .register(
                        "loomResolveSources",
                        LoomResolveSourcesTask.class,
                        task -> {
                            task.setGroup("allinmc loom");
                            task.setDescription("在任务执行阶段解析 Source Overlay 并生成 manifest");
                            task.getTargetId().set(sources.getTargetId());
                            task.getMinecraftVersion().set(extension.getMinecraft().getVersion().orElse(""));
                            task.getVersionFamily().set(sources.getVersionFamily());
                            task.getLoaderId().set(extension.getLoaders().getIds().map(ids -> ids.isEmpty() ? "" : ids.get(0)));
                            task.getSharedRoots().set(toProjectPaths(sources.getRoots(), projectDirectory));
                            task.getVersionedRoots().set(toProjectPaths(sources.getVersioned(), projectDirectory));
                            task.getLoaderRoots().set(toProjectPaths(sources.getLoaders(), projectDirectory));
                            task.getTargetRoots().set(toProjectPaths(sources.getTargets(), projectDirectory));
                            task.getSourceFiles().from(
                                    toProjectFiles(sources.getRoots(), projectDirectory),
                                    toProjectFiles(sources.getVersioned(), projectDirectory),
                                    toProjectFiles(sources.getLoaders(), projectDirectory),
                                    toProjectFiles(sources.getTargets(), projectDirectory));
                            task.getManifestFile().set(sourceWorkspace.map(directory -> directory.file("sources-manifest.json")));
                        });
        FabricTaskRegistration.register(
                project,
                project.getLayout().getBuildDirectory(),
                planId,
                extension.getFabricBuild(),
                extension.getMinecraft(),
                extension.getLoaders(),
                resolveSources,
                sourceWorkspace.map(directory -> directory.dir("selected")));
        project.getTasks()
                .register(
                        "loomUpdateDatabase",
                        LoomUpdateDatabaseTask.class,
                        task -> {
                            task.setGroup("allinmc loom");
                            task.setDescription("从声明的本地输入更新版本数据库输出");
                            task.getSourceSnapshot().set(database.getSnapshot());
                            task.getSourceDigest().set(database.getDigest());
                            task.getSchemaFile().set(database.getSchema());
                            task.getOutputSnapshot().set(
                                    project.getLayout().getBuildDirectory()
                                            .dir(workspacePath)
                                            .map(directory -> directory.file("database.json")));
                            task.getOutputDigest().set(
                                    project.getLayout().getBuildDirectory()
                                            .dir(workspacePath)
                                            .map(directory -> directory.file("database.json.sha256")));
                        });
    }

    private static void configureMappingTask(
            AbstractLoomMappingTask task,
            LoomExtension extension,
            DatabaseSpec database,
            Project project,
            Path projectDirectory,
            Path lockPath) {
        task.getMinecraftVersion().set(extension.getMinecraft().getVersion().orElse(""));
        task.getLoaderIds().set(extension.getLoaders().getIds());
        task.getParallel().set(extension.getExecution().getParallel());
        task.getMaxWorkers().set(extension.getExecution().getMaxWorkers());
        task.getMaxProcesses().set(extension.getExecution().getMaxProcesses());
        task.getMaxLegacyProcesses().set(extension.getExecution().getMaxLegacyProcesses());
        task.getFailFast().set(extension.getExecution().getFailFast());
        task.getMappingPolicy().set(extension.getMappings().getPolicy());
        task.getMappingOptions().set(extension.getMappings().getOptions());
        task.getSourceRoots().set(extension.getSources().getRoots());
        task.getCacheEnabled().set(extension.getCache().getEnabled());
        task.getFixtureCatalogDeclared().set(extension.getMappings().getFixtureCatalog().map(value -> true).orElse(false));
        task.getLockTarget().set("gradle/allinmc-loom.lock");
        task.getProjectDirectory().set(project.getLayout().getProjectDirectory());
        task.getLockFiles().from(lockPath.toFile());
        task.getFixtureCatalogFile().set(extension.getMappings().getFixtureCatalog());
        task.getFixtureCatalogFiles().from(extension.getMappings().getFixtureCatalog()
                .map(file -> List.of(file.getAsFile()))
                .orElse(List.of()));
        task.getDatabaseSnapshotFile().set(database.getSnapshot());
        task.getDatabaseDigestFile().set(database.getDigest());
        task.getDatabaseSchemaFile().set(database.getSchema());
        task.getDatabaseFiles().from(extension.getMappings().getFixtureCatalog()
                .map(ignored -> List.of(
                        database.getSnapshot().getAsFile(),
                        database.getDigest().getAsFile(),
                        database.getSchema().getAsFile()))
                .orElse(List.of()));
    }

    private static Provider<Map<String, String>> toProjectPaths(
            MapProperty<String, String> roots, Path projectDirectory) {
        return roots.map(values -> values.entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        entry -> projectDirectory.resolve(entry.getValue()).normalize().toString())));
    }

    private static Provider<List<String>> toProjectPaths(
            ListProperty<String> roots, Path projectDirectory) {
        return roots.map(paths -> paths.stream()
                .map(path -> projectDirectory.resolve(path).normalize().toString())
                .toList());
    }

    private static Provider<List<File>> toProjectFiles(
            ListProperty<String> roots, Path projectDirectory) {
        return roots.map(paths -> paths.stream()
                .map(path -> projectDirectory.resolve(path).normalize().toFile())
                .toList());
    }

    private static Provider<List<File>> toProjectFiles(
            MapProperty<String, String> roots, Path projectDirectory) {
        return roots.map(values -> values.values().stream()
                .map(path -> projectDirectory.resolve(path).normalize().toFile())
                .toList());
    }
}
