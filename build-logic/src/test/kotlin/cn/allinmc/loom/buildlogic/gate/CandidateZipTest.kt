package cn.allinmc.loom.buildlogic.gate

import cn.allinmc.loom.buildlogic.gate.artifact.CandidateZip
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class CandidateZipTest {
    @Test
    @DisplayName("读取 JDK 生成的 DEFLATE 条目与数据描述符")
    fun readsDeflatedEntryWithDescriptor() {
        val zip = CandidateZip(zip("content" to "abc"), "测试 JAR")
        assertArrayEquals("abc".toByteArray(), zip.read(zip.entries.single()), "解压字节须与输入一致")
    }

    @Test
    @DisplayName("中央目录的 Unix 符号链接类型与危险路径均被拒绝")
    fun rejectsSymlinkAndUnsafePaths() {
        for (name in listOf("../parent", "/absolute", "C:/absolute", "nested\\file", "nested//dir/", "nul\u0000path")) {
            assertThrows(IllegalArgumentException::class.java) { CandidateZip(zip(name to "abc"), "测试 JAR") }
        }
        val data = zip("content" to "abc")
        val central = signature(data, byteArrayOf(0x50, 0x4b, 0x01, 0x02))
        data[central + 5] = 3
        data[central + 40] = 0xff.toByte()
        data[central + 41] = 0xa1.toByte()
        assertThrows(IllegalArgumentException::class.java) { CandidateZip(data, "测试 JAR") }
    }

    @Test
    @DisplayName("重复路径和文件目录重名均被拒绝")
    fun rejectsDuplicatePaths() {
        val data = zip("foo" to "abc", "bar" to "def")
        for (offset in data.indices.filter { index ->
            index <= data.size - 3 && data.copyOfRange(index, index + 3).contentEquals("bar".toByteArray())
        }) {
            "foo".toByteArray().copyInto(data, offset)
        }
        assertThrows(IllegalArgumentException::class.java) { CandidateZip(data, "测试 JAR") }
        assertThrows(IllegalArgumentException::class.java) { CandidateZip(zip("foo" to "abc", "foo/" to ""), "测试 JAR") }
    }

    @Test
    @DisplayName("即使中央目录和描述符一致，实际解压 CRC 不符依然失败")
    fun rejectsCrcMismatchInPayload() {
        val data = zip("content" to "abc")
        val central = signature(data, byteArrayOf(0x50, 0x4b, 0x01, 0x02))
        val descriptor = signature(data, byteArrayOf(0x50, 0x4b, 0x07, 0x08))
        data[central + 16] = (data[central + 16].toInt() xor 1).toByte()
        data[descriptor + 4] = data[central + 16]
        val zip = CandidateZip(data, "测试 JAR")
        assertThrows(IllegalArgumentException::class.java) { zip.read(zip.entries.single()) }
    }

    @Test
    @DisplayName("中央目录名称与本地头不一致时拒绝 JAR")
    fun rejectsDifferentLocalEntryName() {
        val data = zip("content" to "abc")
        data[30] = 'x'.code.toByte()
        assertThrows(IllegalArgumentException::class.java) { CandidateZip(data, "测试 JAR") }
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun signature(data: ByteArray, pattern: ByteArray): Int = (0..data.size - pattern.size).first { offset ->
        data.copyOfRange(offset, offset + pattern.size).contentEquals(pattern)
    }
}
