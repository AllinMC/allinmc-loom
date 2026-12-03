package cn.allinmc.loom.buildlogic.gate

import cn.allinmc.loom.buildlogic.candidate.MavenCandidateSession
import cn.allinmc.loom.buildlogic.gate.artifact.CandidateArtifacts
import cn.allinmc.loom.buildlogic.gate.consumer.CandidateConsumer
import cn.allinmc.loom.buildlogic.gate.consumer.CandidateConsumerOutput
import cn.allinmc.loom.buildlogic.gate.consumer.ConsumerInventory
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.configuration.BuildFeatures
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Path
import javax.inject.Inject

internal data class CandidatePreparation(
    val evidence: CandidateGateEvidence,
    val version: String,
    val sourceFiles: Map<String, FileDigest>,
    val gitCommit: String?,
    val expectedCommit: String?,
    val gitHome: Path,
    val externalSource: Path,
    val externalSourceKey: Any,
    val externalRepository: Path,
    val externalFiles: Map<String, FileDigest>,
    val externalTree: Map<String, TreeEntryDigest>,
    val toolchain: CandidateGateToolchain,
    val gradleRevision: String,
) {
    fun recheck(exec: ExecOperations) {
        evidence.requireOwner()
        val root = evidence.root
        candidateCheck(
            CandidateGateSource.files(root) == sourceFiles && CandidateGateSource.version(root) == version &&
                CandidateGateSource.commit(exec, root, gitHome, expectedCommit) == gitCommit,
            "本轮实际源码或检出来源发生变化",
        )
        candidateCheck(
            CandidateGatePaths.key(externalSource) == externalSourceKey &&
                ConsumerInventory.snapshotSource(root.resolve(CANDIDATE_VERIFICATION_XML), externalSource) == externalFiles &&
                CandidateFiles.snapshot(externalRepository) == externalTree,
            "本轮独立普通依赖输入发生变化",
        )
        candidateCheck(CandidateGateToolchain.capture(toolchain.gradleHome, toolchain.javaHome) == toolchain, "本轮固定 Gradle 或 Java 工具链发生变化")
    }
}

abstract class CandidateGateSession : BuildService<BuildServiceParameters.None>, AutoCloseable {
    private var run: CandidateGateEvidence? = null
    private var preparation: CandidatePreparation? = null

    @Synchronized
    internal fun claim(root: Path, id: String): CandidateGateEvidence {
        candidateCheck(run == null, "本次候选核验已经认领")
        return CandidateGateEvidence.claim(root, id).also { run = it }
    }

    @Synchronized
    internal fun prepared(value: CandidatePreparation) {
        candidateCheck(run === value.evidence && preparation == null, "候选准备凭证不属于本次调用")
        preparation = value
    }

    @Synchronized
    internal fun requirePrepared(id: String): CandidatePreparation {
        val proof = preparation ?: throw GradleException("缺少本次冻结输入的有效凭证；不能排除候选准备任务")
        candidateCheck(proof.evidence.candidateId == id, "待核验候选与本次准备凭证不匹配")
        proof.evidence.requireOwner()
        return proof
    }

    @Synchronized
    override fun close() {
        run?.failure("本次生产或核验未达到完成门禁；生产失败详见原生 Gradle 输出")
    }
}

@DisableCachingByDefault(because = "必须在本次生产前冻结实际源码、工具链和外部仓")
abstract class CandidateGatePrepareTask : DefaultTask() {
    @get:Internal abstract val sourceRoot: DirectoryProperty
    @get:Internal abstract val gradleInstallation: DirectoryProperty
    @get:Internal abstract val javaInstallation: DirectoryProperty
    @get:Optional @get:Input abstract val candidateId: Property<String>
    @get:Optional @get:Input abstract val externalRepository: Property<String>
    @get:Input abstract val onGitHubActions: Property<Boolean>
    @get:Optional @get:Input abstract val expectedCommit: Property<String>
    @get:Input abstract val protectedInvocation: Property<Boolean>
    @get:Internal abstract val verificationSession: Property<CandidateGateSession>
    @get:Inject abstract val execOperations: ExecOperations
    @get:Inject abstract val buildFeatures: BuildFeatures

    @TaskAction
    fun prepare() {
        val id = candidateId.orNull ?: throw GradleException("需要 -PloomMavenCandidateId 才能准备本轮核验")
        val session = verificationSession.get()
        val root = sourceRoot.get().asFile.toPath().toAbsolutePath().normalize()
        val evidence = session.claim(root, id)
        try {
            candidateCheck(
                protectedInvocation.get() && buildFeatures.configurationCache.active.get() && buildFeatures.isolatedProjects.active.get(),
                "候选门禁需要离线 strict、配置缓存、Isolated Projects、关闭构建缓存且无初始化脚本或额外组合构建",
            )
            evidence.stage = "固定源码、版本和普通依赖"
            val version = CandidateGateSource.version(root)
            val sourceFiles = CandidateGateSource.files(root)
            val gitHome = evidence.directory(evidence.work.resolve("git-home"))
            val ciCommit = if (onGitHubActions.get()) {
                expectedCommit.orNull?.takeIf { it.matches(Regex("[0-9a-f]{40}|[0-9a-f]{64}")) }
                    ?: throw GradleException("托管候选缺少合法的检出提交")
            } else null
            val gitCommit = CandidateGateSource.commit(execOperations, root, gitHome, ciCommit)
            evidence.json("source-inputs.json", sourceFiles)
            val external = CandidateGatePaths.directory(Path.of(externalRepository.orNull
                ?: throw GradleException("需要 -P${CandidateGateRegistration.EXTERNAL_REPOSITORY_PROPERTY}=<已备本地仓绝对路径>")))
            val externalSourceKey = CandidateGatePaths.key(external)
            val externalCopy = evidence.work.resolve("external-repository")
            candidateCheck(!evidence.work.startsWith(external) && !external.startsWith(evidence.work), "外部源与核验工作区必须独立")
            val verificationMetadata = root.resolve(CANDIDATE_VERIFICATION_XML)
            val externalFiles = ConsumerInventory.snapshotSource(verificationMetadata, external)
            candidateCheck(ConsumerInventory.prepare(verificationMetadata, external, externalCopy) == externalFiles, "外部依赖在准备过程中发生变化")
            val externalTree = CandidateFiles.freeze(externalCopy)
            evidence.json("external-inputs.json", externalFiles)

            evidence.stage = "固定已安装 Gradle 与 Java 17 工具链"
            val installation = gradleInstallation.orNull ?: throw GradleException("无法定位已安装的 Gradle 9.9.1")
            val toolchain = CandidateGateToolchain.capture(installation.asFile.toPath().toRealPath(), javaInstallation.get().asFile.toPath().toRealPath())
            val revision = CandidateConsumer(evidence, toolchain, execOperations).probe()
            evidence.json("toolchain-inputs.json", toolchain.inputs)
            val proof = CandidatePreparation(
                evidence, version, sourceFiles, gitCommit, ciCommit, gitHome, external, externalSourceKey,
                externalCopy, externalFiles, externalTree, toolchain, revision,
            )
            proof.recheck(execOperations)
            session.prepared(proof)
            evidence.stage = "同次严格校验和四项生产发布"
            logger.lifecycle("已冻结 Maven 候选 ${proof.version} 输入，证据目录：${evidence.indexRelative.substringBeforeLast('/')}")
        } catch (error: Exception) {
            keepCandidateFailure(evidence, error)
            throw error
        }
    }
}

@DisableCachingByDefault(because = "必须核验本次实际生产凭证与独立消费者双跑")
abstract class CandidateGateTask : DefaultTask() {
    @get:Optional @get:Input abstract val candidateId: Property<String>
    @get:Internal abstract val verificationSession: Property<CandidateGateSession>
    @get:Internal abstract val producerSession: Property<MavenCandidateSession>
    @get:Inject abstract val execOperations: ExecOperations

    @TaskAction
    fun verify() {
        val id = candidateId.orNull ?: throw GradleException("需要 -PloomMavenCandidateId 才能生产并检验本轮候选")
        val proof = verificationSession.get().requirePrepared(id)
        val evidence = proof.evidence
        try {
            val producer = producerSession.orNull ?: throw GradleException("缺少本次 Maven 候选生产会话")
            val production = producer.validateEvidence()
            candidateCheck(
                production.workspace == evidence.candidate && production.repository == production.workspace.resolve("repository") &&
                    production.writerTaskPaths == writers,
                "缺少本轮四个固定写仓任务的实际完成凭证",
            )
            val report = CandidateFiles.read(CandidateGatePaths.regular(production.validationReport), 1024L * 1024)
            candidateCheck(
                CandidateGateJson.read(report) == CandidateGateJson.tree(listOf(emptyList<Any>(), emptyList<Any>())) &&
                    CandidateFiles.sha256(report) == production.validationReportSha256,
                "严格插件校验报告不是本轮实际生成的无诊断报告 [[],[]]",
            )
            evidence.write("strict-validation.json", report)
            evidence.json("producer-evidence.json", mapOf(
                "validationTask" to ":gradle-plugin:validatePlugins",
                "validationReport" to CandidateGatePaths.relative(evidence.root, production.validationReport),
                "validationReportSha256" to production.validationReportSha256,
                "writerTaskPaths" to production.writerTaskPaths.sorted(),
                "productionTask" to ":publishMavenCandidate",
            ))

            evidence.stage = "核对源码、制品及准备阶段的普通依赖仓"
            proof.recheck(execOperations)
            val artifacts = CandidateArtifacts.verify(evidence.root, production.workspace, proof.version)
            evidence.json("artifact-integrity.json", artifacts)
            val empty = evidence.directory(evidence.work.resolve("empty-repository"))
            val repositories = sortedMapOf("candidate" to production.repository, "external" to proof.externalRepository, "empty" to empty)
            val baseline = mapOf(
                "candidate" to CandidateFiles.freeze(production.repository),
                "external" to proof.externalTree,
                "empty" to CandidateFiles.freeze(empty),
            )
            candidateCheck(baseline.getValue("empty").keys == setOf("."), "负对照文件仓必须从全空目录启动")
            evidence.json("repository-before.json", baseline.mapValues { treeEvidence(it.value) })
            fun snapshots() = repositories.mapValues { CandidateFiles.snapshot(it.value) }
            fun requireSameRepositories() {
                evidence.requireOwner()
                candidateCheck(snapshots() == baseline, "本轮消费仓的路径、类型、权限、身份或摘要发生变化")
            }
            var consumeFailure: Exception? = null
            try {
                CandidateConsumer(evidence, proof.toolchain, execOperations).install(
                    proof.version, production.repository, proof.externalRepository, empty, artifacts, proof.externalFiles,
                    proof.sourceFiles, ::requireSameRepositories,
                )
            } catch (error: Exception) {
                consumeFailure = error
                throw error
            } finally {
                try {
                    val after = snapshots()
                    evidence.json("repository-after.json", after.mapValues { treeEvidence(it.value) })
                    candidateCheck(after == baseline, "独立消费者未保持文件仓身份和实际摘要")
                } catch (error: Exception) {
                    if (consumeFailure != null) consumeFailure.addSuppressed(error) else throw error
                }
            }

            evidence.stage = "复查源码、制品和严格报告"
            proof.recheck(execOperations)
            candidateCheck(CandidateArtifacts.verify(evidence.root, production.workspace, proof.version) == artifacts, "消费后制品核验结果改变")
            candidateCheck(producer.validateEvidence() == production, "本轮生产会话的凭证发生变化")
            evidence.json("summary.json", mapOf(
                "candidateId" to id,
                "version" to proof.version,
                "source" to mapOf(
                    "type" to if (proof.gitCommit == null) "工作区快照／无提交与标签" else "检出与工作区快照",
                    "commit" to proof.gitCommit,
                    "snapshotSha256" to CandidateFiles.sha256(CandidateGateJson.bytes(proof.sourceFiles)),
                ),
                "toolchain" to mapOf("gradle" to CANDIDATE_GRADLE_VERSION, "gradleRevision" to proof.gradleRevision, "java" to proof.toolchain.javaVersion),
                "coordinates" to artifacts.keys.map(::coordinate).distinct().sorted(),
                "artifacts" to artifacts,
                "externalFiles" to proof.externalFiles,
                "repositorySha256" to CandidateFiles.sha256(CandidateGateJson.bytes(treeEvidence(baseline.getValue("candidate")))),
                "repositoryFiles" to baseline.getValue("candidate").count { it.value.digest != null },
                "strictValidation" to mapOf("diagnostics" to 0, "size" to report.size, "sha256" to production.validationReportSha256),
                "publicationTasks" to production.writerTaskPaths.sorted(),
                "consumption" to mapOf("negative" to "marker-missing", "first" to "stored", "second" to "reused", "tasks" to CandidateConsumerOutput.tasks),
                "scope" to "只验收本轮 Maven 插件独立安装；不是正式发行或游戏支持证据",
            ))
            evidence.stage = "登记完成标记"
            evidence.finish(production.workspace.resolve("COMPLETED")) {
                candidateCheck(producer.validateEvidence() == production, "完成前缺少原同次生产凭证")
                requireSameRepositories()
            }
            logger.lifecycle("离线 Maven 候选验收通过：${evidence.indexRelative}")
        } catch (error: Exception) {
            keepCandidateFailure(evidence, error)
            throw error
        }
    }

    private fun coordinate(path: String): String {
        val parts = path.split('/')
        return "${parts.dropLast(3).joinToString(".")}:${parts[parts.size - 3]}:${parts[parts.size - 2]}"
    }

    private fun treeEvidence(tree: Map<String, TreeEntryDigest>) = tree.mapValues { (_, entry) ->
        mapOf(
            "mode" to entry.mode, "inode" to entry.inode, "device" to entry.device,
            "modifiedTime" to entry.modifiedTime.toString(), "changeTime" to entry.changeTime.toString(),
            "ownerUid" to entry.ownerUid, "linkCount" to entry.linkCount, "digest" to entry.digest,
        )
    }

    companion object {
        private val writers = setOf(
            ":api-model:publishMavenJavaPublicationToCandidateRepository",
            ":engine:publishMavenJavaPublicationToCandidateRepository",
            ":gradle-plugin:publishPluginMavenPublicationToCandidateRepository",
            ":gradle-plugin:publishAllinMcLoomPluginMarkerMavenPublicationToCandidateRepository",
        )
    }
}

private fun keepCandidateFailure(evidence: CandidateGateEvidence, error: Exception) {
    try {
        val reason = if (error is GradleException) error.message.orEmpty() else "${error.javaClass.simpleName}；请核对私有证据"
        evidence.failure(reason)
    } catch (diagnostic: Exception) {
        error.addSuppressed(diagnostic)
    }
}
