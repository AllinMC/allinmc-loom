# 运维手册：AllinMC Loom

> AllinMC Loom 是 Gradle 插件，不是常驻服务。本文覆盖本地开发、缓存、锁文件和构件的操作边界；维护与发行门禁见[贡献指南](../CONTRIBUTING.md#5-测试与质量)。

## 1. 部署

当前没有可部署的运行时服务。插件的交付形式是 Gradle 插件构件；[README 快速开始](../README.md#快速开始)提供本地开发与 Maven 候选入口。候选安装不等同于正式发行。

仓库另提供与候选验证完全分离的远程 Maven 发布接线 `publishRemote`，把 `cn.allinmc:api-model`、`cn.allinmc:engine`、`cn.allinmc:allinmc-loom`（含插件 marker）发布到 WCPE Nexus。它默认关闭，只在同时满足下列条件时才注册写仓任务：

- 显式传 `-PloomRemotePublish=true`；
- 提供 `-PwcpeUsername` 与 `-PwcpePassword`（CI 可经 `ORG_GRADLE_PROJECT_` 环境变量注入）；任一缺失即在配置期失败，不会静默跳过；
- 不与 `-PloomMavenCandidateId` 候选模式同时启用（候选只写本地 `file:` 仓）。

版本默认取根 `VERSION` 文件；快照或预览可用 `-PloomRemoteVersion=<版本>` 覆盖，不改仓库内文件。版本以 `-SNAPSHOT` 结尾发布到 `https://repo.wcpe.top/repository/maven-snapshots/`，其余一律发布到 `https://repo.wcpe.top/repository/maven-releases/`；两个地址可分别用 `-PwcpeSnapshotMavenUrl` / `-PwcpeReleaseMavenUrl` 覆盖。示例：`./gradlew publishRemote -PloomRemotePublish=true -PwcpeUsername=… -PwcpePassword=…`。本接线的存在不代表已正式发版。

仓库开发与验收命令须在[含实现的完整检出](../CONTRIBUTING.md#实现与证据定位)中执行；面向消费项目的任务在已应用插件且具备相应输入的项目中执行。

初始化与开发前置：

1. 使用仓库自带的 Gradle Wrapper（`./gradlew` 或 `gradlew.bat`），由 Wrapper 配置 `gradle/wrapper/gradle-wrapper.properties` 固定 Gradle `9.9.1`；JDK 17 是仓库开发基线。见 [ADR-011](adr/decision-register.md#adr-011-phase-0-构建基线与模块边界)与 [ADR-012](adr/decision-register.md#adr-012-isolated-projects-下的模块本地配置)，不宣称最低版本或完整兼容范围。固定 Fabric 目标的[正式编译](specs/compile-remap-package.md)和[独立 Linux 服务端验证](specs/linux-server-smoke.md)分别使用 Java 21 编译工具链和 Java 21 运行时，不改变仓库开发基线。
2. 使用离线 fixture 映射锁时，按下文准备匹配的版本数据库快照、fixture 目录表和项目锁。正式 Fabric 来源采用[独立 v2 映射锁](API.md#fr-27-fabricbuild-与-fabric-任务)，仍须在线，`--offline` 失败。可选的 WCPE client JAR 只读复用不改变这一边界。
3. 通过 Gradle 任务执行构建；不要在配置阶段下载、解压、反编译或启动外部进程。
4. 用 [`loomPlan` 的 JSON 计划](API.md#loomplan)查看 fixture 目标、跳过原因与诊断；查看 [Fabric 构件发布](API.md#fr-33-发布编排)的本次调用清单和 sidecar。`COMMITTED` 只证明构件发布；[Linux 服务端验证](specs/fabric-target.md#816-fr-34-linux-服务端验证入口)为独立显式入口，按单独运行报告判定。

## 2. 升级

- 升级插件前先查看 `CHANGELOG.md`、PRD、架构文档和相关 ADR。
- Gradle Wrapper 或 JDK 基线若需调整，按 [ADR-011](adr/decision-register.md#adr-011-phase-0-构建基线与模块边界)用 TestKit 矩阵核验，不从单次本地成功推断最低版本。
- 版本数据库、映射和 Loader 更新必须通过显式锁更新操作，并记录来源、上游版本和校验和。
- 升级后至少运行插件验证、单元测试、TestKit、配置缓存复用和 Isolated Projects 烟囱测试（若该 Gradle 版本支持）。

### 离线映射锁：首次启用与故障处置

1. **迁移旧项目**：无锁且未声明 fixture 时，`loomValidate` 仍只校验 DSL，不要求数据库文件。按 [API 示例](API.md#离线-fixturecatalog-示例fr-16) 配好本地输入后，若尚无锁，验证会报 `AICL-LOCK-MISSING`，不会代建。显式运行 `./gradlew --offline loomUpdateLock`，检查生成的 `gradle/allinmc-loom.lock` 并连同匹配输入保留。
2. **日常检查**：运行 `./gradlew --offline loomValidate`。有锁但缺目录表是输入错误；新增更高优先级候选不会触发改选。确认要接受新的快照、来源或映射后，才显式更新再验证。两任务显式同次调用时先更新后验证；单独验证不触发更新。
3. **并发冲突**：`AICL-LOCK-CONFLICT` 表示未取得项目发布保护，或其他写者已将锁改成不同内容。等待对方结束，检查现有锁与输入差异，再决定是否重试；不要删除保护文件或强制覆盖。如果已发布的正是期望字节，则无需再写。
4. **失败恢复**：任一目标失败、旧锁损坏、版本未知、路径不安全或文件系统不支持安全发布，均不覆盖原锁。保留现场，记录错误码、`fieldPath` 及相关 `recordId`。输入问题先修输入；旧锁损坏时从可信备份恢复匹配的锁、数据库和目录表，再只读验证。不要手改摘要、先删旧锁或改用非原子复制。

### 从 WCPE Loom 迁移：检查原始 client 缓存

1. 先按[正式 Fabric API](API.md#fr-27-fabricbuild-与-fabric-任务)配置精确目标和 v2 映射锁。旧 WCPE 工程的 Yarn、专用依赖配置和 `remapJar` 等入口不会随缓存兼容而迁移。把源码改为 `official`，并重新核对 Loader、依赖、公共模块与共享源码的接线。
2. 只检查已有缓存根下的 `1.21.11/minecraft-client.jar`：其他版本、合并件或重映射件都不能替代。用 `./gradlew loomBuildFabric -PloomWcpeCacheReuse=true --info` 查看 `AICL-FABRIC-WCPE-CACHE-HIT` 或 `AICL-FABRIC-WCPE-CACHE-MISS`。默认根随本次 Gradle User Home（含 `--gradle-user-home`）；已有自定义根继续通过 `systemProp.fabric.loom.cache.dir` 指定绝对目录。
3. 回退或排查时，移除 `-PloomWcpeCacheReuse=true`，无需删除旧缓存或修改锁。仅在官方元数据和 v2 核验通过后才尝试缓存；路径缺失、文件不安全或字节不匹配会回到官方下载。请使用受信目录。从选定根到版本目录都须归当前用户所有、且组与其他用户不可写。共享 Gradle User Home 若允许组写入会回退；需要复用时可指定符合条件的已有用户私有缓存，不必修改共享权限。不要为了绕过校验重命名其他版本的文件。

## 3. 数据备份与恢复

项目不维护数据库。需要保留的构建输入和证据包括：

- 版本数据库快照及其校验和/来源。
- 项目使用的 `gradle/allinmc-loom.lock`（v1 fixture）或 `gradle/allinmc-loom.fabric-mapping.lock`（独立 v2 正式来源）。
- 不可变构件、调用清单和本次任务实际生成的计划、sidecar 或运行报告。
- CI 产物与发布校验信息。

备份应使用不可变对象或带校验和的归档；恢复后重新校验快照、锁文件和构件，不得直接信任路径名。

### 恢复演练

按实际模式复验：离线 fixture 从匹配快照恢复；正式 Fabric 来源仍在线重放。校验和不匹配时拒绝使用，调用工作区损坏时不应影响其他调用；本地缓存或旧 `COMMITTED` 不能替代正式来源校验。

## 4. 回滚

- 插件版本回滚使用上一已验证版本和对应锁文件/数据库快照。
- 不覆盖已经发布的不可变对象；问题修复发布新版本或新对象。
- 若发现架构决策需要改变，按 `CONTRIBUTING.md` 追加 ADR 取代旧决策，不直接编辑已接受决策正文。
- 回滚只清理当前调用拥有的工作区和清单，不删除其他调用或共享不可变对象。

## 5. 排障

| 现象 | 排查路径 | 处置 |
|---|---|---|
| fixture 目标被跳过 | 查看 [`loomPlan`](API.md#loomplan) 的目标与诊断码 | 核对 fixture 中的目标、数据库、Loader、Java 角色和后端能力，不宣称真实目标受支持 |
| 映射解析失败 | 查看映射候选、锁文件、来源和校验和 | 通过显式锁更新操作更新，不在普通构建中静默漂移 |
| 配置缓存失效 | 查看 Gradle 配置缓存问题报告 | 检查任务是否捕获 Project/Task、是否在配置阶段做网络或大型 IO |
| 并发构件冲突 | 查看调用 ID、工作区、清单和对象校验和 | 确认每次调用目录唯一；禁止通过增加全局锁掩盖路径错误 |
| 后端能力缺失 | 查看稳定错误码和后端能力报告 | 使用支持矩阵中的目标，或补充经验证的后端实现 |
| 构件校验失败 | 比对格式、大小、SHA-256 和来源 | 丢弃当前调用的暂存输出并重新构建，禁止覆盖已发布对象 |
