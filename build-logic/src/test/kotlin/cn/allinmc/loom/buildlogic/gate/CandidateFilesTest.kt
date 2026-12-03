package cn.allinmc.loom.buildlogic.gate

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CandidateFilesTest {
    @TempDir
    lateinit var temp: Path

    @Test
    @DisplayName("相对路径拒绝绝对、空组件、上级、反斜线和控制字符")
    fun rejectsUnsafeRelativePaths() {
        for (invalid in listOf("", "/abc", "a//b", "a/", "a/./b", "a/../b", "a\\b", "C:/a", "a\u0000b")) {
            assertThrows(IllegalArgumentException::class.java, { CandidateFiles.safeRel(invalid) }, "不应接受非法相对路径")
        }
        assertEquals(Path.of("cn", "allinmc", "a.jar"), CandidateFiles.safeRel("cn/allinmc/a.jar"), "应解析直达相对路径")
    }

    @Test
    @DisplayName("普通文件按字节上限读取，SHA-256 与文件字节一致")
    fun enforcesFileByteLimitsAndHashes() {
        val file = Files.writeString(temp.resolve("artifact"), "abc")
        val expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertThrows(IllegalArgumentException::class.java) { CandidateFiles.read(file, 2) }
        assertThrows(IllegalArgumentException::class.java) { CandidateFiles.sha256(file, 2) }
        assertEquals(expected, CandidateFiles.sha256(CandidateFiles.read(file, 3)), "文件应按原始字节计算摘要")
        assertEquals(FileDigest(3, expected), CandidateFiles.sha256(file), "流式摘要应保留实际大小")
        assertEquals(FileDigest(3, expected), CandidateFiles.sha256(file, 256L * 1024 * 1024), "工具链可显式指定更高的流式上限")
    }

    @Test
    @DisplayName("拒绝末端符号链接和任何经由符号链接的祖先路径")
    fun rejectsSymlinkEntriesAndAncestors() {
        val tree = Files.createDirectory(temp.resolve("tree"))
        val target = Files.createDirectory(temp.resolve("outside"))
        val file = Files.writeString(target.resolve("payload"), "abc")
        val linkedFile = Files.createSymbolicLink(tree.resolve("link"), file)
        val linkedDirectory = Files.createSymbolicLink(temp.resolve("indirect"), target)
        assertThrows(IllegalArgumentException::class.java) { CandidateFiles.sha256(linkedFile) }
        assertThrows(IllegalArgumentException::class.java) { CandidateFiles.snapshot(tree) }
        assertThrows(IllegalArgumentException::class.java) { CandidateFiles.read(linkedDirectory.resolve("payload")) }
        assertThrows(IllegalArgumentException::class.java) { CandidateFiles.plainDirectory(linkedDirectory) }
    }

    @Test
    @DisplayName("冻结文件和目录且记录根、权限、身份和内容，等字节替换仍使快照不同")
    fun freezesTreeAndDetectsSameContentReplacement() {
        val tree = Files.createDirectory(temp.resolve("tree"))
        val nested = Files.createDirectory(tree.resolve("nested"))
        val file = Files.writeString(nested.resolve("artifact"), "abc")
        val rootMode = Files.getPosixFilePermissions(tree)
        val nestedMode = Files.getPosixFilePermissions(nested)
        val fileMode = Files.getPosixFilePermissions(file)
        val before = try {
            CandidateFiles.freeze(tree).also { frozen ->
                assertEquals(setOf(".", "nested", "nested/artifact"), frozen.keys, "快照须包括根与目录")
                assertTrue(frozen.values.none { it.mode and 0x92 != 0 }, "快照中不应有任何写权限位")
                assertFalse(Files.isWritable(file), "普通运行用户不能写入冻结文件")
                assertEquals(frozen, CandidateFiles.snapshot(tree), "零变更时快照必须相等")
            }
        } finally {
            Files.setPosixFilePermissions(tree, rootMode)
            Files.setPosixFilePermissions(nested, nestedMode)
            Files.setPosixFilePermissions(file, fileMode)
        }
        val replacement = Files.writeString(temp.resolve("replacement"), "abc")
        Files.setPosixFilePermissions(replacement, PosixFilePermissions.fromString("r--r--r--"))
        Files.move(replacement, file, StandardCopyOption.REPLACE_EXISTING)
        val after = CandidateFiles.snapshot(tree).getValue("nested/artifact")
        val frozenFile = before.getValue("nested/artifact")
        assertEquals(frozenFile.digest, after.digest, "对照文件故意保留相同字节")
        assertNotEquals(frozenFile.inode, after.inode, "替换必须改变记录的身份")
    }

    @Test
    @DisplayName("冻结拒绝硬链接且不改变原普通文件权限")
    fun rejectsHardLinksBeforeChangingMode() {
        val tree = Files.createDirectory(temp.resolve("tree"))
        val outside = Files.writeString(temp.resolve("outside"), "abc")
        val original = Files.getPosixFilePermissions(outside)
        Files.createLink(tree.resolve("artifact"), outside)
        assertThrows(IllegalArgumentException::class.java) { CandidateFiles.freeze(tree) }
        assertEquals(original, Files.getPosixFilePermissions(outside), "冻结前须验证整树所有权与硬链接")
    }

    @Test
    @DisplayName("共享解析器禁止重复 JSON 字段、尾部值、非有限量和 XML 文档类型")
    fun rejectsAmbiguousJsonAndDoctype() {
        for (invalid in listOf("{\"a\":1,\"a\":2}", "{} []", "[NaN]", "")) {
            assertThrows(IllegalArgumentException::class.java) { CandidateFiles.json(invalid.toByteArray()) }
        }
        assertThrows(IllegalArgumentException::class.java) { CandidateFiles.xml("<!DOCTYPE root><root/>".toByteArray()) }
        assertEquals("urn:ok", CandidateFiles.xml("<root xmlns=\"urn:ok\"/>".toByteArray()).namespaceURI, "应解析正常的命名空间")
    }
}
