package cn.allinmc.loom.buildlogic.remote

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class MavenRemotePublishTest {
    @Test
    @DisplayName("正式版本路由到 maven-releases，快照版本路由到 maven-snapshots")
    fun routesByVersionSuffix() {
        val (releaseSnapshot, releaseUrl) = MavenRemotePublish.resolveRepository("0.1.0", null, null)
        assertFalse(releaseSnapshot, "正式版不得按快照路由")
        assertEquals("https://repo.wcpe.top/repository/maven-releases/", releaseUrl.toString())

        val (snapshotSnapshot, snapshotUrl) = MavenRemotePublish.resolveRepository("0.1.0-SNAPSHOT", null, null)
        assertTrue(snapshotSnapshot, "-SNAPSHOT 后缀必须按快照路由")
        assertEquals("https://repo.wcpe.top/repository/maven-snapshots/", snapshotUrl.toString())

        // 其它结尾（如 RC、时间戳预览）一律视为正式线
        val (rcSnapshot, rcUrl) = MavenRemotePublish.resolveRepository("0.1.0-rc.1", null, null)
        assertFalse(rcSnapshot)
        assertEquals("https://repo.wcpe.top/repository/maven-releases/", rcUrl.toString())
    }

    @Test
    @DisplayName("仓地址覆盖只影响对应渠道，不串线")
    fun honorsPerChannelUrlOverride() {
        val customRelease = "https://nexus.example.com/releases/"
        val customSnapshot = "https://nexus.example.com/snapshots/"

        val (_, releaseUrl) = MavenRemotePublish.resolveRepository("1.0.0", customRelease, customSnapshot)
        assertEquals(customRelease, releaseUrl.toString(), "正式版必须用 release 覆盖")

        val (_, snapshotUrl) = MavenRemotePublish.resolveRepository("1.0.0-SNAPSHOT", customRelease, customSnapshot)
        assertEquals(customSnapshot, snapshotUrl.toString(), "快照版必须用 snapshot 覆盖")

        // 只覆盖一个渠道时另一渠道仍走默认
        val (_, defaultSnapshot) = MavenRemotePublish.resolveRepository("1.0.0-SNAPSHOT", customRelease, null)
        assertEquals(MavenRemotePublish.DEFAULT_SNAPSHOT_URL, defaultSnapshot.toString())
    }

    @Test
    @DisplayName("拒绝非法、非 http/https、内嵌凭据或带查询串的仓地址")
    fun rejectsUnsafeRepositoryUrls() {
        for (bad in listOf(
            "not a uri",
            "ftp://repo.wcpe.top/repository/maven-releases/",
            "https://user:pw@repo.wcpe.top/repository/maven-releases/",
            "https://repo.wcpe.top/repository/maven-releases/?token=abc",
            "https://repo.wcpe.top/repository/maven-releases/#frag",
        )) {
            assertThrows(GradleException::class.java, {
                MavenRemotePublish.resolveRepository("0.1.0", bad, null)
            }, "不应接受危险仓地址：$bad")
        }
    }

    @Test
    @DisplayName("缺少凭据必须拒绝并给出可读诊断")
    fun rejectsMissingCredentials() {
        val failure = assertThrows(GradleException::class.java) {
            MavenRemotePublish.resolveRequest("0.1.0") { null }
        }
        assertTrue(failure.message!!.contains("wcpeUsername"), "诊断应引导使用者提供凭据属性")
    }

    @Test
    @DisplayName("用户名或密码任一为空都视为未授权")
    fun rejectsBlankCredentials() {
        for (props in listOf(
            mapOf(MavenRemotePublish.USERNAME_PROPERTY to "user"),
            mapOf(MavenRemotePublish.PASSWORD_PROPERTY to "pass"),
            mapOf(MavenRemotePublish.USERNAME_PROPERTY to "  ", MavenRemotePublish.PASSWORD_PROPERTY to "pass"),
            mapOf(MavenRemotePublish.USERNAME_PROPERTY to "user", MavenRemotePublish.PASSWORD_PROPERTY to ""),
        )) {
            val failure = assertThrows(GradleException::class.java) {
                MavenRemotePublish.resolveRequest("0.1.0") { props[it] }
            }
            assertTrue(failure.message!!.contains("wcpeUsername"), "诊断应点名缺失凭据属性")
        }
    }

    @Test
    @DisplayName("版本覆盖优先于 VERSION 文件基线，且拒绝空白版本")
    fun versionOverrideTakesPrecedence() {
        val props = mapOf(
            MavenRemotePublish.USERNAME_PROPERTY to "u",
            MavenRemotePublish.PASSWORD_PROPERTY to "p",
            MavenRemotePublish.VERSION_PROPERTY to "9.9.9-SNAPSHOT",
        )
        val request = MavenRemotePublish.resolveRequest("0.1.0") { props[it] }
        assertEquals("9.9.9-SNAPSHOT", request.version, "显式覆盖必须胜出")
        assertTrue(request.snapshot)

        val blankOverride = props + (MavenRemotePublish.VERSION_PROPERTY to "  ")
        val fallback = MavenRemotePublish.resolveRequest("0.1.0") { blankOverride[it] }
        assertEquals("0.1.0", fallback.version, "空白覆盖应回退到基线版本")
    }

    @Test
    @DisplayName("版本覆盖只在远程启用时生效，普通与候选构建一律忽略")
    fun versionOverrideIsGatedByEnablement() {
        val override = mapOf(MavenRemotePublish.VERSION_PROPERTY to "9.9.9-SNAPSHOT")

        // 普通构建：无启用标记，覆盖被忽略
        assertEquals("0.1.0", MavenRemotePublish.effectiveVersion("0.1.0") { override[it] })

        // 候选构建：候选激活但远程未启用，覆盖同样被忽略（保护候选门禁版本核验）
        val candidate = override + ("loomMavenCandidateId" to "abc123")
        assertEquals("0.1.0", MavenRemotePublish.effectiveVersion("0.1.0") { candidate[it] })

        // 远程启用：覆盖生效
        val enabled = override + (MavenRemotePublish.ENABLE_PROPERTY to "true")
        assertEquals("9.9.9-SNAPSHOT", MavenRemotePublish.effectiveVersion("0.1.0") { enabled[it] })
    }

    @Test
    @DisplayName("候选与远程同传在版本解析期即 fail-fast")
    fun candidateAndRemoteConflictFailsFast() {
        val conflict = mapOf(
            MavenRemotePublish.ENABLE_PROPERTY to "true",
            "loomMavenCandidateId" to "abc123",
        )
        val failure = assertThrows(GradleException::class.java) {
            MavenRemotePublish.effectiveVersion("0.1.0") { conflict[it] }
        }
        assertTrue(failure.message!!.contains("互斥") || failure.message!!.contains("不得"), "诊断应说明二者互斥")
    }

    @Test
    @DisplayName("isEnabled 只认精确的 true，候选判定独立")
    fun enablementRequiresExactTrue() {
        assertFalse(MavenRemotePublish.isEnabled { null })
        assertFalse(MavenRemotePublish.isEnabled { if (it == MavenRemotePublish.ENABLE_PROPERTY) "false" else null })
        assertFalse(MavenRemotePublish.isEnabled { if (it == MavenRemotePublish.ENABLE_PROPERTY) "yes" else null })
        assertTrue(MavenRemotePublish.isEnabled { if (it == MavenRemotePublish.ENABLE_PROPERTY) "true" else null })

        assertFalse(MavenRemotePublish.isCandidateActive { null })
        assertTrue(MavenRemotePublish.isCandidateActive { if (it == "loomMavenCandidateId") "x" else null })
    }

    @Test
    @DisplayName("完整请求解析后持有最终仓地址、凭据和快照标记")
    fun resolvesCompleteRequest() {
        val props = mapOf(
            MavenRemotePublish.USERNAME_PROPERTY to "deployer",
            MavenRemotePublish.PASSWORD_PROPERTY to "secret",
        )
        val release = MavenRemotePublish.resolveRequest("0.1.0") { props[it] }
        assertEquals("0.1.0", release.version)
        assertFalse(release.snapshot)
        assertEquals("deployer", release.username)
        assertEquals("secret", release.password)
        assertEquals(MavenRemotePublish.DEFAULT_RELEASE_URL, release.url.toString())

        val snapshot = MavenRemotePublish.resolveRequest("0.2.0-SNAPSHOT") { props[it] }
        assertTrue(snapshot.snapshot)
        assertEquals(MavenRemotePublish.DEFAULT_SNAPSHOT_URL, snapshot.url.toString())
    }
}
