import com.diffplug.gradle.spotless.SpotlessExtension
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.plugins.quality.CheckstyleExtension
import org.gradle.language.jvm.tasks.ProcessResources

plugins {
    `java-library`
    `java-test-fixtures`
    checkstyle
    id("com.diffplug.spotless")
}

group = "cn.allinmc"
version = providers.fileContents(layout.projectDirectory.file("../VERSION")).asText.map(String::trim).get()

dependencies {
    testImplementation(gradleTestKit())
    testImplementation("net.fabricmc:tiny-remapper:0.15.0")
    testImplementation("net.fabricmc:mapping-io:0.7.1")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.3")
}

tasks.named<ProcessResources>("processTestResources") {
    dependsOn(":gradle-plugin:pluginUnderTestMetadata")
    from(layout.projectDirectory.dir("../gradle-plugin/build/pluginUnderTestMetadata"))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(17)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    systemProperty("file.encoding", "UTF-8")
}

extensions.configure<JavaPluginExtension> {
    toolchain.languageVersion.set(JavaLanguageVersion.of(17))
    withSourcesJar()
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

description = "AllinMC Loom Gradle TestKit 集成测试"
