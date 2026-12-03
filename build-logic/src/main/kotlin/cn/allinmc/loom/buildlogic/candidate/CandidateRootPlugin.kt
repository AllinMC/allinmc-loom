package cn.allinmc.loom.buildlogic.candidate

import cn.allinmc.loom.buildlogic.gate.CandidateGateRegistration
import org.gradle.api.Action
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.provider.Provider

/** 根构建只按固定任务路径编排发布和消费门禁。 */
class CandidateRootPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        check(project.path == ":") { "Maven 候选根约定必须应用于根项目。" }
        val session = MavenCandidate.context(project)?.session
        if (session != null) registerProducer(project, session)
        CandidateGateRegistration.configure(project, session)
    }

    private fun registerProducer(project: Project, session: Provider<MavenCandidateSession>) {
        val claim = project.tasks.register(MavenCandidate.CLAIM_TASK) {
            // 仅 verify 入图时才先冻结输入；普通候选发布完全不依赖外部镜像。
            mustRunAfter(MavenCandidate.PREPARE_TASK_PATH)
            usesService(session)
            doNotTrackState("候选工作区只能在本次调用中排他认领")
            doLast(ClaimWorkspace(session))
        }
        project.tasks.register(MavenCandidate.START_TASK) {
            dependsOn(claim)
            usesService(session)
            doNotTrackState("候选生产目录只能在本次认领后初始化")
            doLast(StartWorkspace(session))
        }
        project.tasks.register(MavenCandidate.PUBLISH_TASK) {
            group = "publishing"
            description = "在本次独占工作区严格校验并发布四项 Maven 候选坐标"
            dependsOn(MavenCandidate.WRITER_WITNESSES.keys.toList())
            usesService(session)
            doNotTrackState("只有本次严格校验和四项真实发布的完成凭证才能确认生产")
            doLast(CompleteProduction(session))
        }
    }

    private class ClaimWorkspace(private val session: Provider<MavenCandidateSession>) : Action<Task> {
        override fun execute(task: Task) = session.get().claim()
    }

    private class StartWorkspace(private val session: Provider<MavenCandidateSession>) : Action<Task> {
        override fun execute(task: Task) = session.get().start()
    }

    private class CompleteProduction(private val session: Provider<MavenCandidateSession>) : Action<Task> {
        override fun execute(task: Task) = session.get().completeProduction()
    }
}
