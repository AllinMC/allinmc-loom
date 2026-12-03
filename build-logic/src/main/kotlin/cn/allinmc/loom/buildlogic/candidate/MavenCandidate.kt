package cn.allinmc.loom.buildlogic.candidate

import cn.allinmc.loom.buildlogic.isCandidateId
import java.io.File
import java.net.URI
import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.artifacts.verification.DependencyVerificationMode
import org.gradle.api.provider.Provider
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.publish.maven.tasks.PublishToMavenLocal
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.bundling.Jar
import org.gradle.plugin.devel.tasks.ValidatePlugins

/** Maven 候选的模块本地接线，不访问其他项目的配置对象。 */
internal object MavenCandidate {
    const val PROPERTY = "loomMavenCandidateId"
    const val CLAIM_TASK = "claimMavenCandidateWorkspace"
    const val START_TASK = "startMavenCandidateBuild"
    const val PUBLISH_TASK = "publishMavenCandidate"
    const val PREPARE_TASK_PATH = ":prepareMavenCandidateVerification"
    const val VALIDATE_TASK_PATH = ":gradle-plugin:validatePlugins"
    const val VALIDATION_REPORT = "reports/plugin-development/validation-report.json"
    const val REPOSITORY_NAME = "Candidate"

    val MODULE_NAMES = listOf("api-model", "engine", "gradle-plugin")
    val WRITER_WITNESSES = mapOf(
        ":api-model:publishMavenJavaPublicationToCandidateRepository" to "cn/allinmc/api-model/maven-metadata.xml",
        ":engine:publishMavenJavaPublicationToCandidateRepository" to "cn/allinmc/engine/maven-metadata.xml",
        ":gradle-plugin:publishPluginMavenPublicationToCandidateRepository" to "cn/allinmc/allinmc-loom/maven-metadata.xml",
        ":gradle-plugin:publishAllinMcLoomPluginMarkerMavenPublicationToCandidateRepository" to
            "cn/allinmc/loom/cn.allinmc.loom.gradle.plugin/maven-metadata.xml",
    )

    class Context(val workspace: File, val session: Provider<MavenCandidateSession>)

    fun context(project: Project): Context? {
        val id = project.providers.gradleProperty(PROPERTY).orNull ?: return null
        if (!id.isCandidateId()) {
            throw GradleException(
                "-P$PROPERTY 必须是 1 至 64 位的单段候选 ID，首位为字母或数字，余下只允许字母、数字、下划线和连字符，且不能是设备保留名。",
            )
        }
        val start = project.gradle.startParameter
        if (!start.isOffline || start.dependencyVerificationMode != DependencyVerificationMode.STRICT ||
            start.writeDependencyVerifications.isNotEmpty()
        ) {
            throw GradleException("Maven 候选要求 --offline 和 strict 依赖校验，不允许写入校验元数据。")
        }
        val workspace = project.layout.settingsDirectory.asFile.toPath().toAbsolutePath().normalize()
            .resolve(".tmp/maven-candidates").resolve(id).toFile()
        val session = project.gradle.sharedServices.registerIfAbsent("loomMavenCandidateSession", MavenCandidateSession::class.java) {
            parameters.workspace.fileValue(workspace)
        }
        return Context(workspace, session)
    }

    fun configureModule(project: Project, context: Context): PublishingExtension {
        val module = project.name
        check(module in MODULE_NAMES && project.path == ":$module") { "Maven 候选不接受额外生产模块：${project.path}" }
        val layout = project.layout
        val session = context.session
        layout.buildDirectory.fileValue(File(context.workspace, "builds/$module"))
        layout.buildDirectory.disallowChanges()

        val tasks = project.tasks
        tasks.configureEach {
            dependsOn(":$START_TASK")
            usesService(session)
            // 在 Gradle 准备任何任务输出目录之前验证启动和目录归属。
            onlyIf("本次调用已认领并启动候选工作区", RequireModule(session, module))
        }
        val licenseFile = layout.settingsDirectory.file("LICENSE").asFile
        tasks.withType(Jar::class.java).configureEach {
            if (name == "jar" || name == "sourcesJar") {
                // 用独立元数据复制段，保留引擎源码包对主复制段的白名单。
                metaInf { from(licenseFile) }
            }
        }

        project.pluginManager.apply("maven-publish")
        val publishing = project.extensions.getByType(PublishingExtension::class.java)
        val repositories = publishing.repositories
        if (repositories.isNotEmpty()) {
            throw GradleException("Maven 候选模式不接受已有发布仓。")
        }
        repositories.maven {
            name = REPOSITORY_NAME
            url = File(context.workspace, "repository").toURI()
        }
        repositories.whenObjectAdded {
            throw GradleException("Maven 候选模式只允许固定的 Candidate 本地发布仓，不能附加：$name")
        }
        publishing.publications.withType(MavenPublication::class.java).configureEach {
            pom.licenses {
                license {
                    name.set("MIT License")
                    url.set("https://opensource.org/license/mit")
                    distribution.set("repo")
                }
            }
        }

        val providers = project.providers
        tasks.withType(PublishToMavenRepository::class.java).configureEach {
            dependsOn(VALIDATE_TASK_PATH)
            doNotTrackState("候选证据要求本次调用实跑本任务的 Maven 写入动作")
            // 写入配置缓存时提取实际绑定的 URI，运行时只保存值，不持有发布仓模型。
            val writer = this
            val destination = providers.provider { actualDestinationOf(writer) }
            doFirst(WriterBoundary(session, destination, before = true))
            doLast(WriterBoundary(session, destination, before = false))
        }
        tasks.withType(PublishToMavenLocal::class.java).configureEach { doFirst(RejectMavenLocal()) }
        tasks.named("publishToMavenLocal").configure { doFirst(RejectMavenLocal()) }
        return publishing
    }

    fun configureStrictValidation(project: Project, session: Provider<MavenCandidateSession>) {
        val report = project.layout.buildDirectory.file(VALIDATION_REPORT)
        project.tasks.named("validatePlugins", ValidatePlugins::class.java).configure {
            enableStricterValidation.set(true)
            enableStricterValidation.disallowChanges()
            failOnWarning.set(true)
            failOnWarning.disallowChanges()
            ignoreFailures.set(false)
            ignoreFailures.disallowChanges()
            outputFile.set(report)
            outputFile.disallowChanges()
            doNotTrackState("候选发布要求本次调用实跑严格插件校验")
            doFirst(ValidationBoundary(session, before = true))
            doLast(ValidationBoundary(session, before = false))
        }
    }

    private fun actualDestinationOf(task: PublishToMavenRepository): URI {
        val repository = task.repository
        val url = repository?.url
        if (repository?.name != REPOSITORY_NAME || url == null) {
            throw GradleException("发布任务未绑定固定的 Maven 候选仓：${task.path}")
        }
        return url
    }

    private class RequireModule(
        private val session: Provider<MavenCandidateSession>,
        private val module: String,
    ) : Spec<Task> {
        override fun isSatisfiedBy(task: Task): Boolean {
            session.get().requireModule(module)
            return true
        }
    }

    private class ValidationBoundary(
        private val session: Provider<MavenCandidateSession>,
        private val before: Boolean,
    ) : Action<Task> {
        override fun execute(task: Task) {
            val validator = task as ValidatePlugins
            if (task.path != VALIDATE_TASK_PATH || !validator.enableStricterValidation.get() ||
                !validator.failOnWarning.get() || validator.ignoreFailures.get()
            ) {
                throw GradleException("不接受非预期的严格插件校验任务或校验模式：${task.path}")
            }
            val report = validator.outputFile.get().asFile.toPath()
            if (before) session.get().beginValidation(report) else session.get().recordValidation(report)
        }
    }

    private class WriterBoundary(
        private val session: Provider<MavenCandidateSession>,
        private val destination: Provider<URI>,
        private val before: Boolean,
    ) : Action<Task> {
        override fun execute(task: Task) {
            val uri = destination.get()
            if (before) session.get().authorizeWrite(task.path, uri) else session.get().recordWrite(task.path, uri)
        }
    }

    private class RejectMavenLocal : Action<Task> {
        override fun execute(task: Task) {
            throw GradleException("Maven 候选模式禁止发布到 Maven Local：${task.path}")
        }
    }
}
