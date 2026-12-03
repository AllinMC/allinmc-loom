package cn.allinmc.loom.buildlogic.gate

import java.nio.file.Files
import java.nio.file.Path
import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CandidateGuardsTest {
    @TempDir
    lateinit var temp: Path

    @Test
    @DisplayName("非法 ID 必须在真实失败段报错且没有执行任何生产任务")
    fun invalidIdRequiresConfigurationFailure() {
        val fixture = fixture(CandidateGuardCase.INVALID_ID)
        val log = failure(fixture, "> Task :build-logic:jar")
        CandidateGuardLog(1, log).requireGuard(fixture.case, fixture.diagnostic)
        assertRejected(fixture, log, exitCode = 0)
        assertRejected(fixture, log.replace("> ${fixture.diagnostic}\n", "") + "\n> ${fixture.diagnostic}")
        assertRejected(fixture, log.replace("* What went wrong:", "> Task :publishMavenCandidate FAILED\n* What went wrong:"))
    }

    @Test
    @DisplayName("只接受 Gradle 插件应用失败段中唯一的嵌套非法 ID 诊断")
    fun acceptsOnlyUniqueNestedGuardDiagnostic() {
        val fixture = fixture(CandidateGuardCase.INVALID_ID)
        val diagnostic = "${fixture.diagnostic}，首位为字母或数字，余下只允许字母、数字、下划线和连字符，且不能是设备保留名。"
        val nested = "   > $diagnostic"
        val log = failure(fixture, "> Task :build-logic:jar").replace(
            "> ${fixture.diagnostic}",
            "An exception occurred applying plugin request [id: 'loom.candidate-root']\n" +
                "> Failed to apply plugin class 'cn.allinmc.loom.buildlogic.candidate.CandidateRootPlugin'.\n$nested",
        )
        assertEquals(diagnostic, CandidateGuardLog(1, log).requireGuard(fixture.case, fixture.diagnostic), "应返回真实嵌套原因原文")
        assertRejected(fixture, log.replace(nested, "   $diagnostic"))
        assertRejected(fixture, log.replace(nested, "$nested\n> $diagnostic"))
        assertRejected(fixture, log.replace("$nested\n", "").replace("* Try:\n", "* Try:\n$nested\n"))
    }

    @Test
    @DisplayName("缓存缺失、严格依赖校验或任务图错误不得冒充守卫失败")
    fun rejectsInfrastructureFailures() {
        val fixture = fixture(CandidateGuardCase.DUPLICATE_ID)
        val log = failure(fixture, "> Task :claimMavenCandidateWorkspace FAILED")
        CandidateGuardLog(1, log).requireGuard(fixture.case, fixture.diagnostic)
        for (infrastructureError in listOf(
            "No cached version available for offline mode",
            "Dependency verification failed for configuration ':classpath'",
            "Error while reading task graph",
            "Configuration cache entry discarded with 1 problem.",
        )) {
            assertRejected(fixture, "$log\n$infrastructureError")
        }
        assertRejected(fixture, log.replace("Isolated Projects is an incubating feature.\n", ""))
    }

    @Test
    @DisplayName("重复 ID 只能由候选认领任务失败，不允许启动其它生产任务")
    fun duplicateIdRequiresOnlyFailedClaim() {
        val fixture = fixture(CandidateGuardCase.DUPLICATE_ID)
        val log = failure(fixture, "> Task :claimMavenCandidateWorkspace FAILED")
        assertRejected(fixture, log.replace("* What went wrong:", "> Task :startMavenCandidateBuild\n* What went wrong:"))
        assertRejected(fixture, log.replace("Execution failed for task ':claimMavenCandidateWorkspace'", "项目配置失败"))
    }

    @Test
    @DisplayName("排除严格校验必须实际认领，且只能由指定仓发布任务拒绝")
    fun missingValidationRequiresExactPublicationFailure() {
        val fixture = fixture(CandidateGuardCase.SKIP_VALIDATION)
        val log = failure(fixture, "> Task :claimMavenCandidateWorkspace\n> Task ${fixture.case.failedTask} FAILED")
        CandidateGuardLog(1, log).requireGuard(fixture.case, fixture.diagnostic)
        assertRejected(fixture, log.replace(":claimMavenCandidateWorkspace\n", ":claimMavenCandidateWorkspace UP-TO-DATE\n"))
        assertRejected(fixture, log.replace("* What went wrong:", "> Task :gradle-plugin:validatePlugins SKIPPED\n* What went wrong:"))
        assertRejected(fixture, log.replace("* What went wrong:", "> Task :engine:publishMavenJavaPublicationToCandidateRepository\n* What went wrong:"))
    }

    @Test
    @DisplayName("重复 ID 的构建哨兵或仓库哨兵变化均应失败并留下前后快照")
    fun duplicateIdDetectsChangedSentinels() {
        val unchanged = fixture(CandidateGuardCase.DUPLICATE_ID)
        unchanged.verifySideEffects()
        for (relative in listOf("builds/api-model/libs/guard-sentinel", "repository/guard-sentinel")) {
            val changed = fixture(CandidateGuardCase.DUPLICATE_ID)
            Files.writeString(changed.observedWorkspace.resolve(relative), "发生变动\n")
            assertThrows(GradleException::class.java, { changed.verifySideEffects() }, "重复 ID 必须保持原有工作区不变")
            assertTrue(Files.isRegularFile(changed.evidence.resolve("before.json")), "必须保留前快照")
            assertTrue(Files.isRegularFile(changed.evidence.resolve("after.json")), "即使拒绝也必须保留后快照")
        }
    }

    @Test
    @DisplayName("非法 ID 不得写到上级目录，排除严格校验不能留下仓库或完成标记")
    fun checksAbsenceWithoutFollowingLinks() {
        val invalid = fixture(CandidateGuardCase.INVALID_ID)
        assertEquals(invalid.project.resolve(".tmp/escaped"), invalid.observedWorkspace, "逃逸对照必须留在专用源码副本内")
        Files.createDirectory(invalid.observedWorkspace)
        assertThrows(GradleException::class.java, { invalid.verifySideEffects() }, "必须检查上级对照路径未被写入")
        for (relative in listOf("repository", "COMPLETED")) {
            val skipped = fixture(CandidateGuardCase.SKIP_VALIDATION)
            Files.createDirectory(skipped.observedWorkspace)
            Files.createSymbolicLink(skipped.observedWorkspace.resolve(relative), Path.of("missing"))
            assertThrows(GradleException::class.java, { skipped.verifySideEffects() }, "即使是断链也不能留下仓库或完成标记")
        }
    }

    @Test
    @DisplayName("符号链接父目录和 Maven Local 都指向独占目录，并可发现意外写入")
    fun detectsWritesToPrivateNegativeControls() {
        val link = fixture(CandidateGuardCase.SYMLINK_PARENT)
        assertTrue(Files.isSymbolicLink(link.candidates), "负例须实际构造符号链接父目录")
        assertFalse(Files.exists(link.observedWorkspace), "链接目的地的负对照应初始不存在")
        Files.createDirectory(link.observedWorkspace)
        assertThrows(GradleException::class.java, { link.verifySideEffects() }, "不能在符号链接目标中创建候选")

        val local = fixture(CandidateGuardCase.MAVEN_LOCAL)
        assertEquals(local.userHome.resolve(".m2/repository"), local.mavenLocal, "显式 Maven Local 和默认位置都必须在私有 HOME 内")
        val log = failure(local, "> Task :claimMavenCandidateWorkspace\n> Task ${local.case.failedTask} FAILED")
        CandidateGuardLog(1, log).requireGuard(local.case, local.diagnostic)
        Files.writeString(local.mavenLocal.resolve("accidental-publish"), "禁止写入\n")
        assertThrows(GradleException::class.java, { local.verifySideEffects() }, "Maven Local 的任何变更都必须拒绝")
    }

    private fun fixture(case: CandidateGuardCase): CandidateGuardFixture {
        val evidence = Files.createTempDirectory(temp, case.slug)
        val project = Files.createDirectory(evidence.resolve("project"))
        return CandidateGuardFixture(case, evidence, project)
    }

    private fun failure(fixture: CandidateGuardFixture, tasks: String): String = buildString {
        appendLine("Isolated Projects is an incubating feature.")
        appendLine(tasks)
        appendLine("FAILURE: Build failed with an exception.")
        appendLine("* What went wrong:")
        fixture.case.failedTask?.let { task ->
            val owner = if (task == ":claimMavenCandidateWorkspace") "registered in build file 'build.gradle.kts'"
                else "registered by plugin 'org.gradle.maven-publish'"
            appendLine("Execution failed for task '$task' ($owner).")
        }
        appendLine("> ${fixture.diagnostic}")
        appendLine("* Try:")
        appendLine("BUILD FAILED in 1s")
        appendLine("Configuration cache entry stored.")
    }

    private fun assertRejected(fixture: CandidateGuardFixture, log: String, exitCode: Int = 1) {
        assertThrows(GradleException::class.java, {
            CandidateGuardLog(exitCode, log).requireGuard(fixture.case, fixture.diagnostic)
        }, "未实际命中完整守卫判据的 Gradle 失败不能视为通过")
    }
}
