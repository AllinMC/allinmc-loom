package cn.allinmc.loom.buildlogic.remote

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project

/** 根项目只负责把三个模块的远程发布聚成一个入口，不持有写仓行为本身。 */
class RemotePublishRootPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        check(project.path == ":") { "远程发布根约定必须应用于根项目。" }
        val props: (String) -> String? = { name -> project.providers.gradleProperty(name).orNull }

        // 候选与远程同传属于配置错误，配置期 fail-fast。
        if (MavenRemotePublish.isCandidateActive(props) && MavenRemotePublish.isEnabled(props)) {
            throw GradleException(
                "远程 Maven 发布（-${MavenRemotePublish.ENABLE_PROPERTY}=true）不得与 Maven 候选（-PloomMavenCandidateId）同时启用；" +
                    "候选验证只写本地 file 仓，二者互斥，请分成两次独立构建。",
            )
        }
        // 未启用或候选激活：不注册任何远程接线，普通/候选构建完全无感。
        if (!MavenRemotePublish.isEnabled(props) || MavenRemotePublish.isCandidateActive(props)) return

        // 根插件在模块 version 赋值前应用，故此处发布版本直接由属性推导，不读 project.version。
        val request = MavenRemotePublish.resolveRequest(rootVersion(project), props)
        project.tasks.register(MavenRemotePublish.PUBLISH_TASK) {
            group = "publishing"
            description = "发布 api-model、engine 与 allinmc-loom（含插件 marker）到远程 Maven 仓（版本 ${request.version}）"
            dependsOn(
                ":api-model:publishRemote",
                ":engine:publishRemote",
                ":gradle-plugin:publishRemote",
            )
            doNotTrackState("远程发布聚合入口每次都必须真实执行")
        }
    }

    /**
     * 根项目的发布版本：优先显式覆盖，其次 VERSION 文件；与模块脚本同一来源。
     * 只在远程发布确已启用的分支内被调用，覆盖生效是安全的。
     */
    private fun rootVersion(project: Project): String {
        project.providers.gradleProperty(MavenRemotePublish.VERSION_PROPERTY).orNull
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        return project.providers.fileContents(project.layout.projectDirectory.file("VERSION"))
            .asText.map(String::trim).get()
    }
}
