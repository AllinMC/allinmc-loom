package cn.allinmc.loom.gradle;

import org.gradle.api.file.RegularFileProperty;

/** 本地版本数据库输入与摘要路径的托管声明。 */
public abstract class DatabaseSpec {
    public abstract RegularFileProperty getSnapshot();

    public abstract RegularFileProperty getDigest();

    public abstract RegularFileProperty getSchema();

    public abstract RegularFileProperty getSummary();
}
