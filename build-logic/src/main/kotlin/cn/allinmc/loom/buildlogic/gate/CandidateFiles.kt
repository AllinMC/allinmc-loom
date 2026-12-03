package cn.allinmc.loom.buildlogic.gate

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.core.StreamReadFeature
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.json.JsonMapper
import com.sun.security.auth.module.UnixSystem
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.HexFormat
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

data class FileDigest(val size: Long, val sha256: String)

data class TreeEntryDigest(
    val mode: Int,
    val inode: Long,
    val device: Long,
    val modifiedTime: FileTime,
    val changeTime: FileTime,
    val ownerUid: Int,
    val linkCount: Int,
    val digest: FileDigest?,
)

object CandidateFiles {
    const val MAX_FILE_BYTES: Long = 64L * 1024 * 1024
    const val MAX_STRUCTURED_BYTES: Long = 1024L * 1024
    private const val MAX_TREE_BYTES = 512L * 1024 * 1024
    private const val MAX_HASH_BYTES = 256L * 1024 * 1024
    private const val MAX_TREE_ENTRIES = 32_768
    private const val MAX_TREE_DEPTH = 64
    private const val TYPE_BITS = 0xf000
    private const val DIRECTORY = 0x4000
    private const val REGULAR = 0x8000
    private const val MODE_BITS = 0xfff
    private const val WRITE_BITS = 0x92

    private val jsonMapper = JsonMapper.builder(
        JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(
                StreamReadConstraints.builder().maxNestingDepth(64).maxNumberLength(64).build(),
            )
            .build(),
    ).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .build()

    internal data class Entry(
        val mode: Int,
        val inode: Long,
        val device: Long,
        val modifiedTime: FileTime,
        val changeTime: FileTime,
        val ownerUid: Int,
        val linkCount: Int,
        val size: Long,
        val fileKey: Any,
    ) {
        val directory: Boolean get() = mode and TYPE_BITS == DIRECTORY
        val regular: Boolean get() = mode and TYPE_BITS == REGULAR

        fun snapshot(digest: FileDigest?) = TreeEntryDigest(
            mode, inode, device, modifiedTime, changeTime, ownerUid, linkCount, digest,
        )
    }

    private data class DirectPath(val path: Path, val entry: Entry, val ancestorKeys: List<Any>)

    fun safeRel(relative: String): Path {
        require(relative.none { it == '\\' || it == ':' || it.isISOControl() }) { "不是安全相对路径：$relative" }
        val parts = relative.split('/')
        require(parts.none { it.isEmpty() || it == "." || it == ".." }) { "不是安全相对路径：$relative" }
        return Path.of(parts.first(), *parts.drop(1).toTypedArray())
    }

    fun plainDirectory(path: Path): Path = direct(path, directory = true).path

    fun read(path: Path, maxBytes: Long = MAX_FILE_BYTES): ByteArray {
        require(maxBytes in 0..MAX_FILE_BYTES) { "文件读取上限超出门禁范围" }
        return withFile(path, maxBytes) { channel, size ->
            val data = ByteArray(size.toInt())
            val buffer = ByteBuffer.wrap(data)
            while (buffer.hasRemaining()) {
                require(channel.read(buffer) > 0) { "读取前后的文件长度不一致：$path" }
            }
            require(channel.read(ByteBuffer.allocate(1)) == -1) { "读取前后的文件长度不一致：$path" }
            data
        }
    }

    fun sha256(path: Path, maxBytes: Long = MAX_FILE_BYTES): FileDigest = withFile(path, maxBytes) { channel, size ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteBuffer.allocate(8192)
        var remaining = size
        while (remaining > 0) {
            buffer.clear().limit(minOf(remaining, buffer.capacity().toLong()).toInt())
            val count = channel.read(buffer)
            require(count > 0) { "读取前后的文件长度不一致：$path" }
            remaining -= count
            digest.update(buffer.flip())
        }
        require(channel.read(ByteBuffer.allocate(1)) == -1) { "读取前后的文件长度不一致：$path" }
        FileDigest(size, HexFormat.of().formatHex(digest.digest()))
    }

    fun sha256(bytes: ByteArray): String = hash(bytes, "SHA-256")

    internal fun hash(bytes: ByteArray, algorithm: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes))

    fun json(bytes: ByteArray): JsonNode {
        require(bytes.size <= MAX_STRUCTURED_BYTES) { "候选 JSON 超出字节上限" }
        val node = try {
            jsonMapper.readTree(bytes)
        } catch (error: JsonProcessingException) {
            throw IllegalArgumentException("候选 JSON 格式不符", error)
        }
        require(node != null && !node.isMissingNode) { "候选 JSON 不得为空" }
        return node
    }

    internal fun jsonValue(value: Any): JsonNode = jsonMapper.valueToTree(value)

    fun xml(bytes: ByteArray): Element {
        require(bytes.size <= MAX_STRUCTURED_BYTES) { "候选 XML 超出字节上限" }
        val factory = DocumentBuilderFactory.newDefaultInstance().apply {
            isNamespaceAware = true
            isXIncludeAware = false
            isExpandEntityReferences = false
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }
        val builder = factory.newDocumentBuilder().apply {
            setErrorHandler(object : DefaultHandler() {
                override fun error(error: SAXParseException): Unit = throw error
                override fun fatalError(error: SAXParseException): Unit = throw error
            })
        }
        return try {
            builder.parse(ByteArrayInputStream(bytes)).documentElement
        } catch (error: SAXException) {
            throw IllegalArgumentException("候选 XML 格式不符", error)
        }
    }

    internal fun treeEntries(root: Path): Map<String, Entry> {
        val checked = direct(root, directory = true)
        val result = sortedMapOf<String, Entry>()
        Files.walkFileTree(checked.path, object : SimpleFileVisitor<Path>() {
            private fun put(path: Path, directory: Boolean) {
                val relative = relativeKey(checked.path, path)
                val state = stat(path)
                require(if (directory) state.directory else state.regular) { "目录树含特殊条目：$relative" }
                require(result.size < MAX_TREE_ENTRIES && checked.path.relativize(path).nameCount <= MAX_TREE_DEPTH) {
                    "候选目录树超过条目或层深上限：$root"
                }
                require(result.put(relative, state) == null) { "目录树含重复条目：$relative" }
            }

            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                put(dir, directory = true)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                put(file, directory = false)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                require(result.getValue(relativeKey(checked.path, dir)) == stat(dir)) { "遍历时目录身份发生改变：$dir" }
                return FileVisitResult.CONTINUE
            }
        })
        require(direct(checked.path, directory = true) == checked) { "遍历时根目录身份发生改变：$root" }
        return result
    }

    fun snapshot(root: Path): Map<String, TreeEntryDigest> = snapshot(direct(root, directory = true), treeEntries(root))

    fun freeze(root: Path): Map<String, TreeEntryDigest> {
        val checked = direct(root, directory = true)
        val entries = treeEntries(checked.path)
        val owner = UnixSystem().uid
        for ((name, state) in entries) {
            require(Integer.toUnsignedLong(state.ownerUid) == owner && (state.directory || state.linkCount == 1)) {
                "只读仓含非本用户文件或硬链接：$name"
            }
        }
        val before = snapshot(checked, entries)
        // 先冻结子项、后冻结目录；权限不能防止同一用户重新 chmod，消费后仍须复验快照。
        for (name in entries.keys.sortedByDescending { if (it == ".") -1 else it.count { char -> char == '/' } }) {
            val path = resolveEntry(checked.path, name)
            val entry = entries.getValue(name)
            require(direct(path, entry.directory).entry == entry) { "冻结前条目身份已改变：$name" }
            if (entry.mode and WRITE_BITS != 0) {
                Files.setAttribute(path, "unix:mode", entry.mode and MODE_BITS and WRITE_BITS.inv(), NOFOLLOW_LINKS)
            }
            require(!Files.isWritable(path)) { "无法阻止普通写入：$name" }
        }
        val frozen = direct(checked.path, directory = true)
        require(frozen.ancestorKeys == checked.ancestorKeys) { "冻结后的仓根路径身份已改变：$root" }
        val after = snapshot(frozen, treeEntries(frozen.path))
        require(before.keys == after.keys && before.all { (name, entry) ->
            val final = after.getValue(name)
            final == entry.copy(mode = entry.mode and WRITE_BITS.inv(), changeTime = final.changeTime)
        }) { "冻结时仓树身份或文件摘要发生改变：$root" }
        return after
    }

    private fun snapshot(checked: DirectPath, entries: Map<String, Entry>): Map<String, TreeEntryDigest> {
        var totalBytes = 0L
        val result = entries.mapValues { (name, entry) ->
            val digest = if (entry.regular) {
                require(entry.size in 0..MAX_FILE_BYTES) { "候选文件超出字节上限：$name" }
                totalBytes += entry.size
                require(totalBytes <= MAX_TREE_BYTES) { "候选仓树超出字节上限：${checked.path}" }
                sha256(resolveEntry(checked.path, name)).also {
                    require(it.size == entry.size) { "快照期间文件长度改变：$name" }
                }
            } else {
                null
            }
            entry.snapshot(digest)
        }
        require(treeEntries(checked.path) == entries && direct(checked.path, directory = true) == checked) {
            "快照期间仓树身份发生改变：${checked.path}"
        }
        return result
    }

    private fun <T> withFile(path: Path, maxBytes: Long, block: (SeekableByteChannel, Long) -> T): T {
        require(maxBytes in 0..MAX_HASH_BYTES) { "文件字节上限超出门禁范围" }
        val before = direct(path, directory = false)
        require(before.entry.size in 0..maxBytes) { "候选文件超出字节上限：$path" }
        val value = secureParent(before).use { parent ->
            val name = before.path.fileName
            val view = parent.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)
            fun requireSameFile() {
                val observed = view.readAttributes()
                require(observed.isRegularFile && observed.fileKey() == before.entry.fileKey &&
                    observed.size() == before.entry.size && observed.lastModifiedTime() == before.entry.modifiedTime) {
                    "读取时普通文件身份发生改变：$path"
                }
            }
            requireSameFile()
            parent.newByteChannel(name, setOf<OpenOption>(READ, NOFOLLOW_LINKS)).use { channel ->
                require(channel.size() == before.entry.size) { "读取前文件长度已改变：$path" }
                block(channel, before.entry.size)
            }.also { requireSameFile() }
        }
        require(direct(before.path, directory = false) == before) { "读取时文件或祖先目录身份发生改变：$path" }
        return value
    }

    private fun secureParent(path: DirectPath): SecureDirectoryStream<Path> {
        val parent = path.path.parent
        val raw = Files.newDirectoryStream(parent.root)
        if (raw !is SecureDirectoryStream<Path>) {
            raw.close()
            throw IllegalArgumentException("文件系统不支持安全目录读取：$parent")
        }
        var directory: SecureDirectoryStream<Path> = raw
        try {
            fun requireDirectoryKey(index: Int) {
                val attrs = directory.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes()
                require(attrs.isDirectory && attrs.fileKey() == path.ancestorKeys[index]) { "读取前祖先目录身份发生改变：$parent" }
            }
            requireDirectoryKey(0)
            for ((index, name) in parent.withIndex()) {
                val previous = directory
                directory = previous.newDirectoryStream(name, NOFOLLOW_LINKS)
                previous.close()
                requireDirectoryKey(index + 1)
            }
            return directory
        } catch (error: Exception) {
            try {
                directory.close()
            } catch (cleanupError: IOException) {
                error.addSuppressed(cleanupError)
            }
            throw error
        }
    }

    private fun direct(path: Path, directory: Boolean): DirectPath {
        val absolute = path.toAbsolutePath()
        require(absolute.normalize() == absolute) { "不是直达路径：$path" }
        var current = absolute.root
        var entry = stat(current)
        val keys = mutableListOf<Any>()
        for (part in absolute) {
            require(entry.directory) { "不是直达目录：$current" }
            keys += entry.fileKey
            current = current.resolve(part)
            entry = stat(current)
        }
        require(if (directory) entry.directory else entry.regular) { "不是直达${if (directory) "目录" else "普通文件"}：$path" }
        return DirectPath(absolute, entry, keys)
    }

    private fun stat(path: Path): Entry {
        val attrs = Files.readAttributes(path, "unix:mode,ino,dev,lastModifiedTime,ctime,uid,nlink,size,fileKey", NOFOLLOW_LINKS)
        return Entry(
            attrs.getValue("mode") as Int,
            attrs.getValue("ino") as Long,
            attrs.getValue("dev") as Long,
            attrs.getValue("lastModifiedTime") as FileTime,
            attrs.getValue("ctime") as FileTime,
            attrs.getValue("uid") as Int,
            attrs.getValue("nlink") as Int,
            attrs.getValue("size") as Long,
            attrs.getValue("fileKey"),
        )
    }

    private fun relativeKey(root: Path, path: Path): String = if (root == path) {
        "."
    } else {
        root.relativize(path).joinToString("/").also { safeRel(it) }
    }

    private fun resolveEntry(root: Path, name: String): Path = if (name == ".") root else root.resolve(safeRel(name))
}
