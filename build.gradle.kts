plugins {
    base
    id("loom.candidate-root")
    id("loom.remote-publish-root")
    id("com.diffplug.spotless") version "8.6.0" apply false
}

group = "cn.allinmc"
// 版本默认取 VERSION 文件。-PloomRemoteVersion 覆盖只在远程发布确已启用时生效，
// 普通/候选构建一律忽略，保证候选门禁核验的 VERSION 字节与产物坐标一致。
version = cn.allinmc.loom.buildlogic.remote.MavenRemotePublish.effectiveVersion(
    providers.fileContents(layout.projectDirectory.file("VERSION")).asText.map(String::trim).get(),
) { name -> providers.gradleProperty(name).orNull }
