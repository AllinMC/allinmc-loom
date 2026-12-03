package cn.allinmc.loom.buildlogic.gate

import cn.allinmc.loom.buildlogic.candidate.MavenCandidateSession
import org.gradle.api.Project
import org.gradle.api.artifacts.verification.DependencyVerificationMode
import org.gradle.api.provider.Provider
import java.io.File

object CandidateGateRegistration {
    const val PREPARE_TASK = "prepareMavenCandidateVerification"
    const val VERIFY_TASK = "verifyMavenCandidate"
    const val EXTERNAL_REPOSITORY_PROPERTY = "loomMavenConsumerRepository"
    private const val CANDIDATE_ID_PROPERTY = "loomMavenCandidateId"

    fun configure(project: Project, sessionProvider: Provider<MavenCandidateSession>?) {
        ConsumerInventoryTasks.register(project)
        CandidateGuards.register(project)
        val verificationSession = project.gradle.sharedServices.registerIfAbsent(
            "loomMavenCandidateVerificationSession", CandidateGateSession::class.java,
        ) { }
        val layout = project.layout
        val providers = project.providers
        val source = layout.settingsDirectory
        val requestedId = providers.gradleProperty(CANDIDATE_ID_PROPERTY)
        val external = providers.gradleProperty(EXTERNAL_REPOSITORY_PROPERTY)
        val installation = project.gradle.gradleHomeDir
        val jdk = layout.dir(providers.systemProperty("java.home").map(::File))
        val ci = providers.environmentVariable("GITHUB_ACTIONS").map { it == "true" }.orElse(false)
        val ciCommit = providers.environmentVariable("GITHUB_SHA")
        val start = project.gradle.startParameter
        val protectedInvocation = start.isOffline && start.dependencyVerificationMode == DependencyVerificationMode.STRICT &&
            start.writeDependencyVerifications.isEmpty() && !start.isWriteDependencyLocks && start.lockedDependenciesToUpdate.isEmpty() &&
            !start.isBuildCacheEnabled && start.allInitScripts.isEmpty() && start.includedBuilds.isEmpty()

        val preparation = project.tasks.register(PREPARE_TASK, CandidateGatePrepareTask::class.java) {
            description = "在本次候选生产前冻结核验输入和独立消费者的普通依赖"
            sourceRoot.set(source)
            candidateId.set(requestedId)
            externalRepository.set(external)
            if (installation != null) gradleInstallation.fileValue(installation)
            javaInstallation.set(jdk)
            onGitHubActions.set(ci)
            expectedCommit.set(ciCommit)
            this.protectedInvocation.set(protectedInvocation)
            this.verificationSession.set(verificationSession)
            usesService(verificationSession)
            doNotTrackState("候选核验输入只能在本次调用冻结")
        }
        project.tasks.register(VERIFY_TASK, CandidateGateTask::class.java) {
            group = "verification"
            description = "生产、核对并独立双跑安装本轮本地 Maven 候选"
            candidateId.set(requestedId)
            this.verificationSession.set(verificationSession)
            usesService(verificationSession)
            if (sessionProvider != null) {
                dependsOn(preparation, ":publishMavenCandidate")
                producerSession.set(sessionProvider)
                usesService(sessionProvider)
            }
            doNotTrackState("本轮严格生产、独立安装与完成凭证不能复用")
        }
    }
}
