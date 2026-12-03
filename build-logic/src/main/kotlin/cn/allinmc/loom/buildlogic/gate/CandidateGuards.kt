package cn.allinmc.loom.buildlogic.gate

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.util.GradleVersion
import org.gradle.work.DisableCachingByDefault

object CandidateGuards {
    fun register(project: Project) {
        val root = project.layout.projectDirectory
        val installation = project.gradle.gradleHomeDir
        val parentHome = project.gradle.gradleUserHomeDir
        val javaHome = project.providers.environmentVariable("JAVA_HOME")
        val dependencySeed = project.providers.environmentVariable("GRADLE_RO_DEP_CACHE")
        project.tasks.register("verifyMavenCandidateGuards", CandidateGuardTask::class.java) {
            group = "verification"
            description = "在隔离的离线 Gradle 调用中实测 Maven 候选生产守卫"
            sourceRoot.set(root)
            gradleInstallation.fileValue(installation)
            parentUserHome.fileValue(parentHome)
            javaHomePath.set(javaHome)
            dependencySeedPath.set(dependencySeed)
            doNotTrackState("每次回归都分配独立证据和子构建状态，不能复用上一次结果")
        }
    }
}

@DisableCachingByDefault(because = "外部 Gradle 回归必须实际运行并保留本次诊断")
abstract class CandidateGuardTask @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    // 不让 Gradle 对含历史证据和写缓存的父目录做输入快照；执行时只复制批准的源码清单。
    @get:Internal abstract val sourceRoot: DirectoryProperty
    @get:Internal abstract val gradleInstallation: DirectoryProperty
    @get:Internal abstract val parentUserHome: DirectoryProperty
    @get:Optional @get:Input abstract val javaHomePath: Property<String>
    @get:Optional @get:Input abstract val dependencySeedPath: Property<String>

    @TaskAction
    fun verify() {
        val root = CandidateFiles.plainDirectory(sourceRoot.get().asFile.toPath())
        val tmp = CandidateGatePaths.ensurePrivateDirectory(root.resolve(".tmp"))
        val group = CandidateGatePaths.ensurePrivateDirectory(tmp.resolve("maven-candidate-regressions"))
        val guardRoot = CandidateGatePaths.ensurePrivateDirectory(group.resolve("guards"))
        val run = Files.createTempDirectory(guardRoot, "run-", PRIVATE_DIRECTORY)
        val index = run.resolve("result.json")
        logger.lifecycle("候选守卫证据：${root.relativize(index)}")

        val cases = linkedMapOf<String, Map<String, Any>>()
        val tools: CandidateGuardTools
        try {
            tools = toolchain()
            val seed = readOnlySeed()
            val sources = CandidateGateSource.files(root)
            candidateCheck("gradle/gradle-daemon-jvm.properties" !in sources, "独立守卫不接受另选启动 JDK 的 daemon 条件")
            writeGuardJson(run.resolve("source.json"), sources)
            for (case in CandidateGuardCase.entries) {
                val evidence = CandidateGatePaths.createPrivateDirectory(run.resolve(case.slug))
                cases[case.slug] = runCase(case, evidence, root, sources, tools, seed)
                logger.lifecycle("${case.slug}：${cases.getValue(case.slug).getValue("status")}")
            }
        } catch (error: Exception) {
            if (!expectedGuardError(error)) throw error
            writeGuardJson(index, mapOf("status" to "未通过", "reason" to reason(error), "cases" to cases))
            throw GradleException("候选守卫无法完成；证据：$index", error)
        }
        val passed = cases.values.all { it["status"] == "通过" }
        writeGuardJson(index, mapOf(
            "status" to if (passed) "通过" else "未通过",
            "toolchain" to mapOf("gradle" to GradleVersion.current().version, "java" to tools.javaVersion),
            "cases" to cases,
        ))
        candidateCheck(passed, "候选守卫未全部命中预期诊断；证据：$index")
    }

    private fun toolchain(): CandidateGuardTools {
        val gradle = gradleInstallation.orNull?.asFile?.toPath()
            ?: throw GradleException("候选守卫需要当前 Gradle 的固定安装目录")
        candidateCheck(GradleVersion.current().version == CANDIDATE_GRADLE_VERSION, "候选守卫需要 Gradle $CANDIDATE_GRADLE_VERSION")
        val requested = javaHomePath.orNull?.takeIf(String::isNotBlank)?.let { Path.of(it) }
            ?: throw GradleException("候选守卫需要显式设置 JAVA_HOME 为当前调用的 Java 17 JDK")
        candidateCheck(requested.isAbsolute, "JAVA_HOME 必须是本地绝对路径")
        val java = CandidateFiles.plainDirectory(requested.toRealPath())
        val current = Path.of(System.getProperty("java.home")).toRealPath()
        candidateCheck(java == current && Runtime.version().feature() == 17, "JAVA_HOME 必须是当前调用实际使用的 Java 17 JDK")
        val executable = gradle.resolve("bin/gradle")
        for (path in listOf(executable, java.resolve("bin/java"), java.resolve("bin/javac"))) {
            candidateCheck(Files.isExecutable(CandidateGatePaths.regular(path)), "候选守卫的固定工具不可执行：$path")
        }
        val init = CandidateFiles.plainDirectory(gradle.resolve("init.d"))
        candidateCheck(Files.list(init).use { paths -> paths.allMatch { it.fileName.toString() == "readme.txt" } },
            "候选守卫禁止使用带初始化脚本的 Gradle 安装")
        return CandidateGuardTools(executable, java, Runtime.version().toString())
    }

    private fun readOnlySeed(): Path {
        val value = dependencySeedPath.orNull?.takeIf(String::isNotBlank)
            ?: throw GradleException("请通过 GRADLE_RO_DEP_CACHE 提供已严格核验、使用相同仓库身份的普通 Gradle 依赖种子")
        val seed = CandidateFiles.plainDirectory(Path.of(value))
        val modules = CandidateFiles.plainDirectory(seed.resolve("modules-2"))
        val parentModules = parentUserHome.get().asFile.toPath().resolve("caches/modules-2")
        candidateCheck(!Files.exists(parentModules) || !Files.isSameFile(parentModules, modules),
            "GRADLE_RO_DEP_CACHE 不得指向父构建的可写依赖缓存")
        CandidateFiles.plainDirectory(modules.resolve("files-2.1"))
        val metadataAvailable = Files.list(modules).use { paths ->
            paths.anyMatch { it.fileName.toString().startsWith("metadata-2.") && Files.isDirectory(it, NOFOLLOW_LINKS) }
        }
        candidateCheck(metadataAvailable, "GRADLE_RO_DEP_CACHE 缺少已预热的模块解析元数据")
        return seed
    }

    private fun runCase(
        case: CandidateGuardCase,
        evidence: Path,
        root: Path,
        sources: Map<String, FileDigest>,
        tools: CandidateGuardTools,
        seed: Path,
    ): Map<String, Any> {
        val result = linkedMapOf<String, Any>()
        try {
            val copy = CandidateGatePaths.createPrivateDirectory(evidence.resolve("project"))
            copySources(root, copy, sources)
            val fixture = CandidateGuardFixture(case, evidence, copy)
            val home = fixture.userHome
            val gradleHome = CandidateGatePaths.createPrivateDirectory(evidence.resolve("gradle-user-home"))
            val cache = CandidateGatePaths.createPrivateDirectory(evidence.resolve("project-cache"))
            val temp = CandidateGatePaths.createPrivateDirectory(evidence.resolve("tmp"))
            val argv = listOf(
                tools.gradle.toString(), "--project-dir", copy.toString(), "--project-cache-dir", cache.toString(),
                "--gradle-user-home", gradleHome.toString(), "--offline", "--dependency-verification=strict",
                "--no-build-cache", "--rerun-tasks", "--configuration-cache", "--configuration-cache-problems=fail",
                "--isolated-projects", "--no-daemon", "--no-scan", "--no-problems-report", "--console=plain", "--max-workers=2",
                "-Dorg.gradle.java.home=${tools.javaHome}", "-Duser.home=$home", "-Djava.io.tmpdir=$temp", "-Dfile.encoding=UTF-8",
                "-Dmaven.repo.local=${fixture.mavenLocal}", "-Porg.gradle.java.installations.auto-download=false",
                "-Porg.gradle.java.installations.auto-detect=false", "-Porg.gradle.java.installations.paths=${tools.javaHome}",
                "-Pkotlin.compiler.execution.strategy=in-process", "-PloomMavenCandidateId=${fixture.candidateId}",
            ) + case.arguments
            writeGuardJson(evidence.resolve("gradle-command.json"), mapOf("argv" to argv, "cwd" to copy.toString()))
            val logPath = evidence.resolve("gradle.log")
            val exitCode = Files.newOutputStream(logPath, CREATE_NEW, WRITE).use { log ->
                exec.exec {
                    commandLine(argv)
                    workingDir(copy)
                    setEnvironment(mapOf(
                        "HOME" to home.toString(), "JAVA_HOME" to tools.javaHome.toString(), "PATH" to "/usr/bin:/bin",
                        "TMPDIR" to temp.toString(), "LC_ALL" to "C.UTF-8", "GRADLE_USER_HOME" to gradleHome.toString(),
                        "GRADLE_RO_DEP_CACHE" to seed.toString(),
                    ))
                    standardInput = ByteArrayInputStream(byteArrayOf())
                    standardOutput = log
                    errorOutput = log
                    isIgnoreExitValue = true
                }.exitValue
            }
            writeGuardJson(evidence.resolve("gradle-exit.json"), mapOf("exitCode" to exitCode))
            val log = CandidateGuardLog(exitCode, CandidateFiles.read(logPath).toString(Charsets.UTF_8))
            val effects = fixture.observe()
            result.putAll(mapOf(
                "exitCode" to exitCode, "candidateId" to fixture.candidateId, "tasks" to log.tasks,
                "observedPath" to evidence.relativize(fixture.observedWorkspace).toString(),
                "workspaceExists" to effects.workspaceExists, "repositoryExists" to effects.repositoryExists,
                "completedExists" to effects.completedExists,
            ))
            writeGuardJson(evidence.resolve("observation.json"), result)
            val wrongFailure = try {
                result["observedFailure"] = log.requireGuard(case, fixture.diagnostic)
                null
            } catch (error: GradleException) {
                error
            }
            try {
                fixture.verifySideEffects(effects)
            } catch (error: Exception) {
                if (wrongFailure == null || !expectedGuardError(error)) throw error
                result["sideEffectFailure"] = reason(error)
            }
            if (wrongFailure != null) throw wrongFailure
            result["status"] = "通过"
        } catch (error: Exception) {
            if (!expectedGuardError(error)) throw error
            result["status"] = "未通过"
            result["reason"] = reason(error)
        }
        return result
    }

    private fun copySources(root: Path, destination: Path, sources: Map<String, FileDigest>) {
        for ((relative, digest) in sources) {
            val path = CandidateFiles.safeRel(relative)
            val bytes = CandidateFiles.read(root.resolve(path))
            candidateCheck(bytes.size.toLong() == digest.size && CandidateFiles.sha256(bytes) == digest.sha256,
                "复制时守卫源码输入发生改变：$relative")
            val target = destination.resolve(path)
            Files.createDirectories(target.parent)
            Files.write(target, bytes, CREATE_NEW, WRITE)
        }
    }
}

private val PRIVATE_DIRECTORY = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
private const val CLAIM = ":claimMavenCandidateWorkspace"
private const val VALIDATE = ":gradle-plugin:validatePlugins"
private const val PUBLISH_API = ":api-model:publishMavenJavaPublicationToCandidateRepository"
private const val PUBLISH_MARKER_LOCAL = ":gradle-plugin:publishAllinMcLoomPluginMarkerMavenPublicationToMavenLocal"

private data class CandidateGuardTools(val gradle: Path, val javaHome: Path, val javaVersion: String)

internal enum class CandidateGuardCase(val slug: String, val arguments: List<String>, val failedTask: String?) {
    INVALID_ID("invalid-id", listOf(":publishMavenCandidate"), null),
    DUPLICATE_ID("duplicate-id", listOf(":publishMavenCandidate"), CLAIM),
    SKIP_VALIDATION("skip-validation", listOf(PUBLISH_API, "-x", VALIDATE), PUBLISH_API),
    SYMLINK_PARENT("symlink-parent", listOf(CLAIM), CLAIM),
    MAVEN_LOCAL("maven-local", listOf(PUBLISH_MARKER_LOCAL), PUBLISH_MARKER_LOCAL),
}

internal data class CandidateGuardTaskLine(val path: String, val state: String)

internal class CandidateGuardLog(private val exitCode: Int, log: String) {
    private val lines = log.lineSequence().toList()
    val tasks: List<CandidateGuardTaskLine> = lines.mapNotNull(TASK_LINE::matchEntire)
        .map { CandidateGuardTaskLine(it.groupValues[1], it.groupValues[2]) }
        .filterNot { it.path.startsWith(":build-logic:") || it.path.startsWith(":allinmc-loom-build-logic:") }

    fun requireGuard(case: CandidateGuardCase, diagnostic: String): String {
        candidateCheck(lines.none(INFRASTRUCTURE_FAILURE::containsMatchIn), "Gradle 缓存、严格依赖校验或任务图失败，不能视为守卫通过")
        candidateCheck(exitCode == 1 && lines.count(BUILD_FAILED::matches) == 1 &&
            "Isolated Projects is an incubating feature." in lines, "未观察到退出码 1 的 Isolated Projects 构建失败")
        val failure = lines.dropWhile { it != "* What went wrong:" }.drop(1)
            .takeWhile { !it.startsWith("* ") && !BUILD_FAILED.matches(it) }
        val matches = failure.map { line -> CAUSE_LINE.matchEntire(line)?.groupValues?.get(1) ?: line }.filter {
            if (case == CandidateGuardCase.INVALID_ID) it.startsWith(diagnostic) else it == diagnostic
        }
        candidateCheck(matches.size == 1, "未在 Gradle 失败段观察到实际守卫诊断：$diagnostic")
        val failedTask = case.failedTask
        if (failedTask == null) {
            candidateCheck(tasks.isEmpty(), "非法 ID 不应执行任何候选任务")
        } else {
            val failed = CandidateGuardTaskLine(failedTask, "FAILED")
            val failedPrefix = "Execution failed for task '$failedTask'"
            val ownsFailure = failure.any { it == "$failedPrefix." || it.startsWith("$failedPrefix (registered ") && it.endsWith(").") }
            candidateCheck(ownsFailure && tasks.filter { it.state == "FAILED" } == listOf(failed),
                "失败必须由指定任务 $failedTask 实际报出")
            candidateCheck("Configuration cache entry stored." in lines, "子构建未干净地保存配置缓存")
            when (case) {
                CandidateGuardCase.DUPLICATE_ID, CandidateGuardCase.SYMLINK_PARENT ->
                    candidateCheck(tasks == listOf(failed), "候选路径负例不应执行认领以外的生产任务")
                CandidateGuardCase.SKIP_VALIDATION, CandidateGuardCase.MAVEN_LOCAL ->
                    candidateCheck(tasks.count { it == CandidateGuardTaskLine(CLAIM, "") } == 1 && tasks.none { it.path == VALIDATE } &&
                        tasks.filter { "PublicationTo" in it.path } == listOf(failed), "没有实际认领并仅执行预期的失败发布任务")
                CandidateGuardCase.INVALID_ID -> error("非法 ID 是配置期负例")
            }
        }
        return matches.single()
    }

    companion object {
        private val TASK_LINE = Regex("^> Task (:\\S+)(?: ([^\\r\\n]+))?$")
        private val BUILD_FAILED = Regex("^BUILD FAILED(?: in .+)?$")
        private val CAUSE_LINE = Regex("^ *> (.+)$")
        private val INFRASTRUCTURE_FAILURE = Regex(
            "no cached version|dependency verification failed|error while reading task graph|" +
                "configuration cache problems found|configuration cache entry discarded|" +
                "configuration cache entry .* with [1-9]\\d* problems?|reusing configuration cache",
            RegexOption.IGNORE_CASE,
        )
    }
}

internal class CandidateGuardFixture(val case: CandidateGuardCase, val evidence: Path, val project: Path) {
    val candidateId = if (case == CandidateGuardCase.INVALID_ID) "../escaped" else case.slug
    private val tmp = CandidateGatePaths.createPrivateDirectory(project.resolve(".tmp"))
    private val linkTarget = if (case == CandidateGuardCase.SYMLINK_PARENT) {
        CandidateGatePaths.createPrivateDirectory(evidence.resolve("symlink-target"))
    } else {
        null
    }
    val candidates: Path = if (linkTarget != null) Files.createSymbolicLink(tmp.resolve("maven-candidates"), linkTarget)
        else CandidateGatePaths.createPrivateDirectory(tmp.resolve("maven-candidates"))
    private val workspace = candidates.resolve(candidateId).normalize()
    val observedWorkspace: Path = linkTarget?.resolve(candidateId) ?: workspace
    val userHome: Path = CandidateGatePaths.createPrivateDirectory(evidence.resolve("home"))
    private val mavenSettings: Path = CandidateGatePaths.createPrivateDirectory(userHome.resolve(".m2"))
    val mavenLocal: Path = CandidateGatePaths.createPrivateDirectory(mavenSettings.resolve("repository"))
    val diagnostic: String = when (case) {
        CandidateGuardCase.INVALID_ID -> "-PloomMavenCandidateId 必须是 1 至 64 位的单段候选 ID"
        CandidateGuardCase.DUPLICATE_ID -> "Maven 候选工作区已存在，必须使用新的候选 ID：$workspace"
        CandidateGuardCase.SKIP_VALIDATION -> "缺少本次 $VALIDATE 严格校验成功凭证，禁止写入 Maven 候选仓。"
        CandidateGuardCase.SYMLINK_PARENT -> "无法认领 Maven 候选工作区：$workspace：路径分段是符号链接或不是常规目录：$candidates"
        CandidateGuardCase.MAVEN_LOCAL -> "Maven 候选模式禁止发布到 Maven Local：$PUBLISH_MARKER_LOCAL"
    }
    private val sentinel = "本轮候选守卫哨兵：$candidateId\n".toByteArray(Charsets.UTF_8)
    private val duplicateSentinels = listOf("builds/api-model/libs/guard-sentinel", "repository/guard-sentinel")
    private val protected = when (case) {
        CandidateGuardCase.DUPLICATE_ID -> {
            CandidateGatePaths.createPrivateDirectory(workspace)
            duplicateSentinels.forEach { writeSentinel(workspace.resolve(it)) }
            workspace
        }
        CandidateGuardCase.SYMLINK_PARENT -> checkNotNull(linkTarget).also { writeSentinel(it.resolve("guard-sentinel")) }
        else -> null
    }
    private val before = protected?.let { snapshot(it, "before.json") }
    private val linkKey = linkTarget?.let { CandidateGatePaths.key(candidates) }
    private val localBefore = snapshot(mavenLocal.also { writeSentinel(it.resolve("guard-sentinel")) }, "maven-local-before.json")

    init {
        if (case != CandidateGuardCase.DUPLICATE_ID) {
            candidateCheck(!CandidateGatePaths.exists(observedWorkspace), "候选守卫不得复用已有对照路径")
        }
    }

    fun observe(): CandidateGuardEffects {
        val directory = Files.isDirectory(observedWorkspace, NOFOLLOW_LINKS)
        return CandidateGuardEffects(
            CandidateGatePaths.exists(observedWorkspace), directory,
            directory && CandidateGatePaths.exists(observedWorkspace.resolve("repository")),
            directory && CandidateGatePaths.exists(observedWorkspace.resolve("COMPLETED")),
        )
    }

    fun verifySideEffects(effects: CandidateGuardEffects = observe()) {
        val localAfter = snapshot(mavenLocal, "maven-local-after.json")
        val after = protected?.let { snapshot(it, "after.json") }
        candidateCheck(localAfter == localBefore, "候选守卫负例不得写入私有 Maven Local")
        when (case) {
            CandidateGuardCase.INVALID_ID -> candidateCheck(!effects.workspaceExists &&
                Files.list(CandidateFiles.plainDirectory(candidates)).use { !it.findAny().isPresent }, "非法 ID 写出了父路径或候选目录")
            CandidateGuardCase.DUPLICATE_ID -> candidateCheck(before == after && duplicateSentinels.all {
                CandidateFiles.read(workspace.resolve(it)).contentEquals(sentinel)
            }, "重复 ID 改变了哨兵或已有工作区")
            CandidateGuardCase.SKIP_VALIDATION, CandidateGuardCase.MAVEN_LOCAL -> candidateCheck(
                effects.workspaceDirectory && !effects.repositoryExists && !effects.completedExists,
                "发布守卫拒绝后只允许保留本轮诊断，不得创建候选仓或完成标记",
            )
            CandidateGuardCase.SYMLINK_PARENT -> candidateCheck(!effects.workspaceExists && before == after &&
                Files.isSymbolicLink(candidates) && Files.readSymbolicLink(candidates) == linkTarget &&
                CandidateGatePaths.key(candidates) == linkKey, "候选路径守卫改变了目录链接或私有链接目标")
        }
    }

    private fun writeSentinel(file: Path) {
        Files.createDirectories(file.parent)
        Files.write(file, sentinel, CREATE_NEW, WRITE)
    }

    private fun snapshot(path: Path, name: String): Map<String, TreeEntryDigest> = CandidateFiles.snapshot(path).also { entries ->
        writeGuardJson(evidence.resolve(name), entries.mapValues { (_, entry) -> mapOf(
            "mode" to entry.mode, "inode" to entry.inode, "device" to entry.device, "ownerUid" to entry.ownerUid,
            "linkCount" to entry.linkCount, "modifiedTime" to entry.modifiedTime.toString(),
            "changeTime" to entry.changeTime.toString(), "digest" to entry.digest,
        ) })
    }
}

internal data class CandidateGuardEffects(
    val workspaceExists: Boolean,
    val workspaceDirectory: Boolean,
    val repositoryExists: Boolean,
    val completedExists: Boolean,
)

private fun writeGuardJson(path: Path, value: Any) {
    Files.writeString(path, CandidateFiles.jsonValue(value).toPrettyString() + "\n", Charsets.UTF_8, CREATE_NEW, WRITE)
}

private fun expectedGuardError(error: Exception): Boolean =
    error is GradleException || error is IOException || error is IllegalArgumentException

private fun reason(error: Exception): String = error.message ?: "候选守卫发生未说明原因的本地错误"
