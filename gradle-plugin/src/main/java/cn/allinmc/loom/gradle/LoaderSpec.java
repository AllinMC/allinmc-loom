package cn.allinmc.loom.gradle;

import org.gradle.api.provider.ListProperty;

/** Loader 白名单声明的托管模型。 */
public abstract class LoaderSpec {
    public abstract ListProperty<String> getIds();

    public void fabric() {
        getIds().add("fabric");
    }

    public void forge() {
        getIds().add("forge");
    }

    public void neoforge() {
        getIds().add("neoforge");
    }

    public void loader(String id) {
        getIds().add(id);
    }
}
