plugins {
    id("cn.allinmc.loom") version "@LOOM_CANDIDATE_VERSION@"
}

// 只校验合成记录，不启用真实构建、映射锁更新或服务端任务。
val fixtures = layout.projectDirectory.dir("fixtures")
loom {
    minecraft { version.set("test-minecraft") }
    loaders { fabric() }
    database {
        snapshot.set(fixtures.file("version-database.json"))
        digest.set(fixtures.file("version-database.json.sha256"))
        schema.set(fixtures.file("target.schema.json"))
    }
    fabricBuild {
        enabled.set(false)
        serverSmokeEnabled.set(false)
    }
}
