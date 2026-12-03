package cn.allinmc.loom.buildlogic.gate

import cn.allinmc.loom.buildlogic.gate.artifact.CandidateArtifacts
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CandidateArtifactsTest {
    @TempDir
    lateinit var temp: Path

    @Test
    @DisplayName("核验 Gradle 生成形状的 POM 与全部 85 个仓文件，仅返回 13 件版本制品")
    fun verifiesExactMavenRepository() {
        val fixture = Fixture(temp)
        val verified = fixture.verify()
        assertEquals(4, verified.keys.count { it.endsWith(".pom") }, "应包含三个模块和 marker 的 POM")
        assertEquals(3, verified.keys.count { it.endsWith(".module") }, "应包含三个模块元数据")
        assertEquals(6, verified.keys.count { it.endsWith(".jar") }, "应包含主和源码 JAR 各三件")
        val jar = "cn/allinmc/engine/0.1.0/engine-0.1.0.jar"
        val data = Files.readAllBytes(fixture.repository.resolve(jar))
        assertEquals(FileDigest(data.size.toLong(), hash("sha256", data)), verified[jar], "应返回实际制品大小与 SHA-256")
    }

    @Test
    @DisplayName("改写仓制品而不改同次生产结果，即便边车正确也拒绝")
    fun rejectsArtifactDifferentFromProducer() {
        val fixture = Fixture(temp)
        fixture.editEnginePom(producer = false) { "$it\n" }
        rejects("同次生产输出") { fixture.verify() }
    }

    @Test
    @DisplayName("真实形状的 POM 拒绝改变依赖 scope 或嵌入额外 Maven 配置")
    fun rejectsScopeAndAdditionalPomConfiguration() {
        val fixture = Fixture(temp)
        val original = fixture.enginePom()
        fixture.editEnginePom { it.replace("<scope>compile</scope>", "<scope>provided</scope>") }
        rejects("POM 依赖或作用域") { fixture.verify() }
        fixture.editEnginePom { original.replace("</project>", "<repositories/></project>") }
        rejects("POM 含发行白名单") { fixture.verify() }
    }

    @Test
    @DisplayName("模块格式拒绝不正确的依赖和文件摘要，即使候选与生产元数据同步篡改")
    fun rejectsModuleVariantDependencyAndDigestDrift() {
        val fixture = Fixture(temp)
        val original = fixture.engineModule()
        fixture.editEngineModule { it.replaceFirst("\"requires\":\"0.1.0\"", "\"requires\":\"0.2.0\"") }
        rejects("变体依赖") { fixture.verify() }
        fixture.editEngineModule { original.replaceFirst(Regex("\"sha256\":\"[0-9a-f]{64}\""), "\"sha256\":\"bad\"") }
        rejects("变体制品") { fixture.verify() }
    }

    @Test
    @DisplayName("仓库拒绝额外的目录、错误的边车和不唯一的版本元数据")
    fun rejectsUnexpectedDirectoriesAndMetadata() {
        val fixture = Fixture(temp)
        val empty = Files.createDirectory(fixture.repository.resolve("extra"))
        rejects("85 件白名单") { fixture.verify() }
        Files.delete(empty)
        val sidecar = fixture.repository.resolve("cn/allinmc/engine/maven-metadata.xml.sha256")
        val original = Files.readAllBytes(sidecar)
        Files.writeString(sidecar, "a".repeat(64))
        rejects("边车") { fixture.verify() }
        Files.write(sidecar, original)
        fixture.editEngineMetadata { it.replace("</versions>", "<version>0.2.0</version></versions>") }
        rejects("本次版本") { fixture.verify() }
    }

    @Test
    @DisplayName("引擎主 JAR 根目录只允许精确的 Schema 文件，内容以源码资源字节为准")
    fun verifiesEngineSchemaAndSourceJarBoundary() {
        val fixture = Fixture(temp)
        assertEquals(13, fixture.verify().size)
        val schema = fixture.source.resolve("engine/src/main/resources/allinmc-path.schema.json")
        val original = Files.readAllBytes(schema)
        Files.writeString(schema, "[]")
        rejects("allinmc-path.schema.json") { fixture.verify() }
        Files.write(schema, original)
        fixture.rewriteEngineJar(sources = false) { it["unknown.schema.json"] = original }
        rejects("不属于本模块源码") { fixture.verify() }
        fixture.rewriteEngineJar(sources = false) { it["nested/allinmc-path.schema.json"] = it.remove("allinmc-path.schema.json")!! }
        rejects("必需资源") { fixture.verify() }
        fixture.rewriteEngineJar(sources = false) {}
        fixture.rewriteEngineJar(sources = true) { it["allinmc-path.schema.json"] = original }
        rejects("源码 JAR") { fixture.verify() }
    }

    @Test
    @DisplayName("主 JAR 拒绝非 Java 17 类和不匹配的插件描述符")
    fun rejectsWrongClassVersionAndDescriptor() {
        val fixture = Fixture(temp)
        val entry = "cn/allinmc/loom/gradle/AllinMcLoomPlugin.class"
        fixture.rewritePluginJar { it[entry] = classHeader(62) }
        rejects("Java 17") { fixture.verify() }
        fixture.rewritePluginJar { it.remove(entry) }
        rejects("缺少描述符指定的入口类") { fixture.verify() }
        fixture.rewritePluginJar { it["META-INF/gradle-plugins/cn.allinmc.loom.properties"] = "wrong".toByteArray() }
        rejects("cn.allinmc.loom.properties") { fixture.verify() }
    }

    @Test
    fun `引擎新子包的类必须对应本模块源码的准确目录`() {
        val fixture = Fixture(temp)
        assertEquals(13, fixture.verify().size)
        fixture.rewriteEngineJar(sources = false) {
            it["cn/allinmc/loom/engine/verified/outside/Type.class"] = classHeader(61)
        }
        rejects("不属于本模块源码") { fixture.verify() }
    }

    @Test
    fun `制品版本允许下划线开头和最多一百二十八位`() {
        assertEquals(13, Fixture(temp.resolve("allowed"), "_" + "a".repeat(127)).verify().size)
        for (invalid in listOf("", ".1", "-1", "v/1", "v\\1", "é1", "v".repeat(129))) {
            rejects("安全路径组件") { CandidateArtifacts.verify(temp, temp, invalid) }
        }
    }

    private fun rejects(diagnostic: String, action: () -> Unit) {
        val result = assertThrows(IllegalArgumentException::class.java) { action() }
        assertTrue(result.message.orEmpty().contains(diagnostic), "应从相应制品校验失败：${result.message}")
    }

    private class Fixture(temp: Path, private val version: String = "0.1.0") {
        val source = temp.resolve("source")
        private val workspace = temp.resolve("candidate")
        val repository = workspace.resolve("repository")
        private val license = "模拟的根 MIT 文件字节\n".toByteArray()
        private fun declaration(pub: Publication) = "public final class ${pub.javaPath.substringAfterLast('/')} {}\n".toByteArray()
        private val schemas = listOf("mapping-lock", "fabric-mapping-lock", "build-plan", "planner-input", "artifact-manifest", "allinmc-path")
            .associate { "$it.schema.json" to "{}\n".toByteArray() }
        private val engine = Publication(
            "cn.allinmc", "engine", "engine", "mavenJava", "engine",
            listOf(Dependency("cn.allinmc", "api-model", version, "compile"), Dependency("com.networknt", "json-schema-validator", "1.5.6", "runtime")),
        )
        private val plugin = Publication(
            "cn.allinmc", "allinmc-loom", "gradle-plugin", "pluginMaven", "gradle",
            listOf(Dependency("cn.allinmc", "engine", version, "runtime")),
        )

        init {
            write(source.resolve("LICENSE"), license)
            for ((schema, data) in schemas) write(source.resolve("engine/src/main/resources/$schema"), data)
            val model = Publication("cn.allinmc", "api-model", "api-model", "mavenJava", "model", emptyList())
            val marker = Publication(
                "cn.allinmc.loom", "cn.allinmc.loom.gradle.plugin", "gradle-plugin", "allinMcLoomPluginMarkerMaven", "gradle",
                listOf(Dependency("cn.allinmc", "allinmc-loom", version, null)),
            )
            for (pub in listOf(marker, plugin, engine, model)) {
                writeVersioned(pub, ".pom", pom(pub), producer = true)
                publish(directory(pub).resolve("maven-metadata.xml"), metadata(pub))
                if (!pub.marker) {
                    write(source.resolve("${pub.module}/src/main/java/${pub.javaPath}.java"), declaration(pub))
                    val binaries = listOf(false, true).associateWith { sources ->
                        val suffix = jarSuffix(sources)
                        val data = jar(jarEntries(pub, sources))
                        writeVersioned(pub, suffix, data, producer = true)
                        data
                    }
                    writeVersioned(pub, ".module", module(pub, binaries), producer = true)
                }
            }
        }

        fun verify(): Map<String, FileDigest> = CandidateArtifacts.verify(source, workspace, version)
        fun enginePom(): String = Files.readString(versioned(engine, ".pom"))
        fun engineModule(): String = Files.readString(versioned(engine, ".module"))

        fun editEnginePom(producer: Boolean = true, edit: (String) -> String) =
            writeVersioned(engine, ".pom", edit(enginePom()).toByteArray(), producer)

        fun editEngineModule(edit: (String) -> String) =
            writeVersioned(engine, ".module", edit(engineModule()).toByteArray(), producer = true)

        fun editEngineMetadata(edit: (String) -> String) {
            val path = directory(engine).resolve("maven-metadata.xml")
            publish(path, edit(Files.readString(path)).toByteArray())
        }

        fun rewriteEngineJar(sources: Boolean, edit: (MutableMap<String, ByteArray>) -> Unit) = rewriteJar(engine, sources, edit)
        fun rewritePluginJar(edit: (MutableMap<String, ByteArray>) -> Unit) = rewriteJar(plugin, false, edit)

        private fun rewriteJar(pub: Publication, sources: Boolean, edit: (MutableMap<String, ByteArray>) -> Unit) {
            writeVersioned(pub, jarSuffix(sources), jar(jarEntries(pub, sources).also(edit)), producer = true)
        }

        private fun jarEntries(pub: Publication, sources: Boolean) = linkedMapOf(
            "META-INF/" to byteArrayOf(),
            "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\r\n\r\n".toByteArray(),
            "META-INF/LICENSE" to license,
            (pub.javaPath + if (sources) ".java" else ".class") to if (sources) declaration(pub) else classHeader(61),
        ).apply {
            if (!sources && pub == engine) putAll(schemas)
            if (!sources && pub == plugin) {
                put("META-INF/gradle-plugins/cn.allinmc.loom.properties", "implementation-class=cn.allinmc.loom.gradle.AllinMcLoomPlugin\n".toByteArray())
            }
        }

        private fun directory(pub: Publication): Path = repository.resolve(pub.group.replace('.', '/')).resolve(pub.artifact)
        private fun versioned(pub: Publication, suffix: String): Path = directory(pub).resolve(version).resolve("${pub.artifact}-$version$suffix")

        private fun writeVersioned(pub: Publication, suffix: String, data: ByteArray, producer: Boolean) {
            publish(versioned(pub, suffix), data)
            if (producer) {
                val build = workspace.resolve("builds/${pub.module}")
                val output = when (suffix) {
                    ".pom" -> build.resolve("publications/${pub.publication}/pom-default.xml")
                    ".module" -> build.resolve("publications/${pub.publication}/module.json")
                    else -> build.resolve("libs/${pub.module}-$version$suffix")
                }
                write(output, data)
            }
        }

        private fun publish(path: Path, data: ByteArray) {
            write(path, data)
            for ((algorithm, digest) in hashes(data)) write(path.resolveSibling("${path.fileName}.$algorithm"), "$digest\n".toByteArray())
        }

        private fun pom(pub: Publication): ByteArray = """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd" xmlns="http://maven.apache.org/POM/4.0.0"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              ${if (pub.marker) "" else "<!-- do_not_remove: published-with-gradle-metadata -->"}
              <modelVersion>4.0.0</modelVersion>
              <groupId>${pub.group}</groupId>
              <artifactId>${pub.artifact}</artifactId>
              <version>$version</version>
              ${if (pub.marker) "<packaging>pom</packaging><name>AllinMC Loom</name><description>AllinMC Loom Gradle 插件骨架</description>" else ""}
              <licenses>
                <license><name>MIT License</name><url>https://opensource.org/license/mit</url><distribution>repo</distribution></license>
              </licenses>
              ${if (pub.dependencies.isEmpty()) "" else pub.dependencies.joinToString("\n", "<dependencies>", "</dependencies>") { dependency ->
                  "<dependency><groupId>${dependency.group}</groupId><artifactId>${dependency.artifact}</artifactId>" +
                      "<version>${dependency.version}</version>" + (dependency.scope?.let { "<scope>$it</scope>" } ?: "") + "</dependency>"
              }}
            </project>
        """.trimIndent().trimStart().toByteArray()

        private fun metadata(pub: Publication): ByteArray = """
            <metadata>
              <groupId>${pub.group}</groupId><artifactId>${pub.artifact}</artifactId>
              <versioning><latest>$version</latest><release>$version</release><versions><version>$version</version></versions>
              <lastUpdated>20261123010101</lastUpdated></versioning>
            </metadata>
        """.trimIndent().toByteArray()

        private fun module(pub: Publication, jars: Map<Boolean, ByteArray>): ByteArray {
            val variants = listOf("apiElements", "runtimeElements", "sourcesElements").map { name ->
                val sources = name == "sourcesElements"
                val api = name == "apiElements"
                val filename = "${pub.artifact}-$version${jarSuffix(sources)}"
                val data = jars.getValue(sources)
                val attributes = linkedMapOf<String, Any>(
                    "org.gradle.category" to if (sources) "documentation" else "library",
                    "org.gradle.usage" to if (api) "java-api" else "java-runtime",
                    "org.gradle.dependency.bundling" to "external",
                )
                if (sources) attributes["org.gradle.docstype"] = "sources" else {
                    attributes["org.gradle.jvm.version"] = 17
                    attributes["org.gradle.libraryelements"] = "jar"
                }
                val map = linkedMapOf<String, Any>(
                    "name" to name, "attributes" to attributes,
                    "files" to listOf(mapOf("name" to filename, "url" to filename, "size" to data.size) + hashes(data)),
                )
                val dependencies = if (sources) emptyList() else pub.dependencies.filter { !api || it.scope == "compile" }
                if (dependencies.isNotEmpty()) map["dependencies"] = dependencies.map {
                    mapOf("group" to it.group, "module" to it.artifact, "version" to mapOf("requires" to it.version))
                }
                map
            }
            return ObjectMapper().writeValueAsBytes(mapOf(
                "formatVersion" to "1.1",
                "component" to mapOf("group" to pub.group, "module" to pub.artifact, "version" to version, "attributes" to mapOf("org.gradle.status" to "release")),
                "createdBy" to mapOf("gradle" to mapOf("version" to "9.9.1")),
                "variants" to variants,
            ))
        }

        private fun write(path: Path, data: ByteArray) {
            Files.createDirectories(path.parent)
            Files.write(path, data)
        }
    }

    private data class Dependency(val group: String, val artifact: String, val version: String, val scope: String?)

    private data class Publication(
        val group: String,
        val artifact: String,
        val module: String,
        val publication: String,
        val javaPackage: String,
        val dependencies: List<Dependency>,
    ) {
        val marker: Boolean get() = group == "cn.allinmc.loom"
        val javaPath: String get() = when (module) {
            "gradle-plugin" -> "cn/allinmc/loom/gradle/AllinMcLoomPlugin"
            "engine" -> "cn/allinmc/loom/engine/verified/subpackage/Type"
            else -> "cn/allinmc/loom/$javaPackage/Type"
        }
    }

    private companion object {
        fun jarSuffix(sources: Boolean): String = if (sources) "-sources.jar" else ".jar"
        fun classHeader(major: Int) = byteArrayOf(0xca.toByte(), 0xfe.toByte(), 0xba.toByte(), 0xbe.toByte(), 0, 0, 0, major.toByte())
        fun hash(name: String, data: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance(name).digest(data))
        fun hashes(data: ByteArray) = listOf("md5", "sha1", "sha256", "sha512").associateWith { hash(it, data) }
        fun jar(entries: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zip ->
                for ((name, data) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
    }
}
