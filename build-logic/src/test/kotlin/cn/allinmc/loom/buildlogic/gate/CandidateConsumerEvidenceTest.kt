package cn.allinmc.loom.buildlogic.gate

import cn.allinmc.loom.buildlogic.gate.consumer.CandidateConsumerOutput
import cn.allinmc.loom.buildlogic.gate.consumer.CandidateConsumerSummary
import cn.allinmc.loom.buildlogic.gate.consumer.ConsumerCacheEvidence
import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class CandidateConsumerEvidenceTest {
    @TempDir
    lateinit var workspace: Path

    @Test
    fun `空仓必须以唯一的本版本 marker 缺失退出且无任务`() {
        val empty = Files.createDirectory(workspace.resolve("empty repo (本轮)"))
        val external = Files.createDirectory(workspace.resolve("external"))
        val alien = Files.createDirectory(workspace.resolve("another-run"))
        val alias = Files.createSymbolicLink(workspace.resolve("alias"), empty)
        val negative = negative.replace("file:/empty/", empty.toFile().toURI().toString())
            .replace("file:/external/", external.toFile().toURI().toString())
        val emptyUri = empty.toFile().toURI().toString()
        assertDoesNotThrow { CandidateConsumerOutput.verifyMissingMarker(1, negative, "0.1.0", empty, external) }
        assertThrows(GradleException::class.java) {
            CandidateConsumerOutput.verifyMissingMarker(1, negative.replace(emptyUri, alias.toFile().toURI().toString()), "0.1.0", alias, external)
        }
        for ((code, altered) in listOf(
            0 to negative,
            2 to negative,
            1 to "BUILD FAILED in 1s\n",
            1 to negative.replace(":0.1.0'", ":9.0.0'"),
            1 to negative.replace("version: '0.1.0'", "version: '9.0.0'"),
            1 to negative.replace(emptyUri, "https://example.invalid/"),
            1 to negative.replace(emptyUri, "file://host/empty/"),
            1 to negative.replace(emptyUri, "$emptyUri?query"),
            1 to negative.replace(emptyUri, "$emptyUri#fragment"),
            1 to negative.replace(emptyUri, "$emptyUri./"),
            1 to negative.replace(emptyUri, "$emptyUri/"),
            1 to negative.replace(emptyUri, alien.toFile().toURI().toString()),
            1 to negative.replace(external.toFile().toURI().toString(), emptyUri),
            1 to negative.replace("loomCandidate(", "otherLabel("),
            1 to negative.replace("* Try:", "    OtherRepository(file:/other/)\n* Try:"),
            1 to "$negative\n> Task :loomValidate FAILED\n",
            1 to "$negative\nDependency verification failed\n",
            1 to "$negative\nFAILURE: Build failed with an exception.\n",
        )) {
            assertThrows(GradleException::class.java) {
                CandidateConsumerOutput.verifyMissingMarker(code, altered, "0.1.0", empty, external)
            }
        }
    }

    @Test
    fun `工具链日志必须逐字匹配本轮 Java 路径和无 daemon 设置诊断`() {
        val home = workspace.resolve("JDK (1)+[x]")
        val toolchain = CandidateGateToolchain(workspace, home, "17.0.9", emptyMap())
        val revision = "0123456789abcdef".repeat(2) + "01234567"
        val settings = "(no Daemon JVM specified, using current Java home)"
        val valid = """
            Gradle 9.9.1
            Revision:      $revision
            Launcher JVM:  17.0.9 (合成供应商)
            Daemon JVM:    $home $settings
        """.trimIndent()
        assertEquals(revision, CandidateConsumerOutput.verifyToolchain(CandidateGateExecResult(0, valid), toolchain))
        val invalid = listOf(
            valid.replace("$home $settings", "$home-sibling $settings"),
            valid.replace("$home $settings", "$home/./ $settings"),
            valid.replace(settings, "(using Gradle daemon settings)"),
            valid.replace(" $settings", ""),
            valid.replace("17.0.9", "17.0.90"),
            "$valid\nDaemon JVM:    $home (using other settings)",
        )
        for (output in invalid) {
            assertThrows(GradleException::class.java) {
                CandidateConsumerOutput.verifyToolchain(CandidateGateExecResult(0, output), toolchain)
            }
        }
    }

    @Test
    fun `根版本保留首位数字和最多六十四位的约束`() {
        val file = workspace.resolve("VERSION")
        for (version in listOf("0", "0A_-.beta", "0" + "x".repeat(63))) {
            Files.writeString(file, "$version\n")
            assertEquals(version, CandidateGateSource.version(workspace))
        }
        for (version in listOf("", "_1", "v1", "１", "0/1", "0\\1", "1\r\n2", "0-SnApShOt", "0" + "x".repeat(64))) {
            Files.writeString(file, version)
            assertThrows(GradleException::class.java, { CandidateGateSource.version(workspace) }, version)
        }
    }

    @Test
    fun `证据认领保留设备名限制并拒绝越界或间接目录`() {
        for (id in listOf("", "_start", "x.", "x/y", "x\\y", "é", "CoN", "PrN", "AuX", "nul", "cOm9", "LPT1", "x".repeat(65))) {
            assertThrows(GradleException::class.java, { CandidateGateEvidence.claim(workspace, id) }, id)
        }
        for (id in listOf("A", "COM0", "COM10", "lpt0", "CON-x_9", "x".repeat(64))) {
            assertEquals(id, CandidateGateEvidence.claim(workspace, id).work.fileName.toString())
        }
        val evidence = CandidateGateEvidence.claim(workspace, "proof")
        for (relative in listOf("", "../sibling", "child/../alias")) {
            assertThrows(GradleException::class.java, { evidence.directory(evidence.work.resolve(relative)) }, relative)
        }
        Files.createSymbolicLink(evidence.work.resolve("link"), workspace)
        assertThrows(GradleException::class.java) { evidence.directory(evidence.work.resolve("link/subdir")) }
        evidence.write("a-1.2.json", byteArrayOf(1))
        for (name in listOf("", "1.json", "a_b.json", "a/file.json", "a\\file.json", "a-1.2.json")) {
            assertThrows(GradleException::class.java, { evidence.write(name, byteArrayOf(2)) }, name)
        }
    }

    @Test
    fun `双跑必须实跑两项任务且分别干净首存与复用`() {
        assertDoesNotThrow { CandidateConsumerOutput.verifySuccess(0, first, ConsumerCacheEvidence.STORED) }
        assertDoesNotThrow { CandidateConsumerOutput.verifySuccess(0, second, ConsumerCacheEvidence.REUSED) }
        for (altered in listOf(
            second,
            first.replace("\n> Task :loomValidateDatabase", " UP-TO-DATE\n> Task :loomValidateDatabase"),
            first.replace("\n> Task :loomValidateDatabase", " FROM-CACHE\n> Task :loomValidateDatabase"),
            "$first\n1 configuration cache problem was found.\n",
            "$first\n2 problems were found storing the configuration cache.\n",
            "$first\nConfiguration cache entry reused.\n",
            "$first\n> Task :loomBuildFabric\n",
            first.replace("Isolated Projects is an incubating feature.", ""),
        )) {
            assertThrows(GradleException::class.java) {
                CandidateConsumerOutput.verifySuccess(0, altered, ConsumerCacheEvidence.STORED)
            }
        }
    }

    @Test
    fun `数据库汇总只接受合成记录的完整字段且重复 JSON 键失败`() {
        val fixture = """{"snapshotId":"合成记录","contentSha256":"${"a".repeat(64)}","records":[{"id":"test-unverified-fabric","status":"unverified"}]}"""
        val expected = CandidateConsumerSummary.expected(fixture.toByteArray())
        val summary = """{"schema":1,"snapshotId":"合成记录","contentSha256":"${"a".repeat(64)}","recordCount":1,"recordIds":["test-unverified-fabric"]}"""
        assertEquals(expected, CandidateGateJson.read(summary.toByteArray()))
        for (invalidFixture in listOf(
            fixture.replace("unverified\"", "supported\""),
            fixture.replace("test-unverified-fabric", "other"),
            fixture.replace("\"records\":[{", "\"records\":[{}, {"),
            "$fixture null",
            fixture.replace("\"snapshotId\":", "\"snapshotId\":\"干扰\",\"snapshotId\":"),
        )) {
            assertThrows(Exception::class.java) { CandidateConsumerSummary.expected(invalidFixture.toByteArray()) }
        }
        assertThrows(Exception::class.java) {
            CandidateGateJson.read(summary.replace("\"schema\":1", "\"schema\":1,\"schema\":1").toByteArray())
        }
    }

    @Test
    fun `空仓仅接受 Gradle 自有缓存报告而正向另需数据库汇总`() {
        val build = workspace.resolve("build")
        assertDoesNotThrow { CandidateConsumerSummary.verifyOutputs(build, expectSummary = false) }
        val report = build.resolve("reports/configuration-cache/abc123/def456/configuration-cache-report.html")
        Files.createDirectories(report.parent)
        Files.writeString(report, "<html>Gradle</html>")
        assertDoesNotThrow { CandidateConsumerSummary.verifyOutputs(build, expectSummary = false) }
        assertThrows(GradleException::class.java) { CandidateConsumerSummary.verifyOutputs(build, expectSummary = true) }
        val summary = build.resolve("reports/allinmc-loom/version-database-summary.json")
        Files.createDirectory(summary.parent)
        Files.writeString(summary, "{}")
        assertThrows(GradleException::class.java) { CandidateConsumerSummary.verifyOutputs(build, expectSummary = false) }
        assertDoesNotThrow { CandidateConsumerSummary.verifyOutputs(build, expectSummary = true) }
    }

    @Test
    fun `消费报告路径拒绝额外产物和链接`() {
        val build = Files.createDirectory(workspace.resolve("build"))
        val report = build.resolve("reports/configuration-cache/abc123/def456/configuration-cache-report.html")
        Files.createDirectories(report.parent)
        val other = Files.writeString(report.resolveSibling("other.html"), "不是配置缓存报告")
        assertThrows(GradleException::class.java) { CandidateConsumerSummary.verifyOutputs(build, expectSummary = false) }
        Files.delete(other)
        val misplaced = Files.writeString(report.parent.parent.resolve(report.fileName), "缺少一级目录")
        assertThrows(GradleException::class.java) { CandidateConsumerSummary.verifyOutputs(build, expectSummary = false) }
        Files.delete(misplaced)
        for (relative in listOf("abc123/def456/extra", "abc-123/def456", "abc123/中文", "abc123/def_456")) {
            val rejected = workspace.resolve("rejected")
            val malformed = rejected.resolve("reports/configuration-cache/$relative/configuration-cache-report.html")
            Files.createDirectories(malformed.parent)
            Files.writeString(malformed, "报告形状不符")
            assertThrows(GradleException::class.java, { CandidateConsumerSummary.verifyOutputs(rejected, expectSummary = false) }, relative)
            Files.delete(malformed)
            generateSequence(malformed.parent) { it.parent }.takeWhile { it != workspace }.forEach(Files::delete)
        }
        val external = Files.writeString(workspace.resolve("external.html"), "目录外报告")
        Files.createSymbolicLink(report, external)
        assertThrows(IllegalArgumentException::class.java) { CandidateConsumerSummary.verifyOutputs(build, expectSummary = false) }
        Files.delete(report)
        Files.createLink(report, external)
        assertThrows(GradleException::class.java) { CandidateConsumerSummary.verifyOutputs(build, expectSummary = false) }
        Files.delete(report)
        Files.delete(report.parent)
        val externalDir = Files.createDirectory(workspace.resolve("external-dir"))
        Files.createSymbolicLink(report.parent, externalDir)
        assertThrows(IllegalArgumentException::class.java) { CandidateConsumerSummary.verifyOutputs(build, expectSummary = false) }
    }

    @Test
    fun `源清单比较可发现改写清理和符号替换`() {
        val fixture = Files.createDirectory(workspace.resolve("fixture"))
        val source = Files.writeString(fixture.resolve("entry"), "核验前的字节")
        val before = CandidateGatePaths.fileInventory(fixture)
        assertEquals(setOf("entry"), before.keys)
        Files.writeString(source, "发生漂移")
        assertEquals(false, before == CandidateGatePaths.fileInventory(fixture))
        Files.delete(source)
        assertEquals(emptyMap<String, FileDigest>(), CandidateGatePaths.fileInventory(fixture))
        Files.createSymbolicLink(source, Files.writeString(workspace.resolve("other"), "核验前的字节"))
        assertThrows(GradleException::class.java) { CandidateGatePaths.fileInventory(fixture) }
    }

    @Test
    fun `候选只读取现行 Schema 资源和目标夹具不读取旧根`() {
        fun write(relative: String, text: String = "合成输入"): Path {
            val file = workspace.resolve(relative)
            Files.createDirectories(file.parent)
            return Files.writeString(file, text)
        }
        listOf("LICENSE", "VERSION", "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat",
            "api-model/build.gradle.kts", "engine/build.gradle.kts", "gradle-plugin/build.gradle.kts", "integration-tests/build.gradle.kts",
            "build-logic/build.gradle.kts", "build-logic/settings.gradle.kts",
            "integration-tests/fixtures/maven-consumer/build.gradle.kts", "integration-tests/fixtures/maven-consumer/settings.gradle.kts",
            "integration-tests/src/test/resources/fixtures/version-database.json", "integration-tests/src/test/resources/fixtures/version-database.json.sha256",
        ).forEach { write(it) }
        listOf("api-model/src/main", "gradle-plugin/src/main", "config", "gradle", "build-logic/src")
            .forEach { Files.createDirectories(workspace.resolve(it)) }
        val engineSchema = "engine/src/main/resources/build-plan.schema.json"
        val targetSchema = "integration-tests/src/test/resources/fixtures/target.schema.json"
        val activeSchemas = listOf(engineSchema, targetSchema).associateWith { CandidateFiles.sha256(write(it, it)) }
        val before = CandidateGateSource.files(workspace)
        assertEquals(activeSchemas, before.filterKeys { it.endsWith(".schema.json") })

        val oldRoot = write("schemas/build-plan.schema.json", "旧版 Schema").parent
        assertEquals(before, CandidateGateSource.files(workspace))
        Files.createSymbolicLink(oldRoot.resolve("unrelated.schema.json"), workspace.resolve("absent"))
        assertEquals(before, CandidateGateSource.files(workspace))
        val archive = Files.move(oldRoot, workspace.resolve("archive"))
        Files.createSymbolicLink(oldRoot, archive)
        assertEquals(before, CandidateGateSource.files(workspace))
    }

    @Test
    fun `缺件或索引后复核失败均不写完成标记`() {
        val evidence = CandidateGateEvidence.claim(workspace, "proof")
        val candidate = Files.createDirectories(evidence.candidate)
        val completed = candidate.resolve("COMPLETED")
        assertThrows(GradleException::class.java) { evidence.finish(completed) {} }
        assertFalse(Files.exists(evidence.index))
        assertFalse(Files.exists(completed))
        populateEvidence(evidence)
        assertThrows(GradleException::class.java) { evidence.finish(completed) { throw GradleException("生产凭证已变更") } }
        assertFalse(Files.exists(completed))
        evidence.failure("生产凭证已变更")
        assertEquals("未通过", CandidateGateJson.read(Files.readAllBytes(evidence.work.resolve("failure.json"))).path("status").textValue())
    }

    @Test
    fun `最终完成标记绑定实际索引且不覆盖旧证据`() {
        val evidence = CandidateGateEvidence.claim(workspace, "proof")
        val completed = Files.createDirectories(evidence.candidate).resolve("COMPLETED")
        populateEvidence(evidence)
        evidence.finish(completed) {}
        val marker = CandidateGateJson.read(Files.readAllBytes(completed))
        assertEquals(evidence.indexRelative, marker.path("index").textValue())
        assertEquals(CandidateFiles.sha256(evidence.index).sha256, marker.path("indexSha256").textValue())
        assertThrows(Exception::class.java) { evidence.finish(completed) {} }
        assertEquals(marker, CandidateGateJson.read(Files.readAllBytes(completed)))
    }

    private fun populateEvidence(evidence: CandidateGateEvidence) {
        val names = listOf(
            "source-inputs.json", "external-inputs.json", "toolchain-inputs.json", "strict-validation.json", "producer-evidence.json",
            "artifact-integrity.json", "repository-before.json", "repository-after.json", "first-summary.json", "second-summary.json", "summary.json",
        ) + listOf("toolchain", "negative", "first", "second").flatMap { listOf("$it-command.json", "$it-exit.json", "$it.log") }
        names.forEach { evidence.json(it, emptyMap<String, String>()) }
    }

    private val first = """
        Isolated Projects is an incubating feature.
        Calculating task graph as no cached configuration is available for tasks: :loomValidate :loomValidateDatabase
        > Task :loomValidate
        > Task :loomValidateDatabase
        BUILD SUCCESSFUL in 1s
        2 actionable tasks: 2 executed
        Configuration cache entry stored.
    """.trimIndent()

    private val second = first.replace(
        "Calculating task graph as no cached configuration is available for tasks: :loomValidate :loomValidateDatabase",
        "Reusing configuration cache.",
    ).replace("entry stored", "entry reused")

    private val negative = """
        FAILURE: Build failed with an exception.
        Plugin [id: 'cn.allinmc.loom', version: '0.1.0'] was not found in any of the following sources:
        - Plugin Repositories (could not resolve plugin artifact 'cn.allinmc.loom:cn.allinmc.loom.gradle.plugin:0.1.0')
          Searched in the following repositories:
            loomCandidate(file:/empty/)
            verifiedRuntimeDependencies(file:/external/)
        * Try:
        BUILD FAILED in 1s
    """.trimIndent()
}
