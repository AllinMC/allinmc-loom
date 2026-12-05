package cn.allinmc.loom.buildlogic.remote

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.publish.maven.tasks.PublishToMavenLocal
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository

/**
 * 为单个生产模块建立远程发布所需的 publication 与仓目标。
 *
 * 只在远程发布确已启用（`-PloomRemotePublish=true` 且候选未激活）时才接线；
 * 否则整个插件提前返回，不应用 maven-publish、不注册任何 publication 或任务，
 * 普通构建的任务图与未接入本接线时完全一致。
 *
 * 启用后产物形态（jar、sourcesJar、pom、module 元数据与 MIT 许可证）与候选发布一致，
 * 仅多出 [MavenRemotePublish.REPOSITORY_NAME] 这一个远程仓维度。
 */
class RemotePublishModulePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val props: (String) -> String? = { name -> project.providers.gradleProperty(name).orNull }

        // 候选与远程同传属于配置错误，配置期 fail-fast（即使本模块随后也会提前返回）。
        if (MavenRemotePublish.isCandidateActive(props) && MavenRemotePublish.isEnabled(props)) {
            throw GradleException(
                "远程 Maven 发布（-${MavenRemotePublish.ENABLE_PROPERTY}=true）不得与 Maven 候选（-PloomMavenCandidateId）同时启用；" +
                    "候选验证只写本地 file 仓，二者互斥，请分成两次独立构建。",
            )
        }
        // 未启用或候选激活：提前返回，普通/候选构建的任务图与本接线无关。
        if (!MavenRemotePublish.isEnabled(props) || MavenRemotePublish.isCandidateActive(props)) return

        val request = MavenRemotePublish.resolveRequest(moduleVersion(project), props)

        project.pluginManager.apply("maven-publish")
        val publishing = project.extensions.getByType(PublishingExtension::class.java)

        // java-gradle-plugin 会自动产出 pluginMaven 与插件 marker，二者已覆盖构件与 marker 坐标；
        // 额外的 mavenJava 会与 pluginMaven 指向同一组件、重复发布同一坐标，故只在纯库模块创建。
        project.pluginManager.withPlugin("java-library") {
            if (!project.pluginManager.hasPlugin("java-gradle-plugin") &&
                publishing.publications.findByName("mavenJava") == null
            ) {
                publishing.publications.register("mavenJava", MavenPublication::class.java) {
                    from(project.components.getByName("java"))
                }
            }
        }
        project.pluginManager.withPlugin("java-gradle-plugin") {
            publishing.publications.withType(MavenPublication::class.java).configureEach {
                if (name == "pluginMaven") artifactId = "allinmc-loom"
            }
        }

        configureLicensesAndRepository(project, publishing, request)
    }

    private fun configureLicensesAndRepository(
        project: Project,
        publishing: PublishingExtension,
        request: MavenRemotePublish.Request,
    ) {
        publishing.publications.withType(MavenPublication::class.java).configureEach {
            pom.licenses {
                license {
                    name.set("MIT License")
                    url.set("https://opensource.org/license/mit")
                    distribution.set("repo")
                }
            }
        }

        publishing.repositories.maven {
            name = MavenRemotePublish.REPOSITORY_NAME
            url = request.url
            credentials {
                username = request.username
                password = request.password
            }
        }

        // 远程接线不承担本地安装语义；与候选一致地拒绝 Maven Local。
        project.tasks.withType(PublishToMavenLocal::class.java).configureEach {
            onlyIf("远程发布接线禁止 Maven Local") {
                throw GradleException("远程 Maven 发布模式禁止发布到 Maven Local：$path")
            }
        }

        // 正式发布（非快照）推入 releases 仓前，插件模块必须先通过严格插件校验，
        // 对齐候选模式的质量门禁，避免描述符/编译损坏的构件进入正式线。快照发布不强制。
        if (!request.snapshot) {
            project.tasks.withType(PublishToMavenRepository::class.java).configureEach {
                if (name.endsWith("PublicationTo${MavenRemotePublish.REPOSITORY_NAME}Repository") &&
                    project.path == ":gradle-plugin"
                ) {
                    dependsOn(":gradle-plugin:validatePlugins")
                }
            }
        }

        registerLifecycleTask(project, request)
    }

    private fun registerLifecycleTask(project: Project, request: MavenRemotePublish.Request) {
        project.tasks.register("publishRemote") {
            group = "publishing"
            description = "把本模块 Maven 产物发布到远程仓（版本 ${request.version}）"
            // java-gradle-plugin 的 pluginMaven/marker 在配置期稍后注册，
            // 不能在此刻物化 publication 名单；改为按命名约定依赖全部写仓任务。
            dependsOn(
                project.tasks.withType(PublishToMavenRepository::class.java).matching {
                    it.name.endsWith("PublicationTo${MavenRemotePublish.REPOSITORY_NAME}Repository")
                },
            )
            doNotTrackState("远程发布必须每次都尝试真实写入")
        }
    }

    internal companion object {
        /**
         * 模块发布版本：优先显式覆盖，其次上级目录的 VERSION 文件。
         * 模块插件在构建脚本的 version 赋值之前应用，不能依赖 project.version；
         * 版本统一由 -PloomRemoteVersion 或上级 VERSION 文件推导，与模块脚本同一来源。
         *
         * 注意：此处只在远程发布确已启用的分支内被调用，因此覆盖生效是安全的。
         */
        fun moduleVersion(project: Project): String {
            project.providers.gradleProperty(MavenRemotePublish.VERSION_PROPERTY).orNull
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
            return project.providers.fileContents(project.layout.projectDirectory.file("../VERSION"))
                .asText.map(String::trim).get()
        }
    }
}
