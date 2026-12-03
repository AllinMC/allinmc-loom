plugins {
    base
    id("loom.candidate-root")
    id("com.diffplug.spotless") version "8.6.0" apply false
}

group = "cn.allinmc"
version = providers.fileContents(layout.projectDirectory.file("VERSION")).asText.map(String::trim).get()
