package cn.allinmc.loom.buildlogic.gate.artifact

import cn.allinmc.loom.buildlogic.gate.CandidateFiles
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** 仅核对当前发布生成的单卷 ZIP32；不提取文件，逐项验证实际解压长度与 CRC。 */
internal class CandidateZip(private val bytes: ByteArray, private val label: String) {
    private companion object {
        const val END_SIGNATURE = 0x06054b50L
        const val CENTRAL_SIGNATURE = 0x02014b50L
        const val LOCAL_SIGNATURE = 0x04034b50L
        const val DESCRIPTOR_SIGNATURE = 0x08074b50L
        const val END_SIZE = 22
        const val CENTRAL_SIZE = 46
        const val LOCAL_SIZE = 30
        const val MAX_ENTRIES = 8192
        const val MAX_ENTRY_BYTES = 8 * 1024 * 1024
        const val MAX_EXPANDED_BYTES = 128L * 1024 * 1024
        const val DESCRIPTOR = 0x8
        const val UTF8 = 0x800
        const val STORED = 0
        const val DEFLATED = 8
        val legacyNameCharset: Charset = Charset.forName("IBM437")
    }

    internal data class Entry(
        val name: String,
        val size: Int,
        val crc: Long,
        val method: Int,
        val offset: Int,
        val compressedSize: Int,
    ) {
        val directory: Boolean get() = name.endsWith('/')
    }

    private data class Central(
        val entry: Entry,
        val flags: Int,
        val nameOffset: Int,
        val nameSize: Int,
    )

    val entries: List<Entry> = parse()

    fun read(entry: Entry): ByteArray {
        val payload = if (entry.method == STORED) {
            bytes.copyOfRange(entry.offset, entry.offset + entry.compressedSize)
        } else {
            inflate(entry)
        }
        verify(payload.size == entry.size && CRC32().apply { update(payload) }.value == entry.crc, "ZIP CRC 或长度不符：${entry.name}")
        return payload
    }

    private fun parse(): List<Entry> {
        verify(bytes.size in END_SIZE..CandidateFiles.MAX_FILE_BYTES.toInt(), "ZIP 字节长度超出边界")
        val end = (bytes.size - END_SIZE downTo maxOf(0, bytes.size - END_SIZE - 0xffff)).firstOrNull { offset ->
            u32(offset) == END_SIGNATURE && offset + END_SIZE + u16(offset + 20) == bytes.size
        } ?: throw IllegalArgumentException("JAR $label：缺少 ZIP 中央目录末尾")
        val count = u16(end + 10)
        val offset = u32(end + 16)
        verify(u16(end + 4) == 0 && u16(end + 6) == 0 && count == u16(end + 8) && count in 1..MAX_ENTRIES, "ZIP 卷或条目数不符")
        verify(offset + u32(end + 12) == end.toLong(), "ZIP 中央目录边界不符")
        var cursor = offset.toInt()
        val central = ArrayList<Central>(count)
        val seen = HashSet<String>(count)
        var expanded = 0L
        repeat(count) {
            verify(cursor <= end - CENTRAL_SIZE && u32(cursor) == CENTRAL_SIGNATURE, "ZIP 中央目录记录不符")
            val flags = u16(cursor + 8)
            val method = u16(cursor + 10)
            verify(flags and (UTF8 or DESCRIPTOR or 0x6).inv() == 0 && method in setOf(STORED, DEFLATED), "ZIP 压缩标志或方法不符")
            val nameSize = u16(cursor + 28)
            val extraSize = u16(cursor + 30)
            val nameOffset = cursor + CENTRAL_SIZE
            val next = nameOffset + nameSize + extraSize + u16(cursor + 32)
            verify(nameSize > 0 && next <= end && u16(cursor + 34) == 0, "ZIP 条目字段长度或卷不符")
            val name = decodeName(nameOffset, nameSize, flags)
            val bareName = name.removeSuffix("/")
            CandidateFiles.safeRel(bareName)
            verify(seen.add(bareName), "ZIP 含重复条目：$name")
            val type = (u32(cursor + 38) ushr 16).toInt() and 0xf000
            verify(type == 0 || type == if (name.endsWith('/')) 0x4000 else 0x8000, "ZIP 含非普通条目：$name")
            verifyExtra(nameOffset + nameSize, extraSize)
            val compressed = u32(cursor + 20)
            val size = u32(cursor + 24)
            val localOffset = u32(cursor + 42)
            expanded += size
            verify(
                compressed <= offset && size <= MAX_ENTRY_BYTES && expanded <= MAX_EXPANDED_BYTES && localOffset < offset &&
                    (!name.endsWith('/') || size == 0L) && (method != STORED || compressed == size),
                "ZIP 条目长度超出边界：$name",
            )
            central += Central(Entry(name, size.toInt(), u32(cursor + 16), method, localOffset.toInt(), compressed.toInt()), flags, nameOffset, nameSize)
            cursor = next
        }
        verify(cursor == end, "ZIP 中央目录含多余记录")
        val byOffset = central.sortedBy { it.entry.offset }
        verify(byOffset.first().entry.offset == 0, "ZIP 含额外本地数据")
        return byOffset.mapIndexed { index, record ->
            val next = byOffset.getOrNull(index + 1)?.entry?.offset ?: offset.toInt()
            verifyLocal(record, next)
        }
    }

    private fun verifyLocal(record: Central, next: Int): Entry {
        val entry = record.entry
        val start = entry.offset
        verify(start <= next - LOCAL_SIZE && u32(start) == LOCAL_SIGNATURE, "ZIP 本地头不符：${entry.name}")
        val nameStart = start + LOCAL_SIZE
        val nameSize = u16(start + 26)
        val extraSize = u16(start + 28)
        val data = nameStart + nameSize + extraSize
        val end = data + entry.compressedSize
        verify(
            u16(start + 6) == record.flags && u16(start + 8) == entry.method && nameSize == record.nameSize && end <= next &&
                (0 until nameSize).all { bytes[nameStart + it] == bytes[record.nameOffset + it] },
            "ZIP 本地头与中央目录记录不一致：${entry.name}",
        )
        verifyExtra(nameStart + nameSize, extraSize)
        val crc = u32(start + 14)
        val compressed = u32(start + 18)
        val size = u32(start + 22)
        if (record.flags and DESCRIPTOR == 0) {
            verify(end == next && crc == entry.crc && compressed == entry.compressedSize.toLong() && size == entry.size.toLong(), "ZIP 本地长度或 CRC 不符：${entry.name}")
        } else {
            val descriptorStart = when {
                next - end == 12 -> end
                next - end == 16 && u32(end) == DESCRIPTOR_SIGNATURE -> end + 4
                else -> throw IllegalArgumentException("JAR $label：ZIP 数据描述符边界不符：${entry.name}")
            }
            verify(
                (crc == 0L || crc == entry.crc) && (compressed == 0L || compressed == entry.compressedSize.toLong()) &&
                    (size == 0L || size == entry.size.toLong()) && u32(descriptorStart) == entry.crc &&
                    u32(descriptorStart + 4) == entry.compressedSize.toLong() && u32(descriptorStart + 8) == entry.size.toLong(),
                "ZIP 数据描述符与中央目录记录不一致：${entry.name}",
            )
        }
        return entry.copy(offset = data)
    }

    private fun verifyExtra(start: Int, size: Int) {
        val end = start + size
        var offset = start
        while (offset < end) {
            verify(offset <= end - 4, "ZIP 额外字段长度不符")
            val field = u16(offset)
            val length = u16(offset + 2)
            // 不允许替代路径或 ZIP64 数据覆写已核对的 ZIP32 字段。
            verify(field != 0x7075 && field != 0x0001 && offset + 4 + length <= end, "ZIP 额外字段不符")
            offset += 4 + length
        }
    }

    private fun decodeName(offset: Int, length: Int, flags: Int): String {
        val charset = if (flags and UTF8 != 0) Charsets.UTF_8 else legacyNameCharset
        return try {
            charset.newDecoder().decode(ByteBuffer.wrap(bytes, offset, length)).toString()
        } catch (error: CharacterCodingException) {
            throw IllegalArgumentException("JAR $label：ZIP 条目名编码不符", error)
        }
    }

    private fun inflate(entry: Entry): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(bytes, entry.offset, entry.compressedSize)
            val result = ByteArray(entry.size)
            val buffer = ByteArray(8192)
            var written = 0
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                verify((count > 0 || inflater.finished()) && written + count <= result.size, "ZIP 解压字节数超出或未达到声明：${entry.name}")
                buffer.copyInto(result, written, 0, count)
                written += count
            }
            verify(written == result.size && inflater.remaining == 0, "ZIP 解压数据长度不符：${entry.name}")
            return result
        } catch (error: DataFormatException) {
            throw IllegalArgumentException("JAR $label：ZIP DEFLATE 内容不符：${entry.name}", error)
        } finally {
            inflater.end()
        }
    }

    private fun u16(offset: Int): Int = (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

    private fun u32(offset: Int): Long = u16(offset).toLong() or (u16(offset + 2).toLong() shl 16)

    private fun verify(valid: Boolean, message: String) {
        require(valid) { "JAR $label：$message" }
    }
}
