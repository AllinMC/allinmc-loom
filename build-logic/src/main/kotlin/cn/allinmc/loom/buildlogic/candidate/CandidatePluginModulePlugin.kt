package cn.allinmc.loom.buildlogic.candidate

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.publish.maven.MavenPublication

/** 保留 Gradle 原生生成的插件和 marker 发布，并锁定严格校验。 */
class CandidatePluginModulePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val context = MavenCandidate.context(project) ?: return
        project.pluginManager.withPlugin("java-gradle-plugin") {
            MavenCandidate.configureModule(project, context).publications.withType(MavenPublication::class.java).configureEach {
                if (name == "pluginMaven") {
                    artifactId = "allinmc-loom"
                }
            }
            MavenCandidate.configureStrictValidation(project, context.session)
        }
    }
}
