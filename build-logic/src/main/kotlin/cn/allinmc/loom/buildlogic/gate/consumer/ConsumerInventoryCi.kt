package cn.allinmc.loom.buildlogic.gate.consumer

import cn.allinmc.loom.buildlogic.gate.CandidateFiles
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Authenticator
import java.net.CookieHandler
import java.net.Proxy
import java.net.URI
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext

/** 只针对明确的手动候选工作流开放固定的 HTTPS 来源。 */
internal object ConsumerInventoryCi {
    private const val BASE = "https://repo.maven.apache.org/maven2/"
    private const val REQUEST_TIMEOUT_MILLIS = 30_000
    private const val EVENT_MAX_BYTES = 2 * 1024 * 1024L
    private val gitSha = Regex("[0-9a-f]{40}")
    private val repositoryName = Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")
    private val branchName = Regex("[A-Za-z0-9_][A-Za-z0-9._/-]{0,254}")
    private val unsignedDecimal = Regex("[0-9]+")
    val environmentNames: Set<String> = setOf(
        "GITHUB_ACTIONS", "GITHUB_EVENT_NAME", "GITHUB_REF_TYPE", "GITHUB_EVENT_PATH", "GITHUB_REPOSITORY",
        "GITHUB_REF", "GITHUB_WORKFLOW_REF", "GITHUB_WORKSPACE", "GITHUB_SHA",
    )

    fun requireTrusted(checkout: Path, environment: Map<String, String>, readHead: (Path) -> String) {
        require(environment["GITHUB_ACTIONS"] == "true" && environment["GITHUB_EVENT_NAME"] == "workflow_dispatch" &&
            environment["GITHUB_REF_TYPE"] == "branch"
        ) { "联网预备仅允许可信默认分支的手动候选工作流" }
        val expectedSha = environment["GITHUB_SHA"].orEmpty()
        require(gitSha.matches(expectedSha)) { "CI 检出提交标识不符" }
        require(checkout.isAbsolute && checkout == checkout.normalize() && environment["GITHUB_WORKSPACE"] == checkout.toString()) {
            "CI 工作区不是运行本任务的直达检出目录"
        }
        CandidateFiles.plainDirectory(checkout)
        val event = Path.of(environment["GITHUB_EVENT_PATH"].orEmpty())
        require(event.isAbsolute && event == event.normalize() && event.parent != null) { "CI 事件路径必须为直达绝对路径" }
        val bytes = CandidateFiles.read(event, EVENT_MAX_BYTES)
        require(Files.getAttribute(event, "unix:nlink", NOFOLLOW_LINKS) == 1) { "CI 事件必须是直达普通文件" }
        val (fullName, defaultBranch) = ConsumerInventoryEventJson.parse(bytes)
        val reference = "refs/heads/$defaultBranch"
        require(repositoryName.matches(fullName) && branchName.matches(defaultBranch) && fullName == environment["GITHUB_REPOSITORY"] &&
            reference == environment["GITHUB_REF"] && environment["GITHUB_WORKFLOW_REF"] == "$fullName/.github/workflows/candidate.yml@$reference"
        ) { "CI 来源不属于本仓可信默认分支的候选工作流" }
        require(readHead(checkout) == expectedSha) { "CI 检出提交与实际 Git HEAD 不一致" }
    }

    fun gitHead(checkout: Path): String {
        CandidateFiles.plainDirectory(checkout.resolve(".git"))
        val process = gitHeadProcess(checkout).start()
        try {
            require(process.waitFor(10, TimeUnit.SECONDS)) { "检查实际 Git HEAD 超时" }
            require(process.exitValue() == 0) { "不能确认实际 Git HEAD" }
            val output = process.inputStream.use { it.readNBytes(42) }.toString(Charsets.US_ASCII)
            val sha = output.removeSuffix("\n")
            require(output.length == 41 && gitSha.matches(sha)) { "实际 Git HEAD 的输出不符" }
            return sha
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("检查实际 Git HEAD 已中断", interrupted)
        } finally {
            if (process.isAlive) process.destroyForcibly()
            process.inputStream.close()
        }
    }

    // 托管候选仅运行在 Linux；使用系统 Git，禁止随工作区 PATH、仓库定位变量或凭据继承。
    fun gitHeadProcess(checkout: Path): ProcessBuilder = ProcessBuilder(
        "/usr/bin/git", "rev-parse", "--verify", "--quiet", "HEAD^{commit}",
    ).directory(checkout.toFile())
        .redirectInput(Path.of("/dev/null").toFile())
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .apply {
            environment().clear()
            environment().putAll(
                mapOf(
                    "PATH" to "/usr/bin:/bin", "LC_ALL" to "C", "GIT_OPTIONAL_LOCKS" to "0", "GIT_TERMINAL_PROMPT" to "0",
                    "GIT_CONFIG_NOSYSTEM" to "1", "GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_NO_LAZY_FETCH" to "1",
                    "GIT_NO_REPLACE_OBJECTS" to "1",
                ),
            )
        }

    fun download(relative: String, open: (URI) -> ConsumerInventoryResponse): ByteArray {
        val url = mavenCentralUrl(relative)
        val started = System.nanoTime()
        try {
            return open(url).use { response ->
                checkTime(started, relative)
                require(response.status == 200 && response.uri.toASCIIString() == url.toASCIIString()) {
                    "固定来源响应或实际 URL 不匹配：$relative"
                }
                val encodings = response.values("Content-Encoding")
                require(encodings.isEmpty() || encodings == listOf("identity")) { "固定来源返回未请求的内容编码：$relative" }
                val lengths = response.values("Content-Length")
                val declared = lengths.singleOrNull()?.takeIf(unsignedDecimal::matches)?.toIntOrNull()
                require(lengths.isEmpty() || declared != null && declared in 1..ConsumerInventory.MAX_FILE_BYTES) {
                    "固定来源返回无效或超限长度：$relative"
                }
                val limit = declared ?: ConsumerInventory.MAX_FILE_BYTES
                val data = response.body().use { readBounded(it, limit, started, relative) }
                require(data.isNotEmpty() && (declared == null || data.size == declared)) {
                    "固定来源字节数为空或与声明长度不符：$relative"
                }
                data
            }
        } catch (error: IOException) {
            throw IllegalArgumentException("固定来源读取失败：$relative（${error.javaClass.simpleName}）", error)
        }
    }

    private fun mavenCentralUrl(relative: String): URI {
        require(ConsumerInventory.isFixedPath(relative)) { "只允许请求固定 Maven 消费清单中的文件" }
        return URI.create(BASE + relative)
    }

    private fun readBounded(input: InputStream, limit: Int, started: Long, relative: String): ByteArray {
        val buffer = ByteArray(8192)
        val output = ByteArrayOutputStream(minOf(buffer.size, limit))
        while (true) {
            checkTime(started, relative)
            val count = input.read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
            checkTime(started, relative)
            if (count == -1) return output.toByteArray()
            require(count > 0 && count <= limit - output.size()) { "固定来源返回的字节超过上限或声明长度：$relative" }
            output.write(buffer, 0, count)
        }
    }

    private fun checkTime(started: Long, relative: String) {
        require(System.nanoTime() - started <= TimeUnit.MILLISECONDS.toNanos(REQUEST_TIMEOUT_MILLIS.toLong())) {
            "固定来源读取超时：$relative"
        }
    }

    fun request(uri: URI): ConsumerInventoryResponse {
        val relative = uri.rawPath.removePrefix("/maven2/")
        require(uri.toASCIIString() == mavenCentralUrl(relative).toASCIIString()) { "固定 Maven 来源或路径不符" }
        // JDK 的 URL 连接可继承进程级 CookieHandler；发现时拒绝，不让候选任务发送现存 Cookie。
        check(CookieHandler.getDefault() == null) { "联网预备拒绝进程级 CookieHandler" }
        val tls = SSLContext.getInstance("TLS").apply { init(emptyArray(), null, null) }
        val connection = uri.toURL().openConnection(Proxy.NO_PROXY) as HttpsURLConnection
        try {
            connection.apply {
                instanceFollowRedirects = false
                connectTimeout = REQUEST_TIMEOUT_MILLIS
                readTimeout = REQUEST_TIMEOUT_MILLIS
                useCaches = false
                allowUserInteraction = false
                requestMethod = "GET"
                sslSocketFactory = tls.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> false }
                setAuthenticator(object : Authenticator() {})
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", "AllinMC-Loom-Candidate-Prewarm/1")
            }
            val status = connection.responseCode
            val received: Map<String?, List<String>> = connection.headerFields
            val headers = received.mapNotNull { (name, values) -> name?.let { it to values } }.toMap()
            return ConsumerInventoryResponse(status, connection.url.toURI(), headers, connection::getInputStream, connection::disconnect)
        } catch (failure: Exception) {
            connection.disconnect()
            throw failure
        }
    }
}

internal class ConsumerInventoryResponse(
    val status: Int,
    val uri: URI,
    private val headers: Map<String, List<String>>,
    val body: () -> InputStream,
    private val release: () -> Unit = {},
) : AutoCloseable {
    fun values(header: String): List<String> = headers.entries.filter { it.key.equals(header, ignoreCase = true) }.flatMap { it.value }

    override fun close() = release()
}

/** 事件文件读取不依赖可执行脚本；严格验证 JSON，仅提取仓库身份与默认分支。 */
private class ConsumerInventoryEventJson(private val text: String) {
    private var offset = 0

    private fun fail(): Nothing = throw IllegalArgumentException("CI 事件不是结构正确、无重复字段的 JSON")

    private fun peek(): Char? = text.getOrNull(offset)

    private fun spaces() {
        while (true) {
            when (peek()) {
                ' ', '\t', '\r', '\n' -> offset++
                else -> return
            }
        }
    }

    private fun take(mark: Char): Boolean {
        spaces()
        if (peek() != mark) return false
        offset++
        return true
    }

    private fun expect(mark: Char) {
        if (!take(mark)) fail()
    }

    private fun value(depth: Int): Any {
        if (depth > 64) fail()
        spaces()
        return when (val next = peek()) {
            '{' -> {
                offset++
                val fields = mutableMapOf<String, Any>()
                if (!take('}')) {
                    do {
                        val key = string()
                        expect(':')
                        if (key in fields) fail()
                        fields[key] = value(depth + 1)
                    } while (take(','))
                    expect('}')
                }
                fields
            }
            '[' -> {
                offset++
                if (!take(']')) {
                    do value(depth + 1) while (take(','))
                    expect(']')
                }
                Unit
            }
            '"' -> string()
            't', 'f', 'n' -> {
                val literal = when (next) {
                    't' -> "true"
                    'f' -> "false"
                    else -> "null"
                }
                if (!text.startsWith(literal, offset)) fail()
                offset += literal.length
                Unit
            }
            '-', in '0'..'9' -> {
                val number = numberPattern.matchAt(text, offset) ?: fail()
                offset = number.range.last + 1
                Unit
            }
            else -> fail()
        }
    }

    private fun string(): String {
        expect('"')
        return buildString {
            while (offset < text.length) {
                val ch = text[offset++]
                when {
                    ch == '"' -> return@buildString
                    ch == '\\' -> append(escape())
                    ch < ' ' -> fail()
                    else -> append(ch)
                }
            }
            fail()
        }
    }

    private fun escape(): Char {
        return when (val ch = text.getOrNull(offset++) ?: fail()) {
            '"', '\\', '/' -> ch
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                var value = 0
                repeat(4) {
                    val digit = text.getOrNull(offset++) ?: fail()
                    if (digit !in '0'..'9' && digit !in 'A'..'F' && digit !in 'a'..'f') fail()
                    value = value * 16 + digit.digitToInt(16)
                }
                value.toChar()
            }
            else -> fail()
        }
    }

    companion object {
        private val numberPattern = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")

        fun parse(bytes: ByteArray): Pair<String, String> {
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            val json = ConsumerInventoryEventJson(text)
            val root = json.value(0) as? Map<*, *> ?: json.fail()
            json.spaces()
            if (json.offset != text.length) json.fail()
            val repository = root["repository"] as? Map<*, *> ?: json.fail()
            return (repository["full_name"] as? String ?: json.fail()) to (repository["default_branch"] as? String ?: json.fail())
        }
    }
}
