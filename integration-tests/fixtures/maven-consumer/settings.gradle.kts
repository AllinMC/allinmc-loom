pluginManagement {
    fun localRepository(property: String) = java.io.File(providers.gradleProperty(property).get()).let { directory ->
        if (!directory.isAbsolute || !directory.isDirectory || directory.canonicalFile != directory) {
            throw GradleException("消费输入必须是无符号链接的本地绝对目录：$property")
        }
        directory.toURI()
    }

    val candidate = localRepository("loomCandidateRepository")
    val external = localRepository("loomExternalRepository")
    if (candidate == external) {
        throw GradleException("候选仓与普通依赖仓必须独立")
    }
    repositories {
        exclusiveContent {
            forRepository {
                maven {
                    name = "loomCandidate"
                    url = candidate
                    metadataSources {
                        gradleMetadata()
                        mavenPom()
                    }
                }
            }
            filter {
                includeGroup("cn.allinmc")
                includeGroup("cn.allinmc.loom")
            }
        }
        maven {
            name = "verifiedRuntimeDependencies"
            url = external
            content {
                excludeGroup("cn.allinmc")
                excludeGroup("cn.allinmc.loom")
            }
            metadataSources {
                gradleMetadata()
                mavenPom()
            }
        }
    }
}

// 夹具只解析插件及其运行依赖，不允许项目另加解析仓。
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
}

rootProject.name = "loom-maven-candidate-consumer"
