
# FR-35：Gradle 接线与本地 Maven 候选门禁

> 主需求：[FR-35](../PRD.md#4-功能需求fr)

## 1. 背景与目标

本规格为 FR-35 的实施规格，上游边界见 [phase-8-fabric-target](fabric-target.md)。

## 2. 需求（要什么）

### 范围、依赖与边界

沿用 [Phase 8 正式链](fabric-target.md#814-fr-27-第一正式来源切片)的固定 TaskProvider、托管输入、公共 Worker／Java Toolchains、Configuration Cache 与 Isolated Projects 约束；维护者的候选门禁独立验收插件版本化安装，不以 [FR-34 实机](linux-server-smoke.md)或源码组合替代。依赖根 [`VERSION`](../../VERSION)、已缓存生产工具/依赖、独立的已校验外部 Maven 文件镜像。产出 `cn.allinmc:{allinmc-loom,engine,api-model}` 与 `cn.allinmc.loom:cn.allinmc.loom.gradle.plugin` marker。

只有显式候选入口启用写仓。候选 ID 必须为受限单段名称；写入实现限定的候选根下按调用独占的私有工作区及新建 `file:` 仓（子目录 `repository/`），实际位置按任务日志或 `MavenCandidate` 源码定义查阅。普通构建、运行布局、已有候选和 Maven Local 不变。本门禁不是正式发行或后端支持认证；不远程发布或上传候选，不从候选构建模组，不触发 Mojang/Fabric 正式输入或游戏进程，不验证跨平台或锁定构件离线复用。

仓库维护入口由 `build-logic/` 组合构建提供，取舍见 [ADR-0006](../adr/0006-kotlin-candidate-build-logic.md)。三个模块各自配置发布，根入口只通过任务路径编排。按[维护命令](../../CONTRIBUTING.md#fr-27-本地-maven-候选门禁)准备固定的普通消费依赖镜像并执行 `:verifyMavenCandidate`；该任务在同一次离线 strict 调用中依赖 `:publishMavenCandidate`。不从归档脚本或旧根目录读取构建输入。

## 3. 设计（怎么做）

设计边界与上游契约见 §2「范围、依赖与边界」及所引规格。

## 4. 任务拆分

实施已随上游 Phase 8 批次完成，未单列任务拆分。

## 5. 验收标准

Gradle Kotlin 入口的本机严格离线复验通过；新增本机干净环境冷启动实跑（见下「本机冷启动复验（2026-12-04）」），真实 GitHub Actions 托管冷启动仍待首次运行。

1. **严格生产与失败闭锁**：在启用 Configuration Cache 与 Isolated Projects 的同一次 Gradle 9.9.1 调用中实跑并通过严格 `validatePlugins`（`enableStricterValidation=true`、`failOnWarning=true`、`ignoreFailures=false`，报告无诊断）和四项候选写仓。缺少本轮成功凭证不得发布。未启用、排除校验、实际校验失败、工作区已存在、非法 ID、符号链接、外部目的地或 Maven Local 均须拒绝，不改旧制品；同 ID 并发不得出现第二次成功。
2. **制品与仓不变性**：消费前逐字节对照生产与候选仓的四个 POM、三个 `.module` 和六个主／源码 JAR。检查 marker 唯一指向主实现、既有依赖作用域和变体、摘要、ZIP 完整性及条目白名单。各 JAR 携带根 MIT 许可原字节，不嵌套游戏、映射或第三方归档；消费后复查候选仓摘要不变。
3. **独立安装**：独立工程只用版本化 `plugins {}` 消费本轮候选，制品与已核验外部依赖分别走两个本地文件仓，依赖校验为 strict，不使用源码组合、TestKit 类路径或远程回退。空仓须明确因缺精确版本 marker 失败；另一套干净缓存下连续两轮均实跑 `loomValidate`、`loomValidateDatabase`，在 Isolated Projects 下验证配置缓存首存／复用且无问题。
4. **回归与证据归属**：全仓离线回归、Checkstyle、Spotless、严格 `validatePlugins` 均须通过，只允许两个现有具名联网 opt-in 用例跳过。手动托管路径 `.github/workflows/candidate.yml` 限可信默认分支，分开普通依赖预备与离线门禁，不上传候选仓。证据绑定实际源码快照或提交、工具链、报告及制品摘要，无提交的本机结果不冒充发行版本；正式发行另需可追溯提交的托管实测、第三方材料及分发审批。

### Gradle Kotlin 入口本机复验（2026-11-23）

- 无旧根目录和历史归档的工作区快照上，Gradle 9.9.1 与 Java 17 使用 strict、离线、Configuration Cache 和 Isolated Projects，在同一调用实跑 included build 测试、两处 `validatePlugins`、消费依赖库存、四项写仓及候选核验。44 个动作实跑；构建逻辑 46 项测试通过，无跳过，包含旧 Schema 路径不再读取的回归。固定依赖库存为 13 个坐标、21 份文件。
- 空仓仅因缺本版本 marker 退出 `1`；正面独立安装两次退出 `0`，每次实跑 `loomValidate` 和 `loomValidateDatabase`，配置缓存首存／复用零问题。复核制品与仓摘要，均不变；本地 `COMPLETED` 绑定已复算的索引摘要。精确命令与复验证据由维护者本地留存；核验索引 `index.json` 与完成标记的位置按任务日志或 `CandidateGateEvidence` 源码定义查阅。
- 迁移回归的全仓离线 `check` 通过 928 项，仅跳过两个具名联网用例；守卫负例、同 ID 与不同 ID 并发亦有真实命令证据。最后一次移除旧 Schema 路径后只重跑上述定向复验，未重复执行全仓和并发。归档原件与接线静态核对记录由维护者本地留存。守卫报告 `result.json` 的位置按任务日志或 `CandidateGuardTask` 源码定义查阅；现行复跑步骤见根[维护指南](../../CONTRIBUTING.md#5-测试与质量)。

### 路径处理与分包复验（2026-11-23）

- 固定 Gradle 9.9.1，以 JDK 17 运行门禁及现有 Java 21 测试工具链。本机离线 strict 的全仓 `check`、构建逻辑测试和两处 `validatePlugins` 通过：60 个动作实跑，1015 项测试通过，只有两个既有联网用例跳过。Isolated Projects 下同一校验命令的配置缓存首次保存、再次复用。
- 五项候选守卫均命中预期拒绝。新候选在同一次调用中实跑严格校验与四项写仓；随包路径元 Schema 与源码核对。空仓因缺精确版本 marker 按预期失败，独立安装两次通过，各实跑 `loomValidate` 与 `loomValidateDatabase`，配置缓存首存后复用，消费前后仓摘要不变。
- 对冻结三模块 JAR 比对 280 个公开或受保护类和两项固定内部类型，无 ABI 差异；只用冻结旧 JAR 编译的消费者换用新 JAR 仍生成相同的源覆盖规范摘要。未运行托管 CI 或真实 Minecraft，不是发版证据。

### 本机冷启动复验（2026-12-04）

在 committed 提交 `3bd67c0` 的 `git archive` 干净副本上，按 `.github/workflows/candidate.yml` 的四步序列在本机做干净环境冷启动实跑。环境：本机 Linux、Java 17.0.9（GraalVM Community，**非** CI 使用的 Temurin，版本号一致但发行版不同）、Gradle 9.9.1、全新 `GRADLE_USER_HOME`、独立普通消费依赖镜像、只读依赖缓存（`umask 077`、目录 700）。**这不是 GitHub Actions 托管冷启动**；真实托管冷启动（含可信 CI 身份绑定层）仍待首次运行，本结果不替代之。

- **预热**：`validatePlugins`、三模块 `jar`/`sourcesJar`、`build-logic` 测试实跑通过。此步暴露并促成修复一个真实缺陷：根 `gradle/verification-metadata.xml` 中 `org.junit:junit-bom:5.14.2` 漏登 `.module`（仅登 `.pom`）。该依赖由 `kotlin-dsl` 预编译脚本 classpath 传递引入，仅干净机器首次构建才走此下载路径，本地缓存齐全时不触发，故此前未暴露；已按 Maven Central 官方字节补登（提交 `3bd67c0`）。**这正是“托管冷启动未运行”此前掩盖的洞——任何新机器或 CI 首次 strict 构建本必失败。**
- **消费依赖预备**：本机按 CONTRIBUTING 的维护者源模式（`-PloomConsumerSourceRepository`）离线 staging，21 个文件全部匹配根校验表。CI 的显式联网预备（`-PloomConsumerDownload=true`）在本机被安全守卫按预期拦截（“联网预备仅允许可信默认分支的手动候选工作流”）——此为有意设计而非缺陷，本机正道即源模式。
- **清单核对与发布守卫**：`checkMavenConsumerInventory` 通过；`verifyMavenCandidateGuards` 的五项安全负例（invalid-id、duplicate-id、skip-validation、symlink-parent、maven-local）全部命中预期拒绝。
- **候选生产与独立安装**：`:verifyMavenCandidate` 在同一次离线 strict、Configuration Cache、Isolated Projects 调用中通过，39 个动作实跑。三模块四项写仓及 plugin marker 齐全，候选仓共产出 13 件版本化制品（三模块各 `jar`/`sources.jar`/`pom`/`module` + marker `pom`），坐标 `cn.allinmc:{api-model,engine,allinmc-loom}:0.1.0` 与 `cn.allinmc.loom:cn.allinmc.loom.gradle.plugin:0.1.0`。验收证据 `index.json` 由任务写出，位置按任务日志。

局限：JDK 发行版差异（GraalVM vs Temurin）；联网预备与 Git HEAD 身份绑定层架构上只能在真实 GitHub Actions 激活，本机未覆盖；本结果未在真实托管 CI 复现，不冒充托管实测，不作为发版证据。

### 旧入口历史证据

2026-11-22 至 2026-11-23 的旧入口本机实测见 [Phase 8 §8.20](fabric-target.md#820-fr-35-常驻-maven-候选与独立安装门禁)。原始索引由维护者本地留存，记录当时的工作区快照、制品与严格离线回归，不作为 Kotlin 切换的证明。手动托管路径仅做静态核对，未实际运行。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
