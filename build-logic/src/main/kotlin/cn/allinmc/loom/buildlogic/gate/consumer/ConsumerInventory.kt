package cn.allinmc.loom.buildlogic.gate.consumer

import cn.allinmc.loom.buildlogic.gate.CandidateFiles
import cn.allinmc.loom.buildlogic.gate.FileDigest
import cn.allinmc.loom.buildlogic.isAsciiAlphanumeric
import cn.allinmc.loom.buildlogic.isMavenVersionChar
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import org.w3c.dom.Element
import org.w3c.dom.Node

/** 候选安装仅信任打包的普通消费者清单及根校验表中的精确条目。 */
internal object ConsumerInventory {
    internal const val MAX_FILE_BYTES = 16 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
    private const val NS = "https://schema.gradle.org/dependency-verification"
    private const val XINCLUDE_NS = "http://www.w3.org/2001/XInclude"
    private const val MANIFEST_SHA256 = "16b5d771b6fd78231dc3c13568e7cee3c4300c8969ba34ffe3c5c429bc748341"
    private const val GROUP = "cn.allinmc"
    private const val PLUGIN_ID = "cn.allinmc.loom"
    private const val MARKER = "$PLUGIN_ID.gradle.plugin"
    private val sha256 = Regex("[0-9a-f]{64}")
    private val implementationNames = setOf("allinmc-loom", "engine", "api-model")
    private val externalSuffixes = setOf(".pom", ".jar", ".module")
    private val candidateSuffixes = externalSuffixes + "-sources.jar"

    private data class Coordinate(val group: String, val name: String, val version: String)

    private data class Artifact(val coordinate: Coordinate, val filename: String) {
        fun matches(suffixes: Set<String>): Boolean = suffixes.any { filename == "${coordinate.name}-${coordinate.version}$it" }
    }

    private data class Verified(val digest: FileDigest, val bytes: ByteArray? = null)

    /** 根表只声明摘要，不从 XML 伪造文件长度，也不解释宽泛的信任规则。 */
    fun load(verificationXml: Path): Map<String, Set<String>> {
        val inventory = fixedInventory()
        val root = CandidateFiles.xml(CandidateFiles.read(verificationXml, CandidateFiles.MAX_STRUCTURED_BYTES))
        require(root.namespaceURI == NS && root.localName == "verification-metadata") { "根依赖校验表格式不符" }
        require(root.getElementsByTagNameNS(XINCLUDE_NS, "*").length == 0) { "根依赖校验表不允许外部引用" }
        val components = root.children("components").singleOrNull()
        requireNotNull(components) { "根依赖校验表必须有唯一直接 components 节点" }
        val coordinates = inventory.entries.groupBy { it.value.coordinate }
        val seenComponents = mutableSetOf<Coordinate>()
        val locked = sortedMapOf<String, Set<String>>()
        for (component in components.children("component")) {
            val coordinate = Coordinate(component.getAttribute("group"), component.getAttribute("name"), component.getAttribute("version"))
            val artifacts = coordinates[coordinate]?.associateBy { it.value.filename } ?: continue
            require(seenComponents.add(coordinate)) { "根校验表重复声明固定坐标：$coordinate" }
            for (artifact in component.children("artifact")) {
                val (relative) = artifacts[artifact.getAttribute("name")] ?: continue
                val digests = artifact.children("sha256").map { it.getAttribute("value") }
                require(digests.isNotEmpty() && digests.all(sha256::matches) && digests.toSet().size == digests.size) {
                    "根校验表缺少明确的外部 SHA-256 或存在重复、非法摘要：$relative"
                }
                require(locked.put(relative, digests.toSet()) == null) { "根校验表重复声明固定文件：$relative" }
            }
        }
        val missing = inventory.keys - locked.keys
        require(missing.isEmpty()) { "根校验表缺少明确的外部 SHA-256：${missing.joinToString()}" }
        return locked
    }

    /** 只读检查整个镜像；由调用方另行绑定身份与冻结后的快照。 */
    fun snapshotSource(verificationXml: Path, source: Path): Map<String, FileDigest> =
        readMirror(source, load(verificationXml), retainBytes = false).mapValues { it.value.digest }

    /** 离线导入不使用下载分支；核验全部源文件后才建仓。 */
    fun prepare(verificationXml: Path, source: Path, destination: Path): Map<String, FileDigest> {
        ConsumerInventoryFiles.checkNew(destination)
        ConsumerInventoryFiles.requireAbsolute(source)
        require(!source.startsWith(destination) && !destination.startsWith(source)) { "输入镜像和输出目录不得互相包含" }
        val inventory = load(verificationXml)
        return materialize(destination, inventory, readMirror(source, inventory, retainBytes = true))
    }

    internal fun prepareFromTrustedCi(
        verificationXml: Path,
        destination: Path,
        checkout: Path,
        environment: Map<String, String>,
        offline: Boolean,
        readHead: (Path) -> String = ConsumerInventoryCi::gitHead,
        request: (URI) -> ConsumerInventoryResponse = ConsumerInventoryCi::request,
    ): Map<String, FileDigest> {
        require(!offline) { "Gradle --offline 禁止联网预备，必须显式提供离线镜像" }
        ConsumerInventoryCi.requireTrusted(checkout, environment, readHead)
        ConsumerInventoryFiles.checkNew(destination)
        val inventory = load(verificationXml)
        var total = 0L
        val files = inventory.mapValues { (relative, accepted) ->
            val data = ConsumerInventoryCi.download(relative, request)
            total += data.size
            require(total <= MAX_TOTAL_BYTES) { "固定闭包超过累计字节上限" }
            Verified(verify(relative, data, accepted), data)
        }
        return materialize(destination, inventory, files)
    }

    /** 消费者只收到候选精确坐标及本轮已核验字节的摘要，不复制原表的宽泛信任。 */
    fun writeConsumerVerification(targetXml: Path, candidateFiles: Map<String, FileDigest>, externalFiles: Map<String, FileDigest>) {
        require(externalFiles.keys == fixedInventory().keys) { "消费校验表须使用完整的固定外部清单" }
        require(externalFiles.values.all { it.size in 1L..MAX_FILE_BYTES } && externalFiles.values.sumOf { it.size } <= MAX_TOTAL_BYTES) {
            "消费校验表的外部文件长度不符合预算"
        }
        val candidate = candidateFiles.keys.associateWith { parsePath(it) }
        val version = candidate.values.map { it.coordinate.version }.toSet().singleOrNull()
        require(version != null && version.length in 1..128 && version.first().isAsciiAlphanumeric() &&
            version.all(Char::isMavenVersionChar)) { "消费校验表的候选文件须对应唯一合法版本" }
        val expected = implementationNames.flatMap { name -> candidateSuffixes.map { "cn/allinmc/$name/$version/$name-$version$it" } }.toSet() +
            "cn/allinmc/loom/$MARKER/$version/$MARKER-$version.pom"
        require(candidate.keys == expected) { "消费校验表的候选文件不等于 13 件版本化制品" }
        val rows = (candidateFiles + externalFiles).map { (relative, digest) ->
            require(digest.size > 0 && sha256.matches(digest.sha256)) { "消费校验表含非法文件摘要：$relative" }
            parsePath(relative) to digest.sha256
        }.groupBy({ it.first.coordinate }, { it.first.filename to it.second })
        val xml = buildString {
            appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            appendLine("<verification-metadata xmlns=\"$NS\">")
            appendLine("  <configuration>")
            appendLine("    <verify-metadata>true</verify-metadata>")
            appendLine("    <verify-signatures>false</verify-signatures>")
            appendLine("  </configuration>")
            appendLine("  <components>")
            for ((coordinate, artifacts) in rows.toSortedMap(compareBy(Coordinate::group, Coordinate::name, Coordinate::version))) {
                val (group, name, versionPart) = coordinate
                appendLine("    <component group=\"$group\" name=\"$name\" version=\"$versionPart\">")
                for ((filename, digest) in artifacts.sortedBy { it.first }) {
                    appendLine("      <artifact name=\"$filename\">")
                    appendLine("        <sha256 value=\"$digest\"/>")
                    appendLine("      </artifact>")
                }
                appendLine("    </component>")
            }
            appendLine("  </components>")
            appendLine("</verification-metadata>")
        }
        ConsumerInventoryFiles.checkNew(targetXml)
        ConsumerInventoryFiles.writeNew(targetXml, xml.toByteArray(Charsets.UTF_8))
    }

    internal fun isFixedPath(relative: String): Boolean = relative in fixedInventory()

    private val packagedInventory by lazy(LazyThreadSafetyMode.PUBLICATION) { readPackedInventory() }

    private fun fixedInventory(): Map<String, Artifact> = packagedInventory

    private fun readPackedInventory(): Map<String, Artifact> {
        val bytes = checkNotNull(ConsumerInventory::class.java.getResourceAsStream("/cn/allinmc/loom/buildlogic/gate/maven-consumer-dependencies.txt")) {
            "缺少固定 Maven 依赖清单资源"
        }.use { it.readNBytes(16 * 1024 + 1) }
        check(bytes.size <= 16 * 1024 && CandidateFiles.sha256(bytes) == MANIFEST_SHA256) { "固定 Maven 依赖清单资源字节不符" }
        val inventory = sortedMapOf<String, Artifact>()
        for ((index, raw) in bytes.toString(Charsets.UTF_8).lineSequence().withIndex()) {
            val line = raw.trim()
            if (line.isBlank() || line.startsWith('#')) continue
            val whitespace = " \t\n\u000b\u000c\r"
            val comment = (1 until line.length).firstOrNull { line[it] == '#' && line[it - 1] in whitespace }
            val relative = if (comment == null) line else line.substring(0, comment).trimEnd { it in whitespace }
            val artifact = parsePath(relative)
            require(artifact.coordinate.group !in setOf(GROUP, PLUGIN_ID) && artifact.matches(externalSuffixes)) {
                "外部镜像清单含候选组或非版本化 Maven 文件：$relative"
            }
            require(inventory.put(relative, artifact) == null) { "外部依赖清单第 ${index + 1} 行重复" }
        }
        require(inventory.size == 21 && inventory.values.map { it.coordinate }.toSet().size == 13) {
            "外部依赖闭包必须恰含 13 个坐标、21 个文件"
        }
        return inventory
    }

    private fun isCoordinatePart(value: String): Boolean = value.isNotEmpty() &&
        (value.first().isAsciiAlphanumeric() || value.first() == '_') && value.all(Char::isMavenVersionChar)

    private fun parsePath(relative: String): Artifact {
        val parts = relative.split('/')
        val group = parts.dropLast(3)
        require(group.isNotEmpty() && group.all { segment ->
            segment.isNotEmpty() && segment.all { it.isAsciiAlphanumeric() || it == '_' || it == '-' }
        }) { "不是 Maven 相对路径：$relative" }
        val (name, version, filename) = parts.takeLast(3)
        require(isCoordinatePart(name) && isCoordinatePart(version)) { "不是 Maven 相对路径：$relative" }
        val artifact = Artifact(Coordinate(group.joinToString("."), name, version), filename)
        require(artifact.matches(candidateSuffixes)) { "不是版本化 Maven 相对路径：$relative" }
        return artifact
    }

    private fun Element.children(local: String): List<Element> = buildList {
        var current: Node? = firstChild
        while (current != null) {
            if (current is Element && current.namespaceURI == NS && current.localName == local) add(current)
            current = current.nextSibling
        }
    }

    private fun checkTree(root: Path, inventory: Set<String>): Map<String, CandidateFiles.Entry> {
        ConsumerInventoryFiles.requireAbsolute(root)
        val directories = ConsumerInventoryFiles.directories(inventory).toSet() + "."
        val tree = CandidateFiles.treeEntries(root)
        var total = 0L
        for ((relative, state) in tree) {
            if (state.directory && relative in directories) continue
            require(state.regular && state.linkCount == 1 && relative in inventory) {
                "文件仓存在额外文件、目录、链接或特殊文件：$relative"
            }
            require(state.size in 1L..MAX_FILE_BYTES) { "依赖文件为空或超过单件上限：$relative" }
            total += state.size
            require(total <= MAX_TOTAL_BYTES) { "固定闭包超过累计字节上限" }
        }
        val missing = inventory - tree.keys
        require(missing.isEmpty()) { "文件仓缺少清单文件：${missing.joinToString()}" }
        return tree
    }

    private fun readMirror(source: Path, inventory: Map<String, Set<String>>, retainBytes: Boolean): Map<String, Verified> {
        val tree = checkTree(source, inventory.keys)
        var total = 0L
        val files = inventory.mapValues { (relative, accepted) ->
            val data = ConsumerInventoryFiles.read(source.resolve(relative), MAX_FILE_BYTES.toLong())
            require(data.size.toLong() == tree.getValue(relative).size) { "依赖文件读取长度发生变化：$relative" }
            total += data.size
            require(total <= MAX_TOTAL_BYTES) { "固定闭包超过累计字节上限" }
            Verified(verify(relative, data, accepted), data.takeIf { retainBytes })
        }
        require(checkTree(source, inventory.keys) == tree) { "读取过程中源镜像身份发生变化" }
        return files
    }

    private fun verify(relative: String, bytes: ByteArray, accepted: Set<String>): FileDigest {
        require(bytes.size in 1..MAX_FILE_BYTES) { "依赖文件为空或超过单件上限：$relative" }
        val sha = CandidateFiles.sha256(bytes)
        require(sha in accepted) { "依赖文件与根 SHA-256 校验表不符：$relative" }
        return FileDigest(bytes.size.toLong(), sha)
    }

    private fun materialize(destination: Path, inventory: Map<String, Set<String>>, files: Map<String, Verified>): Map<String, FileDigest> {
        ConsumerInventoryFiles.checkNew(destination)
        ConsumerInventoryFiles.createDirectory(destination)
        for (relative in ConsumerInventoryFiles.directories(inventory.keys)) {
            ConsumerInventoryFiles.createDirectory(destination.resolve(relative))
        }
        for ((relative, file) in files) ConsumerInventoryFiles.writeNew(destination.resolve(relative), checkNotNull(file.bytes))
        val expected = files.mapValues { it.value.digest }
        require(readMirror(destination, inventory, retainBytes = false).mapValues { it.value.digest } == expected) {
            "落盘后的依赖字节发生变化"
        }
        return expected
    }
}

/** 仅对普通直达路径读写。打开源和创建文件时持有各级目录句柄，最后一段始终不跟随链接。 */
private object ConsumerInventoryFiles {
    private val dirMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
    private val fileMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("r--r--r--"))

    fun requireAbsolute(path: Path) {
        require(path.isAbsolute && path.normalize() == path) { "必须使用不含上级跳转的直达绝对路径：$path" }
    }

    fun directories(files: Set<String>): List<String> = buildSet {
        for (relative in files) {
            var directory = relative.substringBeforeLast('/', "")
            while (directory.isNotEmpty()) {
                add(directory)
                directory = directory.substringBeforeLast('/', "")
            }
        }
    }.sorted()

    fun checkNew(path: Path) {
        requireAbsolute(path)
        require(path.parent != null) { "目标必须是绝对路径下的新文件或目录" }
        CandidateFiles.plainDirectory(path.parent)
        require(Files.notExists(path, NOFOLLOW_LINKS)) { "目标已存在或无法确认不存在，不允许覆盖：$path" }
    }

    fun createDirectory(path: Path) = withDirectory(path.parent) { parent ->
        val before = directoryKey(parent)
        require(directoryKey(path.parent) == before) { "目标父目录身份已改变：$path" }
        Files.createDirectory(path, dirMode)
        parent.newDirectoryStream(path.fileName, NOFOLLOW_LINKS).use { child ->
            require(directoryKey(path.parent) == before && directoryKey(path) == directoryKey(child)) {
                "创建时目标目录或其父目录身份改变：$path"
            }
        }
    }

    fun read(path: Path, max: Long): ByteArray = withDirectory(path.parent) { parent ->
        val options = setOf<OpenOption>(READ, NOFOLLOW_LINKS)
        val attrView = parent.getFileAttributeView(path.fileName, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)
        val before = attrView.readAttributes()
        require(before.isRegularFile && before.size() in 1..max) { "依赖文件不是有界普通文件：$path" }
        require(Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) == 1) { "依赖文件不能是硬链接：$path" }
        val data = parent.newByteChannel(path.fileName, options).use { channel ->
            Channels.newInputStream(channel).readNBytes(max.toInt() + 1)
        }
        val after = attrView.readAttributes()
        require(data.size.toLong() == before.size() && before.fileKey() == after.fileKey() && before.size() == after.size() &&
            before.lastModifiedTime() == after.lastModifiedTime()
        ) { "读取时依赖文件身份或长度发生变化：$path" }
        data
    }

    fun writeNew(path: Path, bytes: ByteArray) = withDirectory(path.parent) { parent ->
        val options = setOf<OpenOption>(WRITE, CREATE_NEW, NOFOLLOW_LINKS)
        parent.newByteChannel(path.fileName, options, fileMode).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
        }
    }

    private fun directoryKey(directory: SecureDirectoryStream<Path>): Any = checkNotNull(
        directory.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey(),
    ) { "文件系统不能证明普通目录身份" }

    private fun directoryKey(path: Path): Any {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(attributes.isDirectory) { "不是直达目录：$path" }
        return checkNotNull(attributes.fileKey()) { "文件系统不能证明普通目录身份：$path" }
    }

    private fun <T> withDirectory(path: Path, action: (SecureDirectoryStream<Path>) -> T): T {
        requireAbsolute(path)
        // 公共 JDK 在受支持的 Unix 文件系统提供目录句柄；无法锚定时失败，不改用跟随链接的打开方式。
        return Files.newDirectoryStream(path.root).use { root ->
            check(root is SecureDirectoryStream<Path>) { "文件系统不支持安全目录流" }
            val parts = path.iterator()
            fun descend(directory: SecureDirectoryStream<Path>): T =
                if (parts.hasNext()) directory.newDirectoryStream(parts.next(), NOFOLLOW_LINKS).use(::descend) else action(directory)
            descend(root)
        }
    }
}
