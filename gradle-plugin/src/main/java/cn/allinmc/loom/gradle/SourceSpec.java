package cn.allinmc.loom.gradle;

import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;

/** Source Overlay 声明的托管模型。 */
public abstract class SourceSpec {
    public abstract ListProperty<String> getRoots();

    public abstract Property<String> getVersionFamily();

    public abstract Property<String> getTargetId();

    public abstract MapProperty<String, String> getVersioned();

    public abstract MapProperty<String, String> getLoaders();

    public abstract MapProperty<String, String> getTargets();

    public void shared(String path) {
        getRoots().add(path);
    }

    public void versioned(String versionFamily, String path) {
        getVersioned().put(versionFamily, path);
    }

    public void loader(String loaderId, String path) {
        getLoaders().put(loaderId, path);
    }

    public void target(String targetId, String path) {
        getTargets().put(targetId, path);
    }
}
