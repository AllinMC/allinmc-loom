import com.diffplug.gradle.spotless.SpotlessExtension
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.plugins.quality.CheckstyleExtension
import org.gradle.language.jvm.tasks.ProcessResources

plugins {
    `java-library`
    checkstyle
    id("com.diffplug.spotless")
    id("loom.candidate-library")
}

group = "cn.allinmc"
version = providers.fileContents(layout.projectDirectory.file("../VERSION")).asText.map(String::trim).get()

dependencies {
    api(project(":api-model"))
    implementation("com.networknt:json-schema-validator:1.5.6")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.3")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(17)
}

tasks.named<ProcessResources>("processTestResources") {
    from(layout.projectDirectory.file("../integration-tests/src/test/resources/fixtures/target.schema.json")) {
        into("fixtures")
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    systemProperty("file.encoding", "UTF-8")
}

extensions.configure<JavaPluginExtension> {
    toolchain.languageVersion.set(JavaLanguageVersion.of(17))
    withSourcesJar()
}

tasks.named<Jar>("sourcesJar") {
    include("**/*.java", "META-INF/MANIFEST.MF")
}

extensions.configure<CheckstyleExtension> {
    toolVersion = "10.20.1"
    configFile = layout.projectDirectory.file("../config/checkstyle/checkstyle.xml").asFile
}

extensions.configure<SpotlessExtension> {
    java {
        target("src/**/*.java")
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
    kotlinGradle {
        target("*.gradle.kts")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

description = "AllinMC Loom 纯引擎边界基线"
