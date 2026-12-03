package cn.allinmc.loom.gradle;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

/** Fabric 1.21.11 构建及显式服务端验收的托管声明。 */
public abstract class FabricBuildSpec {
    public abstract Property<Boolean> getEnabled();

    public abstract Property<Boolean> getServerSmokeEnabled();

    public abstract RegularFileProperty getServerEulaFile();

    public abstract Property<String> getMode();

    public abstract RegularFileProperty getMappingLock();

    public abstract RegularFileProperty getInputArtifact();

    public abstract RegularFileProperty getMappingFile();

    public abstract Property<String> getTargetNamespace();

    public abstract Property<Integer> getCompilerRelease();

    public abstract ListProperty<String> getCompilerArguments();

    public abstract ListProperty<String> getSourceRoots();

    public abstract ListProperty<String> getClasspath();

    public abstract DirectoryProperty getPublicationRoot();
}
