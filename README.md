# AllinMC Loom

> 独立的 Gradle Minecraft 模组开发插件与构建基础设施，目标是用一个简洁 DSL 管理多版本、多 Loader 构建。

## 状态

仓库尚未正式发版。[Phase 8（FR-10）](docs/PRD.md#fr-10) 已有 Minecraft `1.21.11` + Fabric Loader `0.20.1` 的[官方来源构件补验](docs/specs/phase-8-fabric-target.md#官方来源构件字节一致性补验)、[单目标 Linux 服务端实机验收](docs/specs/phase-8-fabric-target.md#819-linux-服务端实机验收)（G7 服务端、G8 单目标技术门禁）和[Gradle Kotlin 门禁的本地 Maven 候选独立安装验收](docs/specs/fr-10b-2h-gradle-candidate-gate.md#验收与证据)。三类证据不能互相替代，不代表正式支持或分发；不外推到客户端、其他平台或目标。[锁定正式构件离线复用](docs/PRD.md#fr-36)仍阻塞。

**检出范围：**只检出文档基线时，可阅读需求、设计和历史验收记录，但不包含 Gradle Wrapper 或可构建源码，不能执行下文的开发命令。如何定位实现和复验证据，见[实现与证据定位](CONTRIBUTING.md#实现与证据定位)。

## 身份

- Gradle 插件 ID：`cn.allinmc.loom`
- 根包：`cn.allinmc.loom`
- Maven 坐标：`cn.allinmc:allinmc-loom`，版本由根目录的 [`VERSION`](VERSION) 定义。
- 扩展：`loom`
- 插件入口：`cn.allinmc.loom.gradle.AllinMcLoomPlugin`

## 架构一览

AllinMC Loom 计划由 Gradle 插件适配层、公共模型/API、元数据解析、纯构建规划器、原生任务执行适配器、Loader/版本族后端 SPI、确定性源覆盖解析、映射解析、不可变构件引擎和机器可读诊断组成。实现必须使用 Gradle 公共 API，兼容 Configuration Cache，并把 Isolated Projects 作为一等约束和 CI 目标；该 Gradle 能力仍为 incubating，不在此宣称稳定。

## 能力目标

- 一个公共插件 ID 与 `loom {}` DSL。
- Minecraft 1.6–26.x 范围内真实存在且经过证据验证的 Fabric、Forge、NeoForge 目标。
- 自动但可解释、带校验和且锁文件约束的映射解析。
- shared/version/Loader/target 确定性源覆盖。
- 原生 Gradle 任务图、Worker API、Java Toolchains 和独立 JVM 角色。
- 唯一调用工作区、不可变构件、无全局构建/JAR 锁和可审计清单。
- JSON/NDJSON 计划、进度、诊断和报告。

上述为产品目标，不是当前已交付能力。支持状态以版本数据库、测试矩阵和发布证据为准。

## 结构

- `api-model/`、`engine/`、`gradle-plugin/`、`integration-tests/` 分别存放公共模型、构建引擎、Gradle 插件适配和 TestKit 集成测试；模块间的关系见[架构说明](ARCHITECTURE.md#2-模块与依赖)。
- 完整检出的 `engine/src/main/resources/` 存放随包 Schema 和元 Schema，详见[接口契约](docs/API.md#随包-schema-的离线路径断言)。`integration-tests/src/test/resources/fixtures/target.schema.json` 是仓库测试夹具，不是[消费项目 DSL 的默认路径](docs/API.md#loomvalidatedatabase)。
- `build-logic/` 是维护 Maven 候选工具的 Kotlin 组合构建，不属于产品模块；入口和前置条件见[候选门禁](CONTRIBUTING.md#fr-27-本地-maven-候选门禁)。

## 文档导航

| 想查什么 | 从哪里进入 |
|---|---|
| 计划做什么、交付到哪 | [PRD §4 功能需求登记](docs/PRD.md#4-功能需求fr)是 FR 编号、交付状态和主规格路径的唯一登记表；[§7 分期](docs/PRD.md#7-分期路线)用于导航。 |
| 某一项如何验收 | 从 PRD 进入该 FR 的唯一[主规格](docs/specs/README.md)，查看范围、非目标、验收判据以及实际证据。 |
| 系统如何实现、为何这样设计 | [架构说明](ARCHITECTURE.md)描述当前结构；[ADR 索引](docs/adr/README.md)区分项目叙事 ADR 与[原决策登记](docs/adr/decision-register.md)。 |
| 插件怎么用、怎么迁移或排障 | [接口契约](docs/API.md)说明 DSL、任务和协议；[运维手册](docs/OPERATIONS.md)说明操作与恢复；[安全说明](SECURITY.md)说明信任边界和报告方式。 |
| 如何维护、评审与协作 | [贡献指南](CONTRIBUTING.md)说明变更流程和证据要求；[代理入口](AGENTS.md)与[项目规则](.claude/rules/README.md)约束协作。 |
| 版本和改动 | [`VERSION`](VERSION)记录版本号，[变更日志](CHANGELOG.md)记录用户可见变化；未发布记录不等于正式支持。 |

## 快速开始

本地开发需完整检出 Gradle Wrapper、源码和测试，才可用 `./gradlew check validatePlugins` 检查格式、静态分析、TestKit 和插件验证。使用插件前先读 [DSL 与任务](docs/API.md#3-公共插件与-dsl)；数据库任务只处理声明的本地输入，`loomPlan` 和 `loomBuildFixture` 仅处理 `unverified` 本地 fixture。正式 Fabric 的使用条件和本地安装分别见[任务契约](docs/API.md#fr-27-fabricbuild-与-fabric-任务)与 [Maven 候选门禁](CONTRIBUTING.md#fr-27-本地-maven-候选门禁)。

## 约定

中文注释、日志和提交正文；Conventional Commits 的 type/scope 使用英文小写，描述使用简体中文。每次代码变更必须同步受影响的 PRD、架构、API、ADR 或 CHANGELOG，并通过测试与静态检查门禁。完整流程见 [`CONTRIBUTING.md`](CONTRIBUTING.md)。

## 许可

本项目采用 MIT License，见 [`LICENSE`](LICENSE)。
