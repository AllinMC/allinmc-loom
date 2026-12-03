package cn.allinmc.loom.buildlogic.candidate

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.publish.maven.MavenPublication

/** 只为显式启用候选模式的 Java 库添加本地发布。 */
class CandidateLibraryPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val context = MavenCandidate.context(project) ?: return
        project.pluginManager.withPlugin("java-library") {
            val javaComponent = project.components.getByName("java")
            MavenCandidate.configureModule(project, context).publications.register("mavenJava", MavenPublication::class.java) {
                from(javaComponent)
            }
        }
    }
}
