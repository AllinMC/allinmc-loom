package cn.allinmc.loom.gradle;

import groovy.lang.Closure;
import javax.inject.Inject;
import org.gradle.api.Action;
import org.gradle.api.model.ObjectFactory;

/** AllinMC Loom 的托管 DSL 根扩展。 */
public class LoomExtension {
    private final MinecraftSpec minecraft;
    private final LoaderSpec loaders;
    private final MappingSpec mappings;
    private final SourceSpec sources;
    private final ExecutionSpec execution;
    private final CacheSpec cache;
    private final DatabaseSpec database;
    private final PlannerSpec planner;
    private final FabricBuildSpec fabricBuild;

    @Inject
    public LoomExtension(ObjectFactory objects) {
        minecraft = objects.newInstance(MinecraftSpec.class);
        loaders = objects.newInstance(LoaderSpec.class);
        mappings = objects.newInstance(MappingSpec.class);
        sources = objects.newInstance(SourceSpec.class);
        execution = objects.newInstance(ExecutionSpec.class);
        cache = objects.newInstance(CacheSpec.class);
        database = objects.newInstance(DatabaseSpec.class);
        planner = objects.newInstance(PlannerSpec.class);
        fabricBuild = objects.newInstance(FabricBuildSpec.class);

        loaders.getIds().convention(java.util.List.of());
        mappings.getPolicy().convention("auto");
        mappings.getOptions().convention(java.util.Map.of());
        sources.getRoots().convention(java.util.List.of());
        sources.getVersionFamily().convention("");
        sources.getTargetId().convention("");
        sources.getVersioned().convention(java.util.Map.of());
        sources.getLoaders().convention(java.util.Map.of());
        sources.getTargets().convention(java.util.Map.of());
        cache.getEnabled().convention(true);
        execution.getParallel().convention(true);
        execution.getMaxWorkers().convention(8);
        execution.getMaxProcesses().convention(3);
        execution.getMaxLegacyProcesses().convention(1);
        execution.getFailFast().convention(false);
        fabricBuild.getEnabled().convention(false);
        fabricBuild.getServerSmokeEnabled().convention(false);
        fabricBuild.getMode().convention("local");
        fabricBuild.getTargetNamespace().convention("named");
        fabricBuild.getCompilerRelease().convention(21);
        fabricBuild.getCompilerArguments().convention(java.util.List.of());
        fabricBuild.getSourceRoots().convention(java.util.List.of());
        fabricBuild.getClasspath().convention(java.util.List.of());
    }

    public MinecraftSpec getMinecraft() {
        return minecraft;
    }

    public LoaderSpec getLoaders() {
        return loaders;
    }

    public MappingSpec getMappings() {
        return mappings;
    }

    public SourceSpec getSources() {
        return sources;
    }

    public ExecutionSpec getExecution() {
        return execution;
    }

    public CacheSpec getCache() {
        return cache;
    }

    public DatabaseSpec getDatabase() {
        return database;
    }

    public PlannerSpec getPlanner() {
        return planner;
    }

    public FabricBuildSpec getFabricBuild() {
        return fabricBuild;
    }

    public void minecraft(Action<? super MinecraftSpec> action) {
        action.execute(minecraft);
    }

    public void minecraft(Closure<?> closure) {
        configure(closure, minecraft);
    }

    public void loaders(Action<? super LoaderSpec> action) {
        action.execute(loaders);
    }

    public void loaders(Closure<?> closure) {
        configure(closure, loaders);
    }

    public void mappings(Action<? super MappingSpec> action) {
        action.execute(mappings);
    }

    public void mappings(Closure<?> closure) {
        configure(closure, mappings);
    }

    public void sources(Action<? super SourceSpec> action) {
        action.execute(sources);
    }

    public void sources(Closure<?> closure) {
        configure(closure, sources);
    }

    public void execution(Action<? super ExecutionSpec> action) {
        action.execute(execution);
    }

    public void execution(Closure<?> closure) {
        configure(closure, execution);
    }

    public void cache(Action<? super CacheSpec> action) {
        action.execute(cache);
    }

    public void cache(Closure<?> closure) {
        configure(closure, cache);
    }

    public void database(Action<? super DatabaseSpec> action) {
        action.execute(database);
    }

    public void database(Closure<?> closure) {
        configure(closure, database);
    }

    public void planner(Action<? super PlannerSpec> action) {
        action.execute(planner);
    }

    public void planner(Closure<?> closure) {
        configure(closure, planner);
    }

    public void fabricBuild(Action<? super FabricBuildSpec> action) {
        action.execute(fabricBuild);
    }

    public void fabricBuild(Closure<?> closure) {
        configure(closure, fabricBuild);
    }

    private static void configure(Closure<?> closure, Object target) {
        closure.setDelegate(target);
        closure.setResolveStrategy(Closure.DELEGATE_FIRST);
        closure.call();
    }
}
