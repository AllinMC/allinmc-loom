package cn.allinmc.loom.buildlogic.gate

import cn.allinmc.loom.buildlogic.gate.consumer.ConsumerInventory
import cn.allinmc.loom.buildlogic.gate.consumer.ConsumerInventoryCi
import java.nio.file.Path
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ProviderFactory
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask

/** 此入口不在配置期读取校验表、镜像或 CI 环境。 */
object ConsumerInventoryTasks {
    fun register(project: Project) {
        val directory = project.layout.projectDirectory
        val providers = project.providers
        val isOffline = project.gradle.startParameter.isOffline
        project.tasks.register("checkMavenConsumerInventory", CheckMavenConsumerInventory::class.java) {
            group = "verification"
            description = "仅核对固定 Maven 消费清单和根 SHA-256 校验表。"
            verificationXml.set(directory.file("gradle/verification-metadata.xml"))
        }
        project.tasks.register("stageMavenConsumerRepository", StageMavenConsumerRepository::class.java) {
            group = "verification"
            description = "离线导入固定 Maven 消费镜像，或在可信手动候选 CI 中显式联网预备。"
            verificationXml.set(directory.file("gradle/verification-metadata.xml"))
            checkout.set(directory)
            offline.set(isOffline)
            destinationPath.set(providers.gradleProperty("loomConsumerRepository"))
            sourcePath.set(providers.gradleProperty("loomConsumerSourceRepository"))
            downloadOption.set(providers.gradleProperty("loomConsumerDownload"))
        }
    }
}

@UntrackedTask(because = "每次调用都要读取当前根校验表，不生成可缓存输出。")
abstract class CheckMavenConsumerInventory : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val verificationXml: RegularFileProperty

    @TaskAction
    fun check() {
        val files = ConsumerInventory.load(verificationXml.get().asFile.toPath())
        logger.lifecycle("固定清单及根 SHA-256 校验表通过：13 个坐标、${files.size} 个文件；未联网、未写入文件仓。")
    }
}

@UntrackedTask(because = "预备必须重新校验源树并独占创建新目标，禁止由 Gradle 预建、删除或恢复输出。")
abstract class StageMavenConsumerRepository : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val verificationXml: RegularFileProperty

    @get:Internal
    abstract val checkout: DirectoryProperty

    @get:Input
    abstract val offline: Property<Boolean>

    // 保留原始路径，不能先让 Gradle 将相对路径或 .. 规范化成看似合法的输入。
    @get:Input
    @get:Optional
    abstract val destinationPath: Property<String>

    @get:Input
    @get:Optional
    abstract val sourcePath: Property<String>

    @get:Input
    @get:Optional
    abstract val downloadOption: Property<String>

    @get:Inject
    protected abstract val providerFactory: ProviderFactory

    @TaskAction
    fun stage() {
        val destination = destinationPath.orNull
        require(!destination.isNullOrBlank()) { "必须显式指定 -PloomConsumerRepository=<新绝对路径>" }
        val source = sourcePath.orNull
        val mode = downloadOption.orNull
        require(mode == null || mode == "true") { "显式联网仅接受 -PloomConsumerDownload=true" }
        require((source != null) xor (mode == "true")) {
            "必须在 -PloomConsumerSourceRepository=<绝对路径> 和 -PloomConsumerDownload=true 中恰选一项"
        }
        val xml = verificationXml.get().asFile.toPath()
        val output = Path.of(destination)
        val files = if (source != null) {
            ConsumerInventory.prepare(xml, Path.of(source), output)
        } else {
            require(!offline.get()) { "Gradle --offline 禁止联网预备，必须显式提供离线镜像" }
            val environment = ConsumerInventoryCi.environmentNames.associateWith {
                providerFactory.environmentVariable(it).orNull.orEmpty()
            }
            ConsumerInventory.prepareFromTrustedCi(xml, output, checkout.get().asFile.toPath(), environment, offline.get())
        }
        logger.lifecycle("普通消费依赖预备完成：13 个坐标、${files.size} 个文件，全部匹配根 SHA-256 校验表。")
    }
}
