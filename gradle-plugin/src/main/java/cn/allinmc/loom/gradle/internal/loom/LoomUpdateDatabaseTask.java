package cn.allinmc.loom.gradle.internal.loom;

import cn.allinmc.loom.engine.ChecksumVerifier;
import cn.allinmc.loom.engine.VersionDatabaseLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 显式复制并重新发布用户声明的本地数据库输入。 */
@DisableCachingByDefault(because = "显式更新任务只处理当前调用的本地输入")
public abstract class LoomUpdateDatabaseTask extends DefaultTask {
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getSourceSnapshot();

    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getSourceDigest();

    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getSchemaFile();

    @OutputFile
    public abstract RegularFileProperty getOutputSnapshot();

    @OutputFile
    public abstract RegularFileProperty getOutputDigest();

    @TaskAction
    public void updateDatabase() {
        VersionDatabaseLoader loader = new VersionDatabaseLoader(getSchemaFile().get().getAsFile().toPath());
        loader.load(
                getSourceSnapshot().get().getAsFile().toPath(),
                getSourceDigest().get().getAsFile().toPath());
        try {
            byte[] bytes = Files.readAllBytes(getSourceSnapshot().get().getAsFile().toPath());
            Files.createDirectories(getOutputSnapshot().get().getAsFile().toPath().toAbsolutePath().getParent());
            Files.createDirectories(getOutputDigest().get().getAsFile().toPath().toAbsolutePath().getParent());
            Files.copy(
                    getSourceSnapshot().get().getAsFile().toPath(),
                    getOutputSnapshot().get().getAsFile().toPath());
            String digest = ChecksumVerifier.sha256(bytes) + "  "
                    + getOutputSnapshot().get().getAsFile().getName() + "\n";
            Files.writeString(
                    getOutputDigest().get().getAsFile().toPath(), digest, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("无法更新本地版本数据库：" + exception.getMessage(), exception);
        }
        getLogger().lifecycle("AllinMC Loom 本地版本数据库已更新");
    }
}
