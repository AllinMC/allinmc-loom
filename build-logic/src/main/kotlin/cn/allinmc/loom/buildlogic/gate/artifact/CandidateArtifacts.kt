package cn.allinmc.loom.buildlogic.gate.artifact

import cn.allinmc.loom.buildlogic.gate.CandidateFiles
import cn.allinmc.loom.buildlogic.gate.FileDigest
import cn.allinmc.loom.buildlogic.isAsciiAlphanumeric
import cn.allinmc.loom.buildlogic.isMavenVersionChar
import com.fasterxml.jackson.databind.JsonNode
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.file.Path
import javax.xml.XMLConstants
import org.w3c.dom.Element

/** 从同轮候选目录核对发行面；不运行构建、不解析远程依赖，也不写入目录。 */
internal object CandidateArtifacts {
    private const val GROUP = "cn.allinmc"
    private const val PLUGIN_ID = "$GROUP.loom"
    private const val MARKER = "$PLUGIN_ID.gradle.plugin"
    private const val IMPLEMENTATION = "cn.allinmc.loom.gradle.AllinMcLoomPlugin"
    private const val DESCRIPTOR = "META-INF/gradle-plugins/$PLUGIN_ID.properties"
    private const val GRADLE_VERSION = "9.9.1"
    private const val POM_NAMESPACE = "http://maven.apache.org/POM/4.0.0"
    private const val POM_SCHEMA = "$POM_NAMESPACE https://maven.apache.org/xsd/maven-4.0.0.xsd"
    private const val GRADLE_METADATA_COMMENT = "do_not_remove: published-with-gradle-metadata"
    private const val MAX_JAR_BYTES = 32L * 1024 * 1024
    private const val MAX_SOURCE_BYTES = 64L * 1024 * 1024
    private val metadataTime = Regex("[0-9]{14}")
    private val javaDeclaration = Regex(
        "(?m)^(?:public |abstract |final |sealed |non-sealed )*(?:class|interface|enum|record|@interface) ([A-Za-z_][A-Za-z_0-9]*)\\b",
    )
    private val schemas = listOf("mapping-lock", "fabric-mapping-lock", "build-plan", "planner-input", "artifact-manifest", "allinmc-path")
        .map { "$it.schema.json" }
    private val packages = mapOf("api-model" to setOf("api", "model"), "engine" to setOf("engine"), "gradle-plugin" to setOf("gradle"))
    private val jarSuffixes = listOf(".jar", "-sources.jar")
    // MD5 与 SHA-1 仅核对 Maven 生成的边车；信任输出始终采用 SHA-256。
    private val algorithms = mapOf("md5" to "MD5", "sha1" to "SHA-1", "sha256" to "SHA-256", "sha512" to "SHA-512")

    private data class Dependency(val group: String?, val artifact: String?, val version: String?, val scope: String?) {
        fun moduleRow(): JsonNode = CandidateFiles.jsonValue(
            mapOf("group" to group, "module" to artifact, "version" to mapOf("requires" to version)),
        )
    }

    private data class Publication(
        val group: String,
        val artifact: String,
        val module: String,
        val name: String,
        val dependencies: List<Dependency>,
    ) {
        val marker: Boolean get() = artifact == MARKER
        val directory: String get() = "${group.replace('.', '/')}/$artifact"
        fun filename(version: String, suffix: String) = "$artifact-$version$suffix"
        fun path(version: String, suffix: String) = "$directory/$version/${filename(version, suffix)}"
    }

    private data class Payload(val bytes: ByteArray, val hashes: Map<String, String>) {
        fun record() = FileDigest(bytes.size.toLong(), hashes.getValue("sha256"))
        fun fileRow(name: String): Map<String, Any> = mapOf("name" to name, "url" to name, "size" to bytes.size) + hashes
    }

    fun verify(sourceRoot: Path, candidateWorkspace: Path, version: String): Map<String, FileDigest> {
        require(version.length in 1..128 && (version.first().isAsciiAlphanumeric() || version.first() == '_') &&
            version.all(Char::isMavenVersionChar)) { "候选版本不是安全路径组件：$version" }
        val source = CandidateFiles.plainDirectory(sourceRoot)
        val workspace = CandidateFiles.plainDirectory(candidateWorkspace)
        val repository = workspace.resolve("repository")
        val builds = CandidateFiles.plainDirectory(workspace.resolve("builds"))
        val publications = publications(version)
        val before = CandidateFiles.treeEntries(repository)
        verifyRepositoryTree(before, publications, version)
        val license = CandidateFiles.read(source.resolve("LICENSE"), CandidateFiles.MAX_STRUCTURED_BYTES)
        val verified = sortedMapOf<String, FileDigest>()

        fun checkFile(relative: String, producer: Path? = null, limit: Long = CandidateFiles.MAX_STRUCTURED_BYTES): Payload {
            val data = CandidateFiles.read(repository.resolve(CandidateFiles.safeRel(relative)), limit)
            if (producer != null) {
                require(data.contentEquals(CandidateFiles.read(producer, limit))) {
                    "仓内制品与同次生产输出的字节不一致：$relative"
                }
            }
            val hashes = algorithms.mapValues { (_, algorithm) -> CandidateFiles.hash(data, algorithm) }
            for ((name, expected) in hashes) {
                val sidecar = "$relative.$name"
                val content = CandidateFiles.read(repository.resolve(CandidateFiles.safeRel(sidecar)), expected.length.toLong() + 1)
                require(content.contentEquals(expected.toByteArray()) || content.contentEquals("$expected\n".toByteArray())) {
                    "Maven 边车大小或摘要不符：$sidecar"
                }
            }
            return Payload(data, hashes).also { if (producer != null) verified[relative] = it.record() }
        }

        for (pub in publications) {
            val origin = builds.resolve("${pub.module}/publications/${pub.name}")
            val pom = checkFile(pub.path(version, ".pom"), origin.resolve("pom-default.xml"))
            verifyPom(pom.bytes, pub, version)
            if (!pub.marker) {
                val module = checkFile(pub.path(version, ".module"), origin.resolve("module.json"))
                val sources = javaSources(source, pub.module)
                val jars = jarSuffixes.associate { suffix ->
                    val name = pub.filename(version, suffix)
                    val jar = checkFile(pub.path(version, suffix), builds.resolve("${pub.module}/libs/${pub.module}-$version$suffix"), MAX_JAR_BYTES)
                    verifyJar(jar.bytes, source, pub.module, sources, license, sourceJar = suffix == "-sources.jar")
                    name to jar.fileRow(name)
                }
                verifyModule(module.bytes, pub, version, jars)
            }
            verifyMavenMetadata(checkFile("${pub.directory}/maven-metadata.xml").bytes, pub, version)
        }
        require(verified.size == 13 && CandidateFiles.treeEntries(repository) == before) { "制品核验期间候选仓树身份发生改变" }
        return verified
    }

    private fun publications(version: String): List<Publication> = listOf(
        Publication(PLUGIN_ID, MARKER, "gradle-plugin", "allinMcLoomPluginMarkerMaven", listOf(Dependency(GROUP, "allinmc-loom", version, null))),
        Publication(GROUP, "allinmc-loom", "gradle-plugin", "pluginMaven", listOf(Dependency(GROUP, "engine", version, "runtime"))),
        Publication(
            GROUP, "engine", "engine", "mavenJava",
            listOf(Dependency(GROUP, "api-model", version, "compile"), Dependency("com.networknt", "json-schema-validator", "1.5.6", "runtime")),
        ),
        Publication(GROUP, "api-model", "api-model", "mavenJava", emptyList()),
    )

    private fun verifyRepositoryTree(entries: Map<String, CandidateFiles.Entry>, publications: List<Publication>, version: String) {
        val primary = buildSet {
            for (pub in publications) {
                add(pub.path(version, ".pom"))
                add("${pub.directory}/maven-metadata.xml")
                if (!pub.marker) {
                    add(pub.path(version, ".module"))
                    for (suffix in jarSuffixes) add(pub.path(version, suffix))
                }
            }
        }
        val files = primary.flatMap { name -> listOf(name) + algorithms.keys.map { "$name.$it" } }.toSet()
        val directories = buildSet {
            add(".")
            for (file in files) for (index in file.indices) if (file[index] == '/') add(file.substring(0, index))
        }
        require(files.size == 85 && entries.filterValues { it.regular }.keys == files && entries.filterValues { it.directory }.keys == directories) {
            "候选仓树不是 85 件白名单文件（13 件版本制品、4 件 Maven 元数据、68 件边车）"
        }
    }

    private fun verifyPom(bytes: ByteArray, pub: Publication, version: String) {
        val root = CandidateFiles.xml(bytes)
        val fieldError = "POM 含发行白名单之外的配置：${pub.artifact}"
        require(root.namespaceURI == POM_NAMESPACE && root.localName == "project") { fieldError }
        verifyAttributes(root, fieldError, allowSchema = true)
        val fields = uniqueChildren(
            root, POM_NAMESPACE,
            setOf("modelVersion", "groupId", "artifactId", "version", "packaging", "name", "description", "licenses", "dependencies"),
            fieldError,
        )
        val scalarFields = fields.filterKeys { it !in setOf("licenses", "dependencies") }.mapValues { text(it.value, fieldError) }
        require(
            scalarFields["modelVersion"] == "4.0.0" && scalarFields["groupId"] == pub.group &&
                scalarFields["artifactId"] == pub.artifact && scalarFields["version"] == version,
        ) { "POM 坐标不符：${pub.artifact}" }
        val packaging = scalarFields["packaging"]
        require(if (pub.marker) packaging == "pom" else packaging == null || packaging == "jar") { "POM 封装类型不符：${pub.artifact}" }
        require(bytes.toString(Charsets.UTF_8).contains(GRADLE_METADATA_COMMENT) != pub.marker) {
            "POM 与 Gradle 模块元数据的关联不符：${pub.artifact}"
        }
        val licenseError = "POM 缺少唯一的 MIT 声明：${pub.artifact}"
        val licenses = fields["licenses"]?.let { uniqueChildren(it, POM_NAMESPACE, setOf("license"), licenseError) }.orEmpty()
        require(licenses.keys == setOf("license")) { licenseError }
        val license = uniqueChildren(licenses.getValue("license"), POM_NAMESPACE, setOf("name", "url", "distribution"), licenseError)
            .mapValues { text(it.value, licenseError) }
        require(license == mapOf("name" to "MIT License", "url" to "https://opensource.org/license/mit", "distribution" to "repo")) { licenseError }

        val dependencyError = "POM 依赖含额外设置：${pub.artifact}"
        val actual = fields["dependencies"]?.elements().orEmpty().map { dependency ->
            require(dependency.namespaceURI == POM_NAMESPACE && dependency.localName == "dependency") { dependencyError }
            val child = uniqueChildren(dependency, POM_NAMESPACE, setOf("groupId", "artifactId", "version", "scope"), dependencyError)
                .mapValues { text(it.value, dependencyError) }
            Dependency(child["groupId"], child["artifactId"], child["version"], child["scope"])
        }
        require(actual.size == pub.dependencies.size && actual.toSet() == pub.dependencies.toSet()) { "POM 依赖或作用域不符：${pub.artifact}" }
    }

    private fun verifyModule(bytes: ByteArray, pub: Publication, version: String, jars: Map<String, Map<String, Any>>) {
        val root = CandidateFiles.json(bytes)
        val expectedComponent = mapOf(
            "group" to pub.group, "module" to pub.artifact, "version" to version, "attributes" to mapOf("org.gradle.status" to "release"),
        )
        require(
            root.isObject && root.keys() == setOf("formatVersion", "component", "createdBy", "variants") &&
                root.path("formatVersion").textValue() == "1.1" && root["component"] == CandidateFiles.jsonValue(expectedComponent) &&
                root["createdBy"] == CandidateFiles.jsonValue(mapOf("gradle" to mapOf("version" to GRADLE_VERSION))),
        ) { "模块元数据抬头不符：${pub.artifact}" }
        val variants = root.path("variants")
        require(variants.isArray && variants.size() == 3 && variants.map { it.path("name").textValue() }.toSet() ==
            setOf("apiElements", "runtimeElements", "sourcesElements")) { "模块变体不符：${pub.artifact}" }
        for (row in variants) {
            val name = row.path("name").textValue()
            val sources = name == "sourcesElements"
            val api = name == "apiElements"
            val attributes = mutableMapOf<String, Any>(
                "org.gradle.category" to if (sources) "documentation" else "library",
                "org.gradle.usage" to if (api) "java-api" else "java-runtime",
                "org.gradle.dependency.bundling" to "external",
            )
            if (sources) {
                attributes["org.gradle.docstype"] = "sources"
            } else {
                attributes["org.gradle.jvm.version"] = 17
                attributes["org.gradle.libraryelements"] = "jar"
            }
            val label = "${pub.artifact}/$name"
            require(row.isObject && row.keys().all { it in setOf("name", "attributes", "files", "dependencies") } &&
                row["attributes"] == CandidateFiles.jsonValue(attributes)) { "变体属性不符：$label" }
            val expected = if (sources) emptyList() else pub.dependencies.filter { !api || it.scope == "compile" }.map { it.moduleRow() }
            val dependencies = row.get("dependencies")
            require(dependencies == null || dependencies.isArray) { "变体依赖不符：$label" }
            val rows = dependencies?.toList().orEmpty()
            require(rows.size == expected.size && rows.toSet() == expected.toSet()) { "变体依赖不符：$label" }
            val filename = pub.filename(version, if (sources) "-sources.jar" else ".jar")
            require(row["files"] == CandidateFiles.jsonValue(listOf(jars.getValue(filename)))) { "变体制品文件名、大小或摘要不符：$label" }
        }
    }

    private fun javaSources(source: Path, module: String): Map<String, ByteArray> {
        val directory = source.resolve("$module/src/main/java")
        val entries = CandidateFiles.treeEntries(directory)
        val javaFiles = entries.filter { (name, entry) ->
            entry.regular && name.endsWith(".java") && name.substringAfterLast('/').length > ".java".length
        }
        val prefixes = packages.getValue(module).map { "cn/allinmc/loom/$it/" }
        require(javaFiles.isNotEmpty() && javaFiles.keys.all { name -> prefixes.any { name.startsWith(it) } }) {
            "源文件超出发行包边界：$module"
        }
        var totalBytes = 0L
        val result = javaFiles.mapValues { (name, state) ->
            val bytes = CandidateFiles.read(directory.resolve(CandidateFiles.safeRel(name)), CandidateFiles.MAX_STRUCTURED_BYTES)
            totalBytes += bytes.size
            require(bytes.size.toLong() == state.size && totalBytes <= MAX_SOURCE_BYTES) { "Java 源码长度变动或超过上限：$module/$name" }
            bytes
        }
        require(CandidateFiles.treeEntries(directory) == entries) { "核验期间 Java 源码树发生改变：$module" }
        return result
    }

    private fun verifyJar(bytes: ByteArray, source: Path, module: String, sources: Map<String, ByteArray>, license: ByteArray, sourceJar: Boolean) {
        val resources = mutableMapOf(
            "META-INF/LICENSE" to license,
            "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\r\n\r\n".toByteArray(),
        )
        if (module == "engine" && !sourceJar) {
            for (name in schemas) resources[name] = CandidateFiles.read(source.resolve("engine/src/main/resources/$name"), CandidateFiles.MAX_STRUCTURED_BYTES)
        }
        if (module == "gradle-plugin" && !sourceJar) resources[DESCRIPTOR] = "implementation-class=$IMPLEMENTATION\n".toByteArray()

        val archive = CandidateZip(bytes, module)
        val files = archive.entries.filterNot { it.directory }.mapTo(mutableSetOf()) { it.name }
        val allowedDirectories = buildSet {
            for (name in files) for (index in name.indices) if (name[index] == '/') add(name.substring(0, index + 1))
        }
        require(files.containsAll(resources.keys) && archive.entries.all { !it.directory || it.name in allowedDirectories }) {
            "JAR 目录或必需资源不符：$module"
        }
        val otherFiles = files - resources.keys
        if (module == "gradle-plugin" && !sourceJar) {
            require("${IMPLEMENTATION.replace('.', '/')}.class" in otherFiles) { "插件主 JAR 缺少描述符指定的入口类：$module" }
        }
        if (sourceJar) {
            require(otherFiles == sources.keys) { "源码 JAR 不完全对应本模块的 Java 源码：$module" }
        } else {
            // 允许源文件名对应的类型、内部类及显式声明的包级类型，不允许别的模块或第三方类。
            val declarations = sources.keys.mapTo(mutableSetOf()) { it.removeSuffix(".java") }
            for ((name, payload) in sources) {
                val directory = name.substringBeforeLast('/')
                for (match in javaDeclaration.findAll(utf8(payload, name))) declarations += "$directory/${match.groupValues[1]}"
            }
            require(otherFiles.isNotEmpty() && otherFiles.all { it.endsWith(".class") && it.removeSuffix(".class").substringBefore('$') in declarations }) {
                "主 JAR 含不属于本模块源码的条目：$module"
            }
        }
        for (entry in archive.entries) {
            val payload = archive.read(entry)
            if (entry.directory) continue
            val expected = resources[entry.name] ?: if (sourceJar) sources.getValue(entry.name) else null
            if (expected != null) {
                require(payload.contentEquals(expected)) { "JAR 内容与本轮源码、MIT、描述符或 Schema 不符：$module/${entry.name}" }
            } else {
                require(payload.size >= 8 && payload.copyOf(4).contentEquals(byteArrayOf(0xca.toByte(), 0xfe.toByte(), 0xba.toByte(), 0xbe.toByte())) &&
                    payload[6].toInt() == 0 && payload[7].toInt() == 61) { "JAR 条目不是 Java 17 类：${entry.name}" }
            }
        }
    }

    private fun verifyMavenMetadata(bytes: ByteArray, pub: Publication, version: String) {
        val root = CandidateFiles.xml(bytes)
        val coordinateError = "Maven 仓库元数据坐标不符：${pub.artifact}"
        require(root.namespaceURI == null && root.localName == "metadata") { coordinateError }
        verifyAttributes(root, coordinateError)
        val fields = uniqueChildren(root, null, setOf("groupId", "artifactId", "versioning"), coordinateError)
        require(fields.keys.toList() == listOf("groupId", "artifactId", "versioning") &&
            text(fields.getValue("groupId"), coordinateError) == pub.group && text(fields.getValue("artifactId"), coordinateError) == pub.artifact) {
            coordinateError
        }
        val versionError = "Maven 仓库元数据只应描述本次版本：${pub.artifact}"
        val parts = uniqueChildren(fields.getValue("versioning"), null, setOf("latest", "release", "versions", "lastUpdated"), versionError)
        val versions = parts["versions"]?.let { uniqueChildren(it, null, setOf("version"), versionError) }.orEmpty()
        require(parts["latest"]?.let { text(it, versionError) } == version && parts["release"]?.let { text(it, versionError) } == version &&
            versions["version"]?.let { text(it, versionError) } == version && parts["lastUpdated"]?.let { metadataTime.matches(text(it, versionError)) } == true) {
            versionError
        }
    }

    private fun uniqueChildren(node: Element, namespace: String?, allowed: Set<String>, message: String): Map<String, Element> {
        val result = linkedMapOf<String, Element>()
        for (child in node.elements()) {
            require(child.namespaceURI == namespace && child.localName in allowed && result.put(child.localName, child) == null) { message }
            verifyAttributes(child, message)
        }
        return result
    }

    private fun verifyAttributes(node: Element, message: String, allowSchema: Boolean = false) {
        for (index in 0 until node.attributes.length) {
            val attr = node.attributes.item(index)
            require(attr.namespaceURI == XMLConstants.XMLNS_ATTRIBUTE_NS_URI ||
                (allowSchema && attr.namespaceURI == XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI && attr.localName == "schemaLocation" && attr.nodeValue == POM_SCHEMA)) {
                message
            }
        }
    }

    private fun text(node: Element, message: String): String {
        require(node.elements().isEmpty()) { message }
        return node.textContent
    }

    private fun Element.elements(): List<Element> = buildList {
        for (index in 0 until childNodes.length) (childNodes.item(index) as? Element)?.let { add(it) }
    }

    private fun JsonNode.keys(): Set<String> = fieldNames().asSequence().toSet()

    private fun utf8(bytes: ByteArray, name: String): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (error: CharacterCodingException) {
        throw IllegalArgumentException("Java 源码不是有效的 UTF-8：$name", error)
    }
}
