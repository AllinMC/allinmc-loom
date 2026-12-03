package cn.allinmc.loom.buildlogic.gate

import cn.allinmc.loom.buildlogic.isMavenVersionChar
import org.gradle.api.GradleException
import org.gradle.process.ExecOperations
import org.gradle.util.GradleVersion
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.Properties

internal const val CANDIDATE_GRADLE_VERSION = "9.9.1"
internal const val CANDIDATE_VERIFICATION_XML = "gradle/verification-metadata.xml"
internal const val CANDIDATE_FIXTURE = "integration-tests/fixtures/maven-consumer"
internal const val CANDIDATE_DATABASE_FIXTURE = "integration-tests/src/test/resources/fixtures"
internal val CANDIDATE_DATABASE_FILES = listOf("version-database.json", "version-database.json.sha256", "target.schema.json")

internal fun candidateCheck(condition: Boolean, message: String) {
    if (!condition) throw GradleException(message)
}

internal object CandidateGatePaths {
    fun directory(path: Path): Path {
        candidateCheck(
            path.isAbsolute && path.normalize() == path && Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == path,
            "候选核验需要无符号链接的本地绝对目录：$path",
        )
        return path
    }

    fun regular(path: Path): Path {
        directory(path.parent)
        candidateCheck(Files.isRegularFile(path, NOFOLLOW_LINKS), "候选核验需要普通文件：$path")
        return path
    }

    fun exists(path: Path): Boolean = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        true
    } catch (_: NoSuchFileException) {
        false
    }

    fun key(path: Path): Any = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()
        ?: throw GradleException("文件系统未提供候选证据目录的文件身份")

    fun createPrivateDirectory(path: Path): Path {
        directory(path.parent)
        return Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    }

    fun ensurePrivateDirectory(path: Path): Path {
        try {
            createPrivateDirectory(path)
        } catch (_: FileAlreadyExistsException) {
            // 共用父级可以已存在，但必须重新检查路径型别。
        }
        return directory(path)
    }

    fun relative(root: Path, file: Path): String = root.relativize(file).joinToString("/")

    fun fileInventory(root: Path): Map<String, FileDigest> {
        directory(root)
        return Files.walk(root).use { entries ->
            val digest = sortedMapOf<String, FileDigest>()
            entries.forEach { file ->
                if (Files.isDirectory(file, NOFOLLOW_LINKS)) return@forEach
                digest[relative(root, file)] = CandidateFiles.sha256(regular(file))
            }
            digest
        }
    }
}

internal object CandidateGateSource {
    private val modules = listOf("api-model", "engine", "gradle-plugin", "integration-tests")

    fun files(root: Path): Map<String, FileDigest> {
        val files = sortedMapOf<String, FileDigest>()
        fun entry(relative: String) {
            files[relative] = CandidateFiles.sha256(CandidateGatePaths.regular(root.resolve(relative)))
        }
        fun tree(relative: String) {
            CandidateGatePaths.fileInventory(root.resolve(relative)).forEach { (path, digest) ->
                files["$relative/$path"] = digest
            }
        }

        listOf("LICENSE", "VERSION", "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat")
            .forEach(::entry)
        modules.forEach { entry("$it/build.gradle.kts") }
        modules.filter { it != "integration-tests" }.forEach { tree("$it/src/main") }
        for (file in listOf("settings.gradle.kts", "build.gradle.kts")) entry("$CANDIDATE_FIXTURE/$file")
        for (file in CANDIDATE_DATABASE_FILES) entry("$CANDIDATE_DATABASE_FIXTURE/$file")
        for (directory in listOf("config", "gradle", "build-logic/src")) tree(directory)
        entry("build-logic/build.gradle.kts")
        entry("build-logic/settings.gradle.kts")
        if (CandidateGatePaths.exists(root.resolve("build-logic/gradle.properties"))) entry("build-logic/gradle.properties")
        return files
    }

    fun version(root: Path): String {
        val version = CandidateFiles.read(root.resolve("VERSION"), 256).toString(Charsets.US_ASCII).trim()
        candidateCheck(
            version.length in 1..64 && version.first() in '0'..'9' && version.all(Char::isMavenVersionChar) &&
                !version.endsWith("-SNAPSHOT", ignoreCase = true),
            "VERSION 必须是可逐字节核验的固定 Maven 版本",
        )
        return version
    }

    fun commit(exec: ExecOperations, root: Path, privateHome: Path, expected: String?): String? {
        val git = Path.of("/usr/bin/git")
        fun revParse(vararg arguments: String): Pair<Int, String> {
            val stdout = ByteArrayOutputStream()
            val result = exec.exec {
                commandLine(listOf(git.toString(), "--no-optional-locks", "rev-parse") + arguments)
                workingDir(root)
                setEnvironment(mapOf(
                    "PATH" to "/usr/bin:/bin", "HOME" to privateHome.toString(), "LC_ALL" to "C",
                    "GIT_CONFIG_NOSYSTEM" to "1", "GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_OPTIONAL_LOCKS" to "0",
                    "GIT_NO_LAZY_FETCH" to "1",
                ))
                standardInput = ByteArrayInputStream(byteArrayOf())
                standardOutput = stdout
                errorOutput = ByteArrayOutputStream()
                isIgnoreExitValue = true
            }
            return result.exitValue to stdout.toString(Charsets.UTF_8).trimEnd('\r', '\n')
        }

        val commit = if (Files.isExecutable(git) && CandidateGatePaths.exists(root.resolve(".git"))) {
            val (rootExit, topLevel) = revParse("--show-toplevel")
            candidateCheck(rootExit == 0 && topLevel.isNotEmpty(), "无法只读核验当前 Git 工作树")
            // 不能把源码副本或嵌套目录上级工作树的提交当作本次来源。
            if (Path.of(topLevel).toRealPath() != root) null else {
                val (exit, head) = revParse("--verify", "--quiet", "HEAD^{commit}")
                when {
                    exit == 0 && head.matches(Regex("[0-9a-f]{40}|[0-9a-f]{64}")) -> head
                    exit == 1 && head.isEmpty() -> null
                    else -> throw GradleException("无法只读核验当前 Git 来源")
                }
            }
        } else null
        if (expected != null) candidateCheck(commit != null && commit == expected, "托管候选的实际检出提交不匹配")
        return commit
    }
}

internal data class CandidateGateToolchain(
    val gradleHome: Path,
    val javaHome: Path,
    val javaVersion: String,
    val inputs: Map<String, FileDigest>,
) {
    val command: Path get() = gradleHome.resolve("bin/gradle")

    companion object {
        fun capture(gradleHome: Path, javaHome: Path): CandidateGateToolchain {
            candidateCheck(GradleVersion.current().version == CANDIDATE_GRADLE_VERSION, "候选核验需要固定安装的 Gradle 9.9.1")
            candidateCheck(Runtime.version().feature() == 17, "候选核验需要 Java 17 宿主")
            CandidateGatePaths.directory(gradleHome)
            CandidateGatePaths.directory(javaHome)
            val inputs = sortedMapOf<String, FileDigest>()
            val release = CandidateGatePaths.regular(javaHome.resolve("release"))
            val properties = Properties().apply { ByteArrayInputStream(CandidateFiles.read(release, 8192)).use(::load) }
            val javaVersion = properties.getProperty("JAVA_VERSION")?.removeSurrounding("\"").orEmpty()
            candidateCheck(javaVersion.matches(Regex("17([.+_-][^\\s\"]*)?")), "候选核验需要本地 Java 17 JDK")
            candidateCheck(Files.isExecutable(CandidateGatePaths.regular(gradleHome.resolve("bin/gradle"))), "已安装的 Gradle 不可执行")
            candidateCheck(Files.isExecutable(CandidateGatePaths.regular(javaHome.resolve("bin/java"))), "本地 Java 不可执行")
            candidateCheck(Files.isExecutable(CandidateGatePaths.regular(javaHome.resolve("bin/javac"))), "本地 JDK 缺少 javac")
            for (directory in listOf("bin", "lib", "init.d")) {
                val inventory = CandidateGatePaths.fileInventory(gradleHome.resolve(directory))
                if (directory == "init.d") candidateCheck(inventory.keys == setOf("readme.txt"), "Gradle 安装不能含初始化脚本")
                inventory.forEach { (path, digest) -> inputs["gradle/$directory/$path"] = digest }
            }
            for (name in listOf("release", "bin/java", "bin/javac", "lib/modules", "lib/server/libjvm.so")) {
                val maximum = if (name == "lib/modules") 256L * 1024 * 1024 else CandidateFiles.MAX_FILE_BYTES
                inputs["jdk/$name"] = CandidateFiles.sha256(CandidateGatePaths.regular(javaHome.resolve(name)), maximum)
            }
            return CandidateGateToolchain(gradleHome, javaHome, javaVersion, inputs)
        }
    }
}
