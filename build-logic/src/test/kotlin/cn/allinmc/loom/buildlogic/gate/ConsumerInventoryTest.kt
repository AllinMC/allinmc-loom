package cn.allinmc.loom.buildlogic.gate

import cn.allinmc.loom.buildlogic.gate.consumer.ConsumerInventory
import cn.allinmc.loom.buildlogic.gate.consumer.ConsumerInventoryCi
import cn.allinmc.loom.buildlogic.gate.consumer.ConsumerInventoryResponse
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ConsumerInventoryTest {
    @TempDir
    lateinit var work: Path

    @Test
    @DisplayName("根校验表必须逐件提供固定清单中的 SHA-256")
    fun usesOriginalInventoryAndRootArtifactSha256Only() {
        val rootXml = Path.of("..", "gradle", "verification-metadata.xml").toAbsolutePath().normalize()
        val loaded = ConsumerInventory.load(rootXml)
        assertEquals(paths, loaded.keys, "加载结果必须精确覆盖固定清单")
        assertEquals(13, loaded.keys.map { it.substringBeforeLast('/') }.distinct().size)
        assertEquals(
            setOf("23d3ba84095d489a595240f89045085ea5066fb6fc1dc091258d577df9d74abc"),
            loaded.getValue("com/ethlo/time/itu/1.10.3/itu-1.10.3.jar"),
        )
    }

    @Test
    @DisplayName("只接受直接声明且与实际字节匹配的 SHA-256")
    fun preservesExplicitAlternateHashesButRejectsBroaderTrust() {
        val lock = writeLock()
        val replacement = "0".repeat(64)
        val original = Files.readString(lock)
        val direct = "<sha256 value=\"${digest(payload(paths.first()))}\"/>"
        Files.writeString(lock, original.replace(direct, "<sha256 value=\"$replacement\"/>$direct"))
        assertEquals(setOf(replacement, digest(payload(paths.first()))), ConsumerInventory.load(lock)[paths.first()])
        assertEquals(digest(payload(paths.first())), ConsumerInventory.snapshotSource(lock, writeMirror())[paths.first()]?.sha256)

        val rejected = listOf(
            original.replace(direct, "<sha512 value=\"$replacement\"/>"),
            original.replace(direct, "<other>$direct</other>"),
            original.replace(direct, "<sha256 value=\"${"A".repeat(64)}\"/>"),
            original.replace(direct, "<sha256 xmlns=\"urn:other\" value=\"$replacement\"/>"),
            original.replace("<components>", "<configuration><trusted-artifacts><trust group=\".*\" regex=\"true\"/></trusted-artifacts></configuration><components>")
                .replace(direct, ""),
            original.replace("</components>", "</components><components/>"),
            original.replace("<verification-metadata", "<unrelated").replace("</verification-metadata>", "</unrelated>"),
        )
        for (xml in rejected) {
            Files.writeString(lock, xml)
            assertThrows(IllegalArgumentException::class.java, { ConsumerInventory.load(lock) }, "不得接受宽泛或错层信任")
        }
    }

    @Test
    @DisplayName("拒绝 DOCTYPE 和外部包含，不读取外部引用")
    fun rejectsDoctypeAndInertXIncludeWithoutReadingExternalReference() {
        val lock = writeLock()
        val original = Files.readString(lock)
        val reference = work.resolve("must-not-be-opened.xml").toUri()
        val documents = listOf(
            "<!DOCTYPE verification-metadata SYSTEM \"$reference\">$original",
            "<!DOCTYPE verification-metadata [<!ENTITY external SYSTEM \"$reference\">] >" +
                original.replace("<components>", "<components>&external;"),
            original.replace("<components>", "<components><xi:include xmlns:xi=\"http://www.w3.org/2001/XInclude\" href=\"$reference\"/>"),
        )
        for (document in documents) {
            Files.writeString(lock, document)
            assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.load(lock) }
        }
    }

    @Test
    @DisplayName("整仓校验成功才创建目标，已存在的仓库保持不变")
    fun stagesOnlyAfterFullVerificationWithoutOverwriting() {
        val lock = writeLock()
        val source = writeMirror()
        val target = work.resolve("staged")
        val last = source.resolve(paths.last())
        Files.write(last, byteArrayOf(1))
        assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.prepare(lock, source, target) }
        assertFalse(Files.exists(target, NOFOLLOW_LINKS), "最后一件校验失败也不能创建目标")
        Files.write(last, payload(paths.last()))

        val expected = paths.associateWith { FileDigest(payload(it).size.toLong(), digest(payload(it))) }
        val staged = ConsumerInventory.prepare(lock, source, target)
        assertEquals(expected, staged)
        assertEquals(expected, ConsumerInventory.snapshotSource(lock, source))
        assertEquals(expected, ConsumerInventory.snapshotSource(lock, target))
        for (relative in paths) {
            assertArrayEquals(payload(relative), Files.readAllBytes(target.resolve(relative)))
        }
        assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.prepare(lock, source, target) }
        assertEquals(expected, ConsumerInventory.snapshotSource(lock, target), "既有仓不得覆盖")
    }

    @Test
    @DisplayName("离线镜像拒绝缺件、多余条目、链接和非直达路径")
    fun rejectsExtrasMissingLinksAndIndirectPaths() {
        val lock = writeLock()
        val source = writeMirror()
        val target = work.resolve("staged")
        val relative = paths.first()
        val file = source.resolve(relative)
        val extra = Files.createDirectory(source.resolve("extra"))
        fun rejects() {
            assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.prepare(lock, source, target) }
            assertFalse(Files.exists(target, NOFOLLOW_LINKS))
        }
        rejects()
        Files.delete(extra)
        Files.delete(file)
        rejects()
        val ordinary = Files.write(work.resolve("ordinary"), payload(relative))
        Files.createSymbolicLink(file, ordinary)
        rejects()
        Files.delete(file)
        Files.createLink(file, ordinary)
        rejects()
        Files.delete(file)
        Files.createDirectory(file)
        rejects()
        Files.delete(file)
        Files.write(file, payload(relative))

        val alias = Files.createSymbolicLink(work.resolve("indirect"), source)
        assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.prepare(lock, alias, target) }
        assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.prepare(lock, source.resolve("../mirror"), target) }
        assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.prepare(lock, source, source.resolve("out")) }
        Files.createSymbolicLink(target, work.resolve("nonexistent"))
        assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.prepare(lock, source, target) }
        assertTrue(Files.isSymbolicLink(target), "目标是悬空链接也不能接管")
    }

    @Test
    @DisplayName("单件与累计长度超限时不生成仓库")
    fun enforcesSingleAndTotalByteLimitsBeforePublishing() {
        val lock = writeLock()
        val source = writeMirror()
        val target = work.resolve("staged")
        val max = 16L * 1024 * 1024
        fun resize(relative: String, size: Long) {
            Files.newByteChannel(source.resolve(relative), WRITE).use {
                it.position(size - 1)
                it.write(ByteBuffer.wrap(byteArrayOf(0)))
            }
        }
        resize(paths.first(), max + 1)
        assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.prepare(lock, source, target) }
        Files.write(source.resolve(paths.first()), byteArrayOf())
        assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.prepare(lock, source, target) }
        for (relative in paths.take(5)) resize(relative, max)
        val failure = assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.prepare(lock, source, target) }
        assertTrue(failure.message.orEmpty().contains("累计"), "整树预算必须在哈希与写入前拒绝过量输入")
        assertFalse(Files.exists(target, NOFOLLOW_LINKS))
    }

    @Test
    @DisplayName("并发预备同一新目录只有一个调用能成功")
    fun concurrentStagesCannotClaimTheSameNewDirectory() {
        val lock = writeLock()
        val source = writeMirror()
        val target = work.resolve("staged")
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = List(2) { pool.submit<Boolean> { runCatching { ConsumerInventory.prepare(lock, source, target) }.isSuccess } }
            assertEquals(1, results.count { it.get(10, TimeUnit.SECONDS) })
            assertEquals(paths, ConsumerInventory.snapshotSource(lock, target).keys)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    @DisplayName("消费校验表只写入已核验制品的精确 SHA-256，且不覆盖既有文件")
    fun writesOnlyExactVerifiedArtifactDigestsAndCreatesExclusively() {
        val target = work.resolve("consumer.xml")
        val external = paths.associateWith { FileDigest(payload(it).size.toLong(), digest(payload(it))) }
        val implementation = listOf("allinmc-loom", "engine", "api-model").flatMap { artifact ->
            listOf(".pom", ".module", ".jar", "-sources.jar").map { "cn/allinmc/$artifact/0.1/$artifact-0.1$it" }
        }
        val marker = "cn/allinmc/loom/cn.allinmc.loom.gradle.plugin/0.1/cn.allinmc.loom.gradle.plugin-0.1.pom"
        val candidate = (implementation + marker).associateWith { FileDigest(17, digest(payload(it))) }
        assertThrows(IllegalArgumentException::class.java) {
            ConsumerInventory.writeConsumerVerification(target, candidate, external - paths.first())
        }
        assertFalse(Files.exists(target, NOFOLLOW_LINKS))
        ConsumerInventory.writeConsumerVerification(target, candidate, external)
        val bytes = Files.readAllBytes(target)
        assertEquals(34, Regex("<sha256 value=").findAll(String(bytes, Charsets.UTF_8)).count())
        assertTrue(String(bytes, Charsets.UTF_8).contains("<verify-metadata>true</verify-metadata>"))
        assertTrue(String(bytes, Charsets.UTF_8).contains("<verify-signatures>false</verify-signatures>"))
        assertTrue(String(bytes, Charsets.UTF_8).contains(candidate.getValue(marker).sha256))
        assertEquals(external.mapValues { setOf(it.value.sha256) }, ConsumerInventory.load(target))
        assertThrows(IllegalArgumentException::class.java) { ConsumerInventory.writeConsumerVerification(target, candidate, external) }
        assertArrayEquals(bytes, Files.readAllBytes(target))
    }

    @Test
    fun `消费版本保留首位字母或数字且 Maven 路径拒绝空段和错位`() {
        val target = work.resolve("consumer.xml")
        val external = paths.associateWith { FileDigest(payload(it).size.toLong(), digest(payload(it))) }
        fun candidate(version: String): Map<String, FileDigest> {
            val files = listOf("allinmc-loom", "engine", "api-model").flatMap { artifact ->
                listOf(".pom", ".module", ".jar", "-sources.jar").map { "cn/allinmc/$artifact/$version/$artifact-$version$it" }
            } + "cn/allinmc/loom/cn.allinmc.loom.gradle.plugin/$version/cn.allinmc.loom.gradle.plugin-$version.pom"
            return files.associateWith { FileDigest(17, digest(payload(it))) }
        }
        for (invalid in listOf("", "_1", ".1", "-1", "v/1", "v\\1", "é1", "v".repeat(129))) {
            assertThrows(IllegalArgumentException::class.java, { ConsumerInventory.writeConsumerVerification(target, candidate(invalid), external) }, invalid)
        }
        val accepted = candidate("v" + "_".repeat(127))
        val path = accepted.keys.first()
        for (invalid in listOf("/$path", "$path/", path.replace("cn/", "cn//"), path.replace("cn/", "cn/./"), "other/$path")) {
            val changed = accepted - path + (invalid to accepted.getValue(path))
            assertThrows(IllegalArgumentException::class.java, { ConsumerInventory.writeConsumerVerification(target, changed, external) }, invalid)
        }
        assertFalse(Files.exists(target, NOFOLLOW_LINKS))
        ConsumerInventory.writeConsumerVerification(target, accepted, external)
        assertEquals(external.keys, ConsumerInventory.load(target).keys)
    }

    @Test
    @DisplayName("只有默认分支的可信手动事件与实际 HEAD 一致才允许请求")
    fun onlyEventDefaultBranchAndActualMatchingHeadMayReachMockTransport() {
        val lock = writeLock()
        val target = work.resolve("staged")
        val environment = environment()
        var probes = 0
        var requests = 0
        val mock: (URI) -> ConsumerInventoryResponse = {
            requests++
            reply(it)
        }
        fun attempt(env: Map<String, String>, offline: Boolean = false, head: String = sha) {
            assertThrows(IllegalArgumentException::class.java) {
                ConsumerInventory.prepareFromTrustedCi(lock, target, work, env, offline, { probes++; head }, mock)
            }
            assertFalse(Files.exists(target, NOFOLLOW_LINKS))
            assertEquals(0, requests, "不可信输入不得触发请求")
        }
        attempt(environment, offline = true)
        for ((name, value) in listOf(
            "GITHUB_ACTIONS" to "false", "GITHUB_EVENT_NAME" to "push", "GITHUB_REF_TYPE" to "tag",
            "GITHUB_REF" to "refs/heads/other", "GITHUB_WORKFLOW_REF" to "org/demo/.github/workflows/evil.yml@refs/heads/main",
            "GITHUB_REPOSITORY" to "other/demo", "GITHUB_SHA" to "invalid", "GITHUB_WORKSPACE" to work.resolve("other").toString(),
        )) attempt(environment + (name to value))
        assertEquals(0, probes, "事件授权失败不能调用 Git")
        attempt(environment, head = "b".repeat(40))
        assertEquals(1, probes, "真实 HEAD 与事件不一致时拒绝")
        val event = Path.of(environment.getValue("GITHUB_EVENT_PATH"))
        val valid = Files.readString(event)
        Files.writeString(event, """{"repository":{"default_branch":"main","default_branch":"main","full_name":"org/demo"}}""")
        attempt(environment)
        Files.writeString(event, "$valid {}")
        attempt(environment)
        Files.writeString(event, valid.replace("\"inputs\":null", "\"inputs\":NaN"))
        attempt(environment)
        Files.writeString(event, valid.replace("\"inputs\":null", "\"inputs\":{\"nested\":[false,{-1:0}]}"))
        attempt(environment)
        Files.writeString(event, valid)
        val link = Files.createSymbolicLink(work.resolve("linked.json"), event)
        attempt(environment + ("GITHUB_EVENT_PATH" to link.toString()))
        assertEquals(1, probes, "非法或经链接访问的事件应在调用 Git 前拒绝")
    }

    @Test
    @DisplayName("Git 只读探针不继承 CI 凭据及仓库定位变量")
    fun gitProbeDoesNotInheritCiCredentialsOrRepositoryOverrides() {
        val git = ConsumerInventoryCi.gitHeadProcess(work)
        assertEquals(listOf("/usr/bin/git", "rev-parse", "--verify", "--quiet", "HEAD^{commit}"), git.command())
        assertEquals(work.toFile(), git.directory())
        assertEquals(
            setOf(
                "PATH", "LC_ALL", "GIT_OPTIONAL_LOCKS", "GIT_TERMINAL_PROMPT", "GIT_CONFIG_NOSYSTEM", "GIT_CONFIG_GLOBAL",
                "GIT_NO_LAZY_FETCH", "GIT_NO_REPLACE_OBJECTS",
            ),
            git.environment().keys,
            "只审计子进程参数，不执行 Git，也不继承父环境",
        )
    }

    @Test
    @DisplayName("模拟请求只访问固定 Maven 路径并拒绝重定向、异常响应和超时")
    fun mocksOnlyFixedMavenCentralPathsAndChecksHeadersAndBody() {
        val lock = writeLock()
        val target = work.resolve("staged")
        val environment = environment()
        val redirected = URI.create("https://repo.maven.apache.org/other")
        val badReplies: List<(URI) -> ConsumerInventoryResponse> = listOf(
            { reply(it, status = 302) },
            { reply(it, actualUri = redirected) },
            { reply(it, actualUri = URI.create("https://repo.maven.apache.org.invalid/maven2/${paths.first()}")) },
            { reply(it, headers = mapOf("content-encoding" to listOf("gzip"))) },
            { reply(it, headers = mapOf("Content-Length" to listOf("1", "1"))) },
            { reply(it, headers = mapOf("Content-Length" to listOf("1"))) },
            { reply(it, headers = mapOf("Content-Length" to listOf("16777217"))) },
            { reply(it, body = { ByteArrayInputStream(byteArrayOf(0)) }) },
            { throw SocketTimeoutException("模拟读取超时") },
        )
        for (mock in badReplies) {
            assertThrows(IllegalArgumentException::class.java) {
                ConsumerInventory.prepareFromTrustedCi(lock, target, work, environment, false, { sha }, mock)
            }
            assertFalse(Files.exists(target, NOFOLLOW_LINKS))
        }
        val seen = mutableListOf<String>()
        val records = ConsumerInventory.prepareFromTrustedCi(lock, target, work, environment, false, { sha }) {
            seen += it.toString()
            reply(it)
        }
        assertEquals(paths.sorted().map { "https://repo.maven.apache.org/maven2/$it" }, seen)
        assertEquals(paths, records.keys)
        assertEquals(records, ConsumerInventory.snapshotSource(lock, target))
    }

    private fun writeLock(): Path {
        val xml = buildString {
            append("<verification-metadata xmlns=\"https://schema.gradle.org/dependency-verification\"><components>")
            for ((coordinate, files) in paths.groupBy { it.substringBeforeLast('/') }) {
                val parts = coordinate.split('/')
                val group = parts.dropLast(2).joinToString(".")
                append("<component group=\"$group\" name=\"${parts[parts.lastIndex - 1]}\" version=\"${parts.last()}\">")
                for (relative in files) {
                    append("<artifact name=\"${relative.substringAfterLast('/')}\"><sha256 value=\"${digest(payload(relative))}\"/></artifact>")
                }
                append("</component>")
            }
            append("</components></verification-metadata>")
        }
        return Files.writeString(work.resolve("root.xml"), xml)
    }

    private fun writeMirror(): Path = Files.createDirectory(work.resolve("mirror")).also { root ->
        for (relative in paths) {
            val file = root.resolve(relative)
            Files.createDirectories(file.parent)
            Files.write(file, payload(relative))
        }
    }

    private fun environment(): Map<String, String> = mapOf(
        "GITHUB_ACTIONS" to "true",
        "GITHUB_EVENT_NAME" to "workflow_dispatch",
        "GITHUB_REF_TYPE" to "branch",
        "GITHUB_REF" to "refs/heads/main",
        "GITHUB_REPOSITORY" to "org/demo",
        "GITHUB_WORKFLOW_REF" to "org/demo/.github/workflows/candidate.yml@refs/heads/main",
        "GITHUB_SHA" to sha,
        "GITHUB_WORKSPACE" to work.toString(),
        "GITHUB_EVENT_PATH" to Files.writeString(
            work.resolve("event.json"), """{"repository":{"default_branch":"main","full_name":"org/demo"},"inputs":null}""",
        ).toString(),
    )

    private fun reply(
        requested: URI,
        actualUri: URI = requested,
        status: Int = 200,
        headers: Map<String, List<String>> = emptyMap(),
        body: () -> InputStream = { ByteArrayInputStream(payload(requested.path.removePrefix("/maven2/"))) },
    ) = ConsumerInventoryResponse(status, actualUri, headers, body)

    private fun payload(relative: String): ByteArray = "离线夹具/$relative\n".toByteArray(Charsets.UTF_8)

    private fun digest(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    companion object {
        private val sha = "a".repeat(40)
        private val paths = ConsumerInventoryTest::class.java.getResourceAsStream("maven-consumer-dependencies.txt")!!
            .bufferedReader().useLines { lines -> lines.filter { it.isNotBlank() && !it.startsWith('#') }.toSortedSet() }
    }
}
