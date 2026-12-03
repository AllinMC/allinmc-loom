package cn.allinmc.loom.buildlogic.candidate

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.URI
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

/** 仅持有当前调用的目录身份和实际任务凭证，不从旧文件恢复任何状态。 */
abstract class MavenCandidateSession : BuildService<MavenCandidateSession.Parameters> {
    interface Parameters : BuildServiceParameters {
        val workspace: DirectoryProperty
    }

    data class Evidence(
        val workspace: Path,
        val repository: Path,
        val validationReport: Path,
        val validationReportSha256: String,
        val writerTaskPaths: Set<String>,
    )

    private var candidatesIdentity: DirectoryIdentity? = null
    private var workspaceIdentity: DirectoryIdentity? = null
    private var buildsIdentity: DirectoryIdentity? = null
    private val moduleIdentities = mutableMapOf<String, DirectoryIdentity>()
    private var repositoryIdentity: DirectoryIdentity? = null
    private var validationStarted = false
    private var validation: FileStamp? = null
    private val writersStarted = mutableSetOf<String>()
    private val writers = mutableMapOf<String, FileStamp>()
    private var productionCompleted = false

    private val workspace: Path get() = parameters.workspace.get().asFile.toPath()
    private val repository: Path get() = workspace.resolve("repository")
    private val builds: Path get() = workspace.resolve("builds")
    private val validationReport: Path
        get() = builds.resolve("gradle-plugin").resolve(MavenCandidate.VALIDATION_REPORT)

    @Synchronized
    internal fun claim() {
        val candidates = workspace.parent
        val tmp = candidates.parent
        try {
            checkDirectoryChain(tmp.parent)
            ensureDirectory(tmp)
            ensureDirectory(candidates)
            checkDirectoryChain(candidates)
            val owners = directoryIdentity(candidates)
            createPrivateDirectory(workspace)
            checkDirectoryChain(workspace)
            workspaceIdentity = directoryIdentity(workspace)
            candidatesIdentity = owners
        } catch (failure: FileAlreadyExistsException) {
            throw GradleException("Maven 候选工作区已存在，必须使用新的候选 ID：$workspace", failure)
        } catch (failure: IOException) {
            throw GradleException("无法认领 Maven 候选工作区：$workspace：${failure.message}", failure)
        }
    }

    @Synchronized
    internal fun start() {
        requireWorkspace()
        io("无法启动 Maven 候选工作区", builds) {
            buildsIdentity = createOwnedDirectory(builds)
            MavenCandidate.MODULE_NAMES.forEach { name ->
                moduleIdentities[name] = createOwnedDirectory(builds.resolve(name))
            }
        }
    }

    @Synchronized
    internal fun requireModule(name: String) {
        requireWorkspace()
        requireOwnedDirectory(builds, buildsIdentity ?: throw GradleException("缺少本次 Maven 候选启动凭证。"))
        val identity = moduleIdentities[name] ?: throw GradleException("Maven 候选模块不属于本次调用：$name")
        requireOwnedDirectory(builds.resolve(name), identity)
    }

    @Synchronized
    internal fun beginValidation(path: Path) {
        requireValidationPath(path)
        if (validationStarted) {
            throw GradleException("本次 Maven 候选的严格校验不得重复登记。")
        }
        requireAbsent(path)
        validationStarted = true
    }

    @Synchronized
    internal fun recordValidation(path: Path) {
        requireValidationPath(path)
        if (!validationStarted || validation != null) {
            throw GradleException("本次 Maven 候选的严格校验缺少执行前授权或已登记。")
        }
        val (bytes, stamp) = readStampedFile(path)
        val report = io("无法读取严格插件校验报告", path) {
            ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(bytes)
        }
        if (report == null || !report.isArray || report.size() != 2 || report.any { !it.isArray || it.size() != 0 }) {
            throw GradleException("严格插件校验报告含诊断或形状不符：$path")
        }
        validation = stamp
    }

    @Synchronized
    internal fun authorizeWrite(taskPath: String, destination: URI) {
        requireWorkspace()
        requireValidation()
        val witness = writerWitness(taskPath, destination)
        if (taskPath in writersStarted) {
            throw GradleException("本次 Maven 候选发布任务不得重复申请写入：$taskPath")
        }
        if (repositoryIdentity == null) {
            // 首个真实写任务才排他创建仓库，拒绝已经存在的文件、目录和链接。
            repositoryIdentity = io("Maven 候选发布仓必须由本次调用排他新建", repository) {
                createOwnedDirectory(repository)
            }
        }
        requireRepository()
        requireAbsent(witness)
        writersStarted.add(taskPath)
    }

    @Synchronized
    internal fun recordWrite(taskPath: String, destination: URI) {
        requireWorkspace()
        requireRepository()
        requireValidation()
        val witness = writerWitness(taskPath, destination)
        if (taskPath !in writersStarted || taskPath in writers) {
            throw GradleException("本次 Maven 候选发布任务缺少写前授权或已登记：$taskPath")
        }
        // 每个真实发布委托各自产生一份按坐标区分的 Maven 元数据，不接受共享占位文件。
        writers[taskPath] = readStampedFile(witness).second
    }

    @Synchronized
    internal fun completeProduction() {
        if (productionCompleted) {
            throw GradleException("本次 Maven 候选生产不得重复登记。")
        }
        currentEvidence()
        productionCompleted = true
    }

    /** 门禁只读授权：拒绝缺少真实聚合动作、严格校验或任一发布动作的调用。 */
    @Synchronized
    fun validateEvidence(): Evidence {
        if (!productionCompleted) {
            throw GradleException("缺少本次 :publishMavenCandidate 实际完成凭证。")
        }
        return currentEvidence()
    }

    private fun currentEvidence(): Evidence {
        requireWorkspace()
        val report = requireValidation()
        val missing = MavenCandidate.WRITER_WITNESSES.keys - writers.keys
        if (missing.isNotEmpty()) {
            throw GradleException("缺少本次真实 Maven 候选发布任务完成凭证：${missing.joinToString()}")
        }
        requireRepository()
        for (module in MavenCandidate.MODULE_NAMES) {
            requireModule(module)
        }
        for ((taskPath, stamp) in writers) {
            val witness = repository.resolve(MavenCandidate.WRITER_WITNESSES.getValue(taskPath))
            if (readStampedFile(witness).second != stamp) {
                throw GradleException("Maven 候选发布任务的元数据归属或 SHA-256 已改变：$taskPath")
            }
        }
        return Evidence(workspace, repository, validationReport, report.sha256, writers.keys.toSet())
    }

    private fun requireWorkspace() {
        val identity = workspaceIdentity ?: throw GradleException("缺少本次 Maven 候选工作区认领，禁止生成候选输出。")
        val parent = candidatesIdentity ?: throw GradleException("缺少本次 Maven 候选父目录身份。")
        requireOwnedDirectory(workspace.parent, parent)
        requireOwnedDirectory(workspace, identity)
    }

    private fun requireRepository() {
        val identity = repositoryIdentity ?: throw GradleException("缺少本次 Maven 候选发布仓认领，禁止使用候选仓。")
        requireOwnedDirectory(repository, identity)
    }

    private fun requireValidationPath(actual: Path) {
        requireModule("gradle-plugin")
        if (actual != validationReport) {
            throw GradleException("严格插件校验报告不在本次 Maven 候选工作区：$actual")
        }
    }

    private fun requireValidation(): FileStamp {
        val recorded = validation ?: throw GradleException(
            "缺少本次 ${MavenCandidate.VALIDATE_TASK_PATH} 严格校验成功凭证，禁止写入 Maven 候选仓。",
        )
        requireValidationPath(validationReport)
        if (readStampedFile(validationReport).second != recorded) {
            throw GradleException("本次严格插件校验报告的归属或 SHA-256 已改变：$validationReport")
        }
        return recorded
    }

    private fun writerWitness(taskPath: String, destination: URI): Path {
        val relative = MavenCandidate.WRITER_WITNESSES[taskPath]
            ?: throw GradleException("不是受认可的 Maven 候选发布任务：$taskPath")
        if (destination.scheme != "file" || localPath(destination) != repository) {
            throw GradleException("发布仓 URI 不匹配本次 Maven 候选的本地仓目录：$destination")
        }
        return repository.resolve(relative)
    }

    private data class DirectoryIdentity(val key: Any)

    private data class FileStamp(val key: Any, val modified: FileTime, val size: Long, val sha256: String)

    private companion object {
        const val MAX_WITNESS_BYTES = 128 * 1024

        fun localPath(uri: URI): Path = try {
            Path.of(uri)
        } catch (failure: IllegalArgumentException) {
            throw GradleException("发布仓必须是无主机、查询或片段的本地文件 URI：$uri", failure)
        }

        fun ensureDirectory(path: Path) {
            try {
                Files.createDirectory(path)
            } catch (_: FileAlreadyExistsException) {
                // 不同候选可以共享固定父目录，但不得沿用链接或非目录。
                plainDirectory(path)
            }
        }

        fun createPrivateDirectory(path: Path) {
            if (Files.getFileStore(path.parent).supportsFileAttributeView(PosixFileAttributeView::class.java)) {
                Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
            } else {
                Files.createDirectory(path)
            }
        }

        fun createOwnedDirectory(path: Path): DirectoryIdentity {
            createPrivateDirectory(path)
            return directoryIdentity(path)
        }

        fun requireOwnedDirectory(path: Path, expected: DirectoryIdentity) = io("Maven 候选目录归属复核失败", path) {
            checkDirectoryChain(path)
            if (directoryIdentity(path) != expected) {
                throw IOException("目录不属于本次候选调用")
            }
        }

        fun checkDirectoryChain(path: Path, allowMissing: Boolean = false) {
            var current = path.root ?: throw IOException("Maven 候选要求绝对路径：$path")
            plainDirectory(current)
            for (segment in path) {
                current = current.resolve(segment)
                try {
                    plainDirectory(current)
                } catch (failure: NoSuchFileException) {
                    if (allowMissing) return
                    throw failure
                }
            }
        }

        // 部分 JVM 会把创建时间回退为修改时间；新增子项不应改变目录身份。
        fun directoryIdentity(path: Path): DirectoryIdentity = DirectoryIdentity(fileKey(path, plainDirectory(path)))

        fun fileKey(path: Path, attributes: BasicFileAttributes): Any =
            attributes.fileKey() ?: throw IOException("文件系统不提供可复核的文件身份：$path")

        fun plainDirectory(path: Path): BasicFileAttributes {
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attributes.isDirectory || attributes.isSymbolicLink || attributes.isOther) {
                throw IOException("路径分段是符号链接或不是常规目录：$path")
            }
            return attributes
        }

        fun requireAbsent(path: Path) = io("Maven 候选执行前不能存在旧凭证", path) {
            checkDirectoryChain(path.parent, allowMissing = true)
            try {
                Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return@io
            }
            throw FileAlreadyExistsException(path.toString())
        }

        fun readStampedFile(path: Path): Pair<ByteArray, FileStamp> = io("无法复核本次 Maven 候选凭证", path) {
            checkDirectoryChain(path.parent)
            val before = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!before.isRegularFile || before.isSymbolicLink || before.size() !in 1L..MAX_WITNESS_BYTES.toLong()) {
                throw IOException("凭证不是预期大小的常规文件")
            }
            val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(MAX_WITNESS_BYTES + 1) }
            checkDirectoryChain(path.parent)
            val after = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            val witnessKey = fileKey(path, before)
            if (!after.isRegularFile || witnessKey != fileKey(path, after) || before.size() != bytes.size.toLong() ||
                after.size() != before.size() || after.lastModifiedTime() != before.lastModifiedTime()
            ) {
                throw IOException("读取时凭证文件已改变")
            }
            val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
            bytes to FileStamp(witnessKey, before.lastModifiedTime(), before.size(), sha)
        }

        inline fun <T> io(message: String, path: Path, block: () -> T): T = try {
            block()
        } catch (failure: IOException) {
            throw GradleException("$message：$path：${failure.message}", failure)
        }
    }
}
