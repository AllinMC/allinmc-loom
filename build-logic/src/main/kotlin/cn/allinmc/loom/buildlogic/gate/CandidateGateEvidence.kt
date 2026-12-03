package cn.allinmc.loom.buildlogic.gate

import cn.allinmc.loom.buildlogic.isAsciiAlphanumeric
import cn.allinmc.loom.buildlogic.isAsciiLetter
import cn.allinmc.loom.buildlogic.isCandidateId
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import org.gradle.api.GradleException
import org.gradle.process.ExecOperations
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE

internal object CandidateGateJson {
    private val mapper = ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)

    fun bytes(value: Any): ByteArray = mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(value) + byteArrayOf(10)

    fun read(bytes: ByteArray): JsonNode = CandidateFiles.json(bytes)

    fun tree(value: Any): JsonNode = mapper.valueToTree(value)
}

internal data class CandidateGateExecResult(val exit: Int, val output: String)

internal class CandidateGateEvidence private constructor(
    val root: Path,
    val candidateId: String,
    val work: Path,
    private val owner: Any,
) {
    private val records = sortedMapOf<String, FileDigest>()
    private val directories = mutableMapOf<Path, Any>()
    val index: Path get() = work.resolve("index.json")
    val candidate: Path get() = root.resolve(".tmp/maven-candidates").resolve(candidateId)
    val indexRelative: String get() = CandidateGatePaths.relative(root, index)

    @Volatile
    var stage = "检查核验入口"

    private var finished = false

    fun requireOwner() {
        CandidateGatePaths.directory(work)
        candidateCheck(CandidateGatePaths.key(work) == owner, "本轮候选证据目录已被替换")
        for ((path, key) in directories) {
            CandidateGatePaths.directory(path)
            candidateCheck(CandidateGatePaths.key(path) == key, "本轮消费者目录已被替换：${work.relativize(path)}")
        }
    }

    fun directory(path: Path): Path {
        requireOwner()
        candidateCheck(path.startsWith(work) && path != work && path.normalize() == path, "核验目录偏离本轮证据工作区")
        CandidateGatePaths.createPrivateDirectory(path)
        directories[path] = CandidateGatePaths.key(path)
        return path
    }

    fun write(name: String, data: ByteArray) {
        requireOwner()
        candidateCheck(
            name.isNotEmpty() && name.first().isAsciiLetter() && name.all { it.isAsciiAlphanumeric() || it == '.' || it == '-' } && name !in records,
            "候选证据名称非法或重复",
        )
        writeNew(work.resolve(name), data)
        records[name] = FileDigest(data.size.toLong(), CandidateFiles.sha256(data))
    }

    fun json(name: String, value: Any) = write(name, CandidateGateJson.bytes(value))

    fun run(exec: ExecOperations, phase: String, command: List<String>, cwd: Path, environment: Map<String, String>): CandidateGateExecResult {
        json("$phase-command.json", mapOf("argv" to command, "cwd" to cwd.toString()))
        val log = work.resolve("$phase.log")
        val code = try {
            Files.newOutputStream(log, WRITE, CREATE_NEW).use { stream ->
                exec.exec {
                    commandLine(command)
                    workingDir(cwd)
                    // 整体替换环境，不继承宿主缓存、代理、凭据或 JVM 注入项，环境也不进入证据。
                    setEnvironment(environment)
                    standardInput = ByteArrayInputStream(byteArrayOf())
                    standardOutput = stream
                    errorOutput = stream
                    isIgnoreExitValue = true
                }.exitValue
            }
        } catch (error: Exception) {
            if (CandidateGatePaths.exists(log)) records["$phase.log"] = CandidateFiles.sha256(log)
            json("$phase-exit.json", mapOf("exitCode" to null, "status" to "无法获得子进程退出码"))
            throw GradleException("无法执行独立消费者步骤 $phase，详见私有证据", error)
        }
        records["$phase.log"] = CandidateFiles.sha256(log)
        json("$phase-exit.json", mapOf("exitCode" to code))
        val bytes = CandidateFiles.read(log, 8L * 1024 * 1024)
        candidateCheck(FileDigest(bytes.size.toLong(), CandidateFiles.sha256(bytes)) == records["$phase.log"], "子进程日志已改变")
        return CandidateGateExecResult(code, bytes.toString(Charsets.UTF_8))
    }

    fun finish(completed: Path, recheck: () -> Unit) {
        requireOwner()
        candidateCheck(completed == candidate.resolve("COMPLETED"), "完成标记偏离本轮候选工作区")
        for (required in requiredEvidence) candidateCheck(required in records, "缺少待登记的候选证据：$required")
        for ((name, digest) in records) {
            candidateCheck(CandidateFiles.sha256(CandidateGatePaths.regular(work.resolve(name))) == digest, "本轮证据在登记前改变：$name")
        }
        val indexBytes = CandidateGateJson.bytes(indexFields("通过") + ("summary" to "summary.json"))
        writeNew(index, indexBytes)
        recheck()
        val indexDigest = CandidateFiles.sha256(CandidateGatePaths.regular(index))
        candidateCheck(indexDigest == FileDigest(indexBytes.size.toLong(), CandidateFiles.sha256(indexBytes)), "本轮索引在完成前改变")
        writeNew(completed, CandidateGateJson.bytes(mapOf(
            "candidateId" to candidateId, "index" to indexRelative, "indexSha256" to indexDigest.sha256,
        )))
        finished = true
    }

    fun failure(reason: String) {
        if (finished) return
        requireOwner()
        val failure = indexFields("未通过") + ("reason" to reason)
        val report = if (CandidateGatePaths.exists(index)) work.resolve("failure.json") else index
        writeNew(report, CandidateGateJson.bytes(failure))
        finished = true
    }

    private fun indexFields(status: String): Map<String, Any> = mapOf(
        "candidateId" to candidateId,
        "candidate" to CandidateGatePaths.relative(root, candidate),
        "stage" to stage,
        "status" to status,
        "evidence" to records.toMap(),
    )

    companion object {
        private val phases = setOf("toolchain", "negative", "first", "second")
        private val requiredEvidence = setOf(
            "source-inputs.json", "external-inputs.json", "toolchain-inputs.json", "strict-validation.json",
            "producer-evidence.json", "artifact-integrity.json", "repository-before.json", "repository-after.json",
            "first-summary.json", "second-summary.json", "summary.json",
        ) + phases.flatMap { listOf("$it-command.json", "$it-exit.json", "$it.log") }

        fun claim(root: Path, id: String): CandidateGateEvidence {
            candidateCheck(
                id.isCandidateId(),
                "需要合法且未认领的 -PloomMavenCandidateId",
            )
            CandidateGatePaths.directory(root)
            val tmp = CandidateGatePaths.ensurePrivateDirectory(root.resolve(".tmp"))
            val productionParent = tmp.resolve("maven-candidates")
            if (CandidateGatePaths.exists(productionParent)) CandidateGatePaths.directory(productionParent)
            candidateCheck(!CandidateGatePaths.exists(productionParent.resolve(id)), "本轮 ID 的生产工作区已存在，拒绝重用")
            val parent = CandidateGatePaths.ensurePrivateDirectory(tmp.resolve("maven-candidate-verifications"))
            val work = CandidateGatePaths.createPrivateDirectory(parent.resolve(id))
            return CandidateGateEvidence(root, id, work, CandidateGatePaths.key(work))
        }

        fun writeNew(path: Path, data: ByteArray) {
            CandidateGatePaths.directory(path.parent)
            Files.write(path, data, WRITE, CREATE_NEW)
        }
    }
}