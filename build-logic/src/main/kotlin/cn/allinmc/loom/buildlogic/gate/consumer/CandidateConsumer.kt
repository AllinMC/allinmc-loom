package cn.allinmc.loom.buildlogic.gate.consumer

import cn.allinmc.loom.buildlogic.gate.CANDIDATE_DATABASE_FILES
import cn.allinmc.loom.buildlogic.gate.CANDIDATE_DATABASE_FIXTURE
import cn.allinmc.loom.buildlogic.gate.CANDIDATE_FIXTURE
import cn.allinmc.loom.buildlogic.gate.CANDIDATE_GRADLE_VERSION
import cn.allinmc.loom.buildlogic.gate.CandidateFiles
import cn.allinmc.loom.buildlogic.gate.CandidateGateEvidence
import cn.allinmc.loom.buildlogic.gate.CandidateGateExecResult
import cn.allinmc.loom.buildlogic.gate.CandidateGateJson
import cn.allinmc.loom.buildlogic.gate.CandidateGatePaths
import cn.allinmc.loom.buildlogic.gate.CandidateGateToolchain
import cn.allinmc.loom.buildlogic.gate.FileDigest
import cn.allinmc.loom.buildlogic.gate.TreeEntryDigest
import cn.allinmc.loom.buildlogic.gate.candidateCheck
import cn.allinmc.loom.buildlogic.isAsciiAlphanumeric
import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.net.URISyntaxException
import org.gradle.process.ExecOperations
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.FileTime

internal enum class ConsumerCacheEvidence(val entry: String) { STORED("stored"), REUSED("reused") }

internal object CandidateConsumerOutput {
    val tasks = listOf(":loomValidate", ":loomValidateDatabase")
    private val problem = Regex(
        "(?i)^\\s*(?:[1-9]\\d* (?:configuration cache )?problems?\\b.*|configuration cache entry .* with [1-9]\\d* problems?\\b.*)$",
    )
    private val success = Regex("BUILD SUCCESSFUL(?: in .+)?")
    private val failed = Regex("BUILD FAILED(?: in .+)?")
    private const val repositoriesHeading = "  Searched in the following repositories:"
    private const val daemonSettings = " (no Daemon JVM specified, using current Java home)"

    private fun isExpectedRepository(line: String?, label: String, expected: Path): Boolean {
        val prefix = "    $label("
        if (line == null || !line.startsWith(prefix) || !line.endsWith(')')) return false
        val reported = try {
            URI(line.substring(prefix.length, line.lastIndex))
        } catch (_: URISyntaxException) {
            return false
        }
        // 使用夹具传给 Gradle 的同一文件 URI 表示，不规范化或跟随日志中的路径。
        return reported == CandidateGatePaths.directory(expected).toFile().toURI()
    }

    fun verifyMissingMarker(code: Int, output: String, version: String, empty: Path, external: Path) {
        val request = "Plugin [id: 'cn.allinmc.loom', version: '$version'] was not found in any of the following sources:"
        val marker = "cn.allinmc.loom:cn.allinmc.loom.gradle.plugin:$version"
        val missing = "- Plugin Repositories (could not resolve plugin artifact '$marker')"
        val lines = output.lineSequence().toList()
        val repositories = lines.indexOf(repositoriesHeading)
        val afterRepositories = lines.getOrNull(repositories + 3)
        val expectedFiles = empty != external && lines.count { it == repositoriesHeading } == 1 &&
            isExpectedRepository(lines.getOrNull(repositories + 1), "loomCandidate", empty) &&
            isExpectedRepository(lines.getOrNull(repositories + 2), "verifiedRuntimeDependencies", external) &&
            (afterRepositories.isNullOrBlank() || afterRepositories == "* Try:")
        candidateCheck(
            code == 1 && lines.count { it == request } == 1 && lines.count { it == missing } == 1 &&
                lines.count { it == "FAILURE: Build failed with an exception." } == 1 &&
                lines.count { it.matches(failed) } == 1 && lines.none { it.matches(success) } &&
                lines.none { it.startsWith("> Task ") || "dependency verification failed" in it.lowercase() || problem.matches(it) } &&
                expectedFiles,
            "空仓未明确因本版本的精确 marker 不存在而失败",
        )
    }

    fun verifySuccess(code: Int, output: String, cache: ConsumerCacheEvidence) {
        val lines = output.lineSequence().toList()
        candidateCheck(
            code == 0 && lines.count { it.matches(success) } == 1 && lines.none { it.matches(failed) || it.startsWith("FAILURE:") },
            "独立消费者未实际成功，详见私有日志",
        )
        candidateCheck(lines.count { it == "Isolated Projects is an incubating feature." } == 1, "独立消费者未启用 Isolated Projects")
        val expectedEntry = "Configuration cache entry ${cache.entry}."
        val beganReuse = lines.count { it == "Reusing configuration cache." }
        candidateCheck(
            lines.filter { it.startsWith("Configuration cache entry ") } == listOf(expectedEntry) &&
                lines.none { problem.matches(it) } && beganReuse == if (cache == ConsumerCacheEvidence.REUSED) 1 else 0,
            "独立消费者配置缓存未干净地 ${cache.entry}",
        )
        val executed = lines.filter { it.startsWith("> Task ") }
        candidateCheck(
            executed.size == tasks.size && executed.toSet() == tasks.map { "> Task $it" }.toSet() &&
                lines.count { it == "2 actionable tasks: 2 executed" } == 1,
            "独立消费者没有实际且仅执行两项验证任务",
        )
    }

    fun verifyToolchain(result: CandidateGateExecResult, toolchain: CandidateGateToolchain): String {
        val lines = result.output.lineSequence().toList()
        val revisionPattern = Regex("Revision:[ \\t]+([0-9a-f]{40})")
        val revisions = lines.mapNotNull { revisionPattern.matchEntire(it)?.groupValues?.get(1) }
        val java = Regex("Launcher JVM:[ \\t]+${Regex.escape(toolchain.javaVersion)}(?: .*)?")
        val daemonPrefix = "Daemon JVM:"
        val daemonBody = lines.filter { it.startsWith(daemonPrefix) }.singleOrNull()?.removePrefix(daemonPrefix)
        val expectedDaemon = "${toolchain.javaHome}$daemonSettings"
        candidateCheck(
            result.exit == 0 && lines.count { it == "Gradle $CANDIDATE_GRADLE_VERSION" } == 1 && revisions.size == 1 &&
                lines.count { it.matches(java) } == 1 && daemonBody?.firstOrNull() in listOf(' ', '\t') &&
                daemonBody?.trimStart(' ', '\t') == expectedDaemon,
            "独立进程未使用固定 Gradle 9.9.1 与本地 Java 17",
        )
        return revisions.single()
    }
}

internal object CandidateConsumerSummary {
    private const val summary = "reports/allinmc-loom/version-database-summary.json"
    private val digestPattern = Regex("[0-9a-f]{64}")

    private fun isConfigurationCacheReport(relative: String): Boolean {
        val parts = relative.split('/')
        return parts.size == 5 && parts[0] == "reports" && parts[1] == "configuration-cache" &&
            parts[4] == "configuration-cache-report.html" &&
            (2..3).all { parts[it].isNotEmpty() && parts[it].all(Char::isAsciiAlphanumeric) }
    }

    fun expected(fixture: ByteArray): JsonNode {
        val document = CandidateGateJson.read(fixture)
        val records = document.path("records")
        val recordId = "test-unverified-fabric"
        val sha = document.path("contentSha256")
        val snapshotId = document.path("snapshotId")
        candidateCheck(
            records.isArray && records.size() == 1 && records[0].path("id").asText() == recordId &&
                records[0].path("status").asText() == "unverified" && sha.isTextual && sha.textValue().matches(digestPattern) &&
                snapshotId.isTextual && snapshotId.textValue().isNotBlank(),
            "消费者只能校验单一合成未验证记录",
        )
        return CandidateGateJson.tree(mapOf(
            "schema" to 1, "contentSha256" to sha.textValue(), "recordCount" to 1,
            "recordIds" to listOf(recordId), "snapshotId" to snapshotId.textValue(),
        ))
    }

    fun verifyOutputs(output: Path, expectSummary: Boolean) {
        // 缺少插件时 Gradle 仍可能写配置缓存诊断页；退出码和缓存问题继续由日志独立核验。
        val entries = if (CandidateGatePaths.exists(output)) CandidateFiles.treeEntries(output) else emptyMap()
        val files = entries.filterValues { it.regular }
        candidateCheck(
            (!expectSummary || summary in files) && files.all { (path, file) ->
                file.linkCount == 1 && (isConfigurationCacheReport(path) || (expectSummary && path == summary))
            },
            if (expectSummary) "消费者缺少数据库汇总或生成了验证报告之外的产物" else "空仓消费者生成了 Gradle 配置缓存报告之外的产物",
        )
        val directories = setOf(".") + files.keys.flatMap { path ->
            generateSequence(path.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "") }
                .takeWhile { it.isNotEmpty() }.toList()
        }
        candidateCheck(entries.filterValues { it.directory }.keys.all { it in directories }, "消费者生成了验证报告之外的目录")
    }

    fun archive(evidence: CandidateGateEvidence, project: Path, phase: String, expected: JsonNode): FileTime {
        val output = project.resolve("build")
        verifyOutputs(output, expectSummary = true)
        val file = CandidateGatePaths.regular(output.resolve(summary))
        val data = CandidateFiles.read(file, 32768)
        candidateCheck(CandidateGateJson.read(data) == expected, "数据库验证未生成合成记录的预期汇总")
        evidence.write("$phase-summary.json", data)
        return Files.getLastModifiedTime(file, NOFOLLOW_LINKS)
    }
}

internal class CandidateConsumer(
    private val evidence: CandidateGateEvidence,
    private val toolchain: CandidateGateToolchain,
    private val exec: ExecOperations,
) {
    private data class Sandbox(val project: Path, val home: Path, val gradleHome: Path, val cache: Path, val tmp: Path) {
        fun environment(javaHome: Path) = mapOf(
            "PATH" to "/usr/bin:/bin", "HOME" to home.toString(), "JAVA_HOME" to javaHome.toString(),
            "LANG" to "C.UTF-8", "LC_ALL" to "C.UTF-8", "GRADLE_USER_HOME" to gradleHome.toString(), "TMPDIR" to tmp.toString(),
        )

        fun options() = listOf(
            "--project-dir", project.toString(), "--gradle-user-home", gradleHome.toString(), "--project-cache-dir", cache.toString(),
            "-Duser.home=$home", "-Djava.io.tmpdir=$tmp", "--offline", "--dependency-verification=strict", "--no-daemon", "--no-scan",
            "--console=plain", "-Dfile.encoding=UTF-8",
        )

        fun checkCleanRunner() {
            for (subpath in listOf("init.gradle", "init.gradle.kts", "init.d", "gradle.properties")) {
                candidateCheck(!CandidateGatePaths.exists(gradleHome.resolve(subpath)), "独立 Gradle 用户目录出现初始化配置")
            }
        }
    }

    private data class Fixture(
        val sandbox: Sandbox,
        val inputs: Map<Path, FileDigest>,
        val trees: Map<Path, Map<String, TreeEntryDigest>>,
        val expectedSummary: JsonNode,
    ) {
        fun verifyReadOnlyInputs() {
            sandbox.checkCleanRunner()
            candidateCheck(inputs.all { (file, digest) -> CandidateFiles.sha256(CandidateGatePaths.regular(file)) == digest }, "消费者脚本发生改变")
            candidateCheck(trees.all { (root, before) -> CandidateFiles.snapshot(root) == before }, "消费者夹具或校验表发生改变")
        }
    }

    fun probe(): String {
        val isolation = sandbox("toolchain")
        return CandidateConsumerOutput.verifyToolchain(
            evidence.run(exec, "toolchain", listOf(toolchain.command.toString()) + isolation.options() + "--version", isolation.project,
                isolation.environment(toolchain.javaHome)),
            toolchain,
        )
    }

    fun install(
        version: String,
        repository: Path,
        external: Path,
        empty: Path,
        artifactFiles: Map<String, FileDigest>,
        externalFiles: Map<String, FileDigest>,
        sourceFiles: Map<String, FileDigest>,
        recheckRepositories: () -> Unit,
    ) {
        val negative = fixture("negative", version, artifactFiles, externalFiles, sourceFiles)
        val positive = fixture("positive", version, artifactFiles, externalFiles, sourceFiles)
        val negativeCommand = command(negative.sandbox, empty, external)
        val positiveCommand = command(positive.sandbox, repository, external)
        recheckRepositories()
        evidence.stage = "空仓缺少本版本 marker 负对照"
        val missing = execute("negative", negative, negativeCommand)
        CandidateConsumerOutput.verifyMissingMarker(missing.exit, missing.output, version, empty, external)
        CandidateConsumerSummary.verifyOutputs(negative.sandbox.project.resolve("build"), expectSummary = false)
        recheckRepositories()

        evidence.stage = "独立消费者首跑"
        candidateCheck(!CandidateGatePaths.exists(positive.sandbox.project.resolve("build")), "独立消费者首跑前发现旧任务产物")
        val first = execute("first", positive, positiveCommand)
        CandidateConsumerOutput.verifySuccess(first.exit, first.output, ConsumerCacheEvidence.STORED)
        val firstTime = CandidateConsumerSummary.archive(evidence, positive.sandbox.project, "first", positive.expectedSummary)
        recheckRepositories()

        evidence.stage = "独立消费者复跑"
        val second = execute("second", positive, positiveCommand)
        CandidateConsumerOutput.verifySuccess(second.exit, second.output, ConsumerCacheEvidence.REUSED)
        val secondTime = CandidateConsumerSummary.archive(evidence, positive.sandbox.project, "second", positive.expectedSummary)
        candidateCheck(secondTime > firstTime, "消费者复跑未重新生成数据库汇总")
        recheckRepositories()
    }

    private fun execute(phase: String, fixture: Fixture, command: List<String>): CandidateGateExecResult {
        fixture.verifyReadOnlyInputs()
        val sandbox = fixture.sandbox
        val result = evidence.run(exec, phase, command, sandbox.project, sandbox.environment(toolchain.javaHome))
        evidence.requireOwner()
        fixture.verifyReadOnlyInputs()
        return result
    }

    private fun sandbox(scope: String): Sandbox {
        val base = evidence.directory(evidence.work.resolve(scope))
        return Sandbox(
            evidence.directory(base.resolve("project")), evidence.directory(base.resolve("home")),
            evidence.directory(base.resolve("gradle-home")), evidence.directory(base.resolve("project-cache")),
            evidence.directory(base.resolve("tmp")),
        )
    }

    private fun fixture(
        scope: String,
        version: String,
        artifacts: Map<String, FileDigest>,
        external: Map<String, FileDigest>,
        sources: Map<String, FileDigest>,
    ): Fixture {
        val sandbox = sandbox(scope)
        val project = sandbox.project
        val fixtureDir = evidence.directory(project.resolve("fixtures"))
        val gradleDir = evidence.directory(project.resolve("gradle"))
        fun frozenSource(relative: String, maximum: Long): ByteArray {
            val bytes = CandidateFiles.read(evidence.root.resolve(relative), maximum)
            candidateCheck(
                FileDigest(bytes.size.toLong(), CandidateFiles.sha256(bytes)) == sources[relative],
                "独立消费者夹具不匹配本轮已固定源码：$relative",
            )
            return bytes
        }
        val token = "@LOOM_CANDIDATE_VERSION@"
        val build = frozenSource("$CANDIDATE_FIXTURE/build.gradle.kts", 65536).toString(Charsets.UTF_8)
        candidateCheck(build.indexOf(token) >= 0 && build.indexOf(token) == build.lastIndexOf(token), "消费者必须恰有一个精确版本字段")
        CandidateGateEvidence.writeNew(project.resolve("build.gradle.kts"), build.replace(token, version).toByteArray(Charsets.UTF_8))
        CandidateGateEvidence.writeNew(project.resolve("settings.gradle.kts"), frozenSource("$CANDIDATE_FIXTURE/settings.gradle.kts", 65536))
        for (name in CANDIDATE_DATABASE_FILES) {
            CandidateGateEvidence.writeNew(fixtureDir.resolve(name), frozenSource("$CANDIDATE_DATABASE_FIXTURE/$name", 1024L * 1024))
        }
        candidateCheck(artifacts.size == 13 && external.size == 21 && (artifacts.keys + external.keys).size == 34, "消费严格校验表必须恰有 34 件制品")
        ConsumerInventory.writeConsumerVerification(gradleDir.resolve("verification-metadata.xml"), artifacts, external)
        val scripts = listOf(project.resolve("build.gradle.kts"), project.resolve("settings.gradle.kts"))
        return Fixture(
            sandbox, scripts.associateWith(CandidateFiles::sha256),
            listOf(fixtureDir, gradleDir).associateWith(CandidateFiles::freeze),
            CandidateConsumerSummary.expected(CandidateFiles.read(fixtureDir.resolve("version-database.json"), 1024L * 1024)),
        )
    }

    private fun command(sandbox: Sandbox, repository: Path, external: Path): List<String> =
        listOf(toolchain.command.toString()) + sandbox.options() + listOf(
            "--no-build-cache", "--rerun-tasks", "--configuration-cache", "--configuration-cache-problems=fail", "--isolated-projects",
            "--no-problems-report", "--max-workers=2", "-Porg.gradle.java.installations.auto-download=false",
            "-PloomCandidateRepository=$repository", "-PloomExternalRepository=$external",
        ) + CandidateConsumerOutput.tasks
}
