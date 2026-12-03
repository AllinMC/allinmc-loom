import com.diffplug.gradle.spotless.SpotlessExtension
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.plugins.quality.CheckstyleExtension

plugins {
    `java-gradle-plugin`
    checkstyle
    id("com.diffplug.spotless")
    id("loom.candidate-plugin-module")
}

group = "cn.allinmc"
version = providers.fileContents(layout.projectDirectory.file("../VERSION")).asText.map(String::trim).get()

val fabricToolchain = configurations.create("fabricToolchain") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    implementation(project(":engine"))
    implementation(gradleApi())
    compileOnly("net.fabricmc:tiny-remapper:0.15.0")
    compileOnly("net.fabricmc:mapping-io:0.7.1")
    add("fabricToolchain", "net.fabricmc:tiny-remapper:0.15.0")
    add("fabricToolchain", "net.fabricmc:mapping-io:0.7.1")
    testImplementation(gradleTestKit())
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.3")
}

gradlePlugin {
    plugins {
        register("allinMcLoom") {
            id = "cn.allinmc.loom"
            implementationClass = "cn.allinmc.loom.gradle.AllinMcLoomPlugin"
            displayName = "AllinMC Loom"
            description = "AllinMC Loom Gradle 插件骨架"
        }
    }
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

description = "AllinMC Loom Gradle 插件适配层"
