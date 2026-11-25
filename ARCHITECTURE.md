# 架构设计：AllinMC Loom

> 本文是当前架构和稳定边界的真源。细化设计、范围与证据见 [PRD §4](docs/PRD.md#4-功能需求fr)所链的各 FR 主规格，架构裁决见[决策登记](docs/adr/decision-register.md)和 [ADR](docs/adr/README.md)。

## 1. 定位与边界

AllinMC Loom 是独立的 Gradle 插件与构建基础设施，不是现有 Loom/ForgeGradle/Stonecutter 项目的 fork。它在 Gradle 任务图中编排 Minecraft 模组构建，并通过版本数据库、映射解析、源覆盖、后端 SPI、Worker API 和不可变构件模型支持多目标构建。

外部边界包括 Gradle 公共 API、官方/公开 Minecraft 与 Loader 元数据、映射与工具库、Java 工具链及用户源代码。当前没有运行时服务、数据库或强制远程服务。

## 2. 模块与依赖

逻辑层次为：

1. Gradle Plugin Adapter：入口、扩展、任务注册和 Gradle 服务。
2. Public Model/API：不可变目标模型、映射/后端/源接口。
3. Metadata/Resolver：版本、Loader、Java、映射和兼容性解析。
4. Build Planner：纯输入到确定性 DAG 的转换。
5. Execution Adapter：将 DAG 节点映射到 `TaskProvider` 和 Worker API。
6. Backend SPI：版本族与 Loader 构建能力。
7. Source Resolver：shared/version/Loader/target 源覆盖与清单。
8. Cache/Artifact Engine：内容身份、唯一工作区、不可变构件和清单。
9. Diagnostics：稳定错误码、JSON/NDJSON 事件与报告。

依赖方向固定为 `gradle-plugin -> engine -> api/model`。后端实现公共 SPI 并依赖模型/API；规划器不依赖 Gradle Project 或 Task。仓库沿用四个 Gradle 子项目：`api-model`、`engine`、`gradle-plugin` 和 `integration-tests`；每个子项目在自身构建脚本中配置 Java 17、格式化、静态检查和测试，根脚本不通过 `subprojects {}` 或 `allprojects {}` 触碰其他项目；后续只有在 API 稳定、依赖隔离或发布边界形成时才拆分模块。

根 Gradle 设置 `settings.gradle.kts` 通过 `pluginManagement.includeBuild("build-logic")` 加载构建专用的 Kotlin 组合构建 `build-logic/`。约定插件用 Kotlin DSL 接线，类型化任务承载候选门禁；它独立于现有四个子项目，Kotlin 构建工具和核验依赖不进入候选产品 JAR 或 POM。普通构建不启用候选写仓。取舍见 [ADR-0006](docs/adr/README.md#adr-0006)。

模块内部按职责分包：`engine.internal` 内区分数据库、规划、fixture、源覆盖、映射、制品和 Fabric 运行实现，路径语法、诊断、摘要及 Schema 校验各有独立边界；`gradle.internal.fabric`、`gradle.internal.fixture` 放内部注册和执行辅助；`buildlogic.gate.artifact` 与 `buildlogic.gate.consumer` 分开制品核验和独立消费。Gradle 模块、依赖方向、公开类型 FQCN、公共 DSL／任务、托管类型和跨模块契约保持不变；`api-model` 的现有公开值类型不随实现迁包。

## 3. 数据模型

核心实体包括 `BuildTarget`、`BuildPlan`、`BuildNode`、`VersionDatabaseSnapshot`、`MappingResolution`、`OverlayManifest`、`ToolchainDescriptor`、`ArtifactDigest`、`InvocationManifest` 和 `Diagnostic`。Phase 1 额外落地 `LoomSnapshot`、`LoomTarget`、`ExecutionModel`、`LoaderId` 与稳定校验异常；Phase 2 增加 `VersionRecord`、`JavaRoleRequirements`、`ProvenanceRecord`、`TargetQuery`、`TargetSelection` 和 `TargetSkipReason`；Phase 3 增加 `SourceLayer`、`SourceRoot`、`OverlayRequest`、`OverlayCandidate`、`OverlayManifestEntry` 和 `OverlayException`；FR-17 增加 `PlannerRequest`、`PlannerTargetInput`、`PlannerTargetIdentity`、`JavaAvailability`、`BackendCapabilitySnapshot`、`PlannerPolicy`、`PlannerResolution`、`ResolvedTarget`、`SkippedTarget` 和稳定 Planner 诊断模型。这些模型只包含字符串、布尔值、数值、集合和值对象，不携带 Gradle 对象。版本数据库记录 Minecraft/Loader/Java/映射/后端组合、状态、证据、来源、抓取时间和校验信息。

FR-27 的编译、重映射请求及结果使用 `api-model` 纯值模型，见 [FR-32 执行边界](#fr-32-编译重映射与打包边界)。

缓存身份采用规范化序列化和 SHA-256 分层键；调用 ID、时间、PID、机器名和临时绝对路径不进入可复用内容键。FR-23 已在 `engine` 锁定纯值规范输入键：按分域字段白名单生成规范字节和 SHA-256，拒绝不完整或不透明输入。FR-24 在 `engine` 提供显式对象根、调用级工作区认领、受控 JAR 校验、内容寻址共享对象和私有副本降级；原语自身不负责 Gradle 接线、远程缓存、调用清单或真实 compiler/remapper/toolchain，由 Fabric 专用发布编排复用，不形成通用 `loomBuild`。详细契约分别见 [FR-23 缓存键字段](docs/specs/phase-7-cache-key.md#32-分域字段白名单)、[FR-24 工作区与对象目录](docs/specs/phase-7-artifact-publication.md#2-需求与范围)、[FR-25 调用清单布局与字段](docs/specs/phase-7-invocation-recovery.md#3-清单模型)，以及 [Phase 2 版本数据库快照](docs/specs/phase-2-version-database.md#31-快照与模型边界)。

## 4. 接口

公共接口包括 Gradle 插件 ID `cn.allinmc.loom`、扩展 `loom {}`、`loomUpdateLock` 等已注册任务。离线 [`loomPlan`](docs/API.md#loomplan) 与 [`loomBuildFixture`](docs/API.md#loombuildfixture) 保持 fixture 语义；[Fabric 专用任务](docs/API.md#fr-27-fabricbuild-与-fabric-任务)固定注册、默认关闭，Linux 服务端验证是独立显式入口。通用 `loomBuild`、`loomVerify`、`loomReport` 尚未注册，当前不作为指令；任务与 Mapping Provider、Minecraft Backend 等 SPI 契约见 [API](docs/API.md)。

规范 JSON 计划与 Fabric 的调用清单、专用运行报告各有边界；公共 JSON 执行报告和 NDJSON 进度事件属于后续契约，不要求消费者解析彩色终端输出。

## 5. 关键机制

- 使用 Gradle 原生任务图表达依赖。FR-20 通过固定 `TaskProvider` 注册 `loomPlan`；FR-21 按声明槽位注册固定执行骨架。FR-22 在既有节点任务内提交 Worker，仍只在配置阶段接线，执行阶段不创建任务或依赖。
- 插件配置阶段只处理声明和 Provider/任务/构建服务接线，不获取游戏或映射构件，不反编译、重映射、启动进程或哈希大型树。Gradle 已声明的 remap 工具依赖解析见 [FR-27 正式来源构建](#fr-27-正式来源构建)。
- 源覆盖按精确目标、Loader、版本族、shared 的固定优先级解析；manifest 显式记录固定层顺序和 shadowed 候选。FQCN 只由规范化逻辑路径推导，候选校验保留防御性冲突边界；同层重复、FQCN 冲突、绝对/`..` 逃逸和符号链接根外解析报错，禁止修改用户源树。manifest 内容不包含机器绝对路径或随机工作区 ID。
- 映射自动选择但必须可解释、带来源/校验和并由锁文件固定；普通构建不静默更新锁。
- 每次调用使用唯一工作区；临时输出不共享，最终对象不可变，安全发布不可用时保留调用级副本，不以全局锁强行去重。Phase 2 的 `loomUpdateDatabase` 通过公开 BuildService 生成调用级工作区 ID，不覆盖既有输出。
- 四种 JVM 角色独立建模：Gradle 主机、编译工具链、后端 Worker、Minecraft 运行时。见 [ADR-007](docs/adr/decision-register.md#adr-007-jvm-separation)。

### 路径与协议边界

- **宿主文件**使用 Java 17 `Path` 表达路径和目录关系，用 `Files` 检查实际文件类型、符号链接与归属；词法 `normalize()` 不访问文件系统，不能代替实路径和所有权检查，也不改变既有不覆盖规则。
- **地址和协议字段**分开校验：地址通过 `URI` 解析组成并按入口校验允许来源；可移植相对路径、归档条目和用作路径组件的逻辑标识按各协议的字面分段规则校验，不交给宿主平台解释，不用正则识别或脱敏路径。诊断只投影允许公开的逻辑字段，不回显宿主路径或原始异常文本。
- 裁决见 [ADR-0007](docs/adr/README.md#adr-0007)，独立校验见[随包 Schema 注册契约](docs/API.md#随包-schema-的离线路径断言)。

## 6. 部署

交付物是 Gradle 插件及其 Maven/Gradle 构建产物。插件运行在用户的 Gradle 构建进程和受控 Worker/工具进程中，不部署常驻服务。构建所需元数据和构件可来自已验证的公开来源或本地缓存；锁定的离线构建不得依赖实时网络。

维护者的 [Maven 候选门禁](docs/specs/fr-10b-2h-gradle-candidate-gate.md#验收与证据)由三个生产模块各自声明 publication；根 `:verifyMavenCandidate` 通过任务依赖接上 `:publishMavenCandidate`，生产与核验在同一次 Gradle 调用完成。调用级 BuildService 记录目录归属、本轮严格 `validatePlugins` 报告和四个实际写仓凭证，不参与产品运行、跨调用共享或全局加锁。独立消费者仅使用候选与已校验外部两个文件仓，通过版本化 marker 安装；空仓负例、配置缓存双跑和仓不变性均满足才记录完成标记与证据索引。候选不代表正式发行或新的运行时支持。

## 7. 关键裁决与不做项

既有架构裁决登记在 [`docs/adr/decision-register.md`](docs/adr/decision-register.md)，本项目 ADR 导航见 [ADR 索引](docs/adr/README.md)。核心约束包括：独立实现、原生 Gradle 执行、公共 API、配置缓存、Isolated Projects 约束、确定性源覆盖、自动但锁定的映射、JVM 角色分离、无全局构建/JAR 锁和不可变构件。

Source Overlay 提供纯解析、稳定 manifest、资源选择策略与独立 `loomResolveSources` 任务；正式 Fabric 接线的适用条件见 [FR-27 Source Overlay](#fr-27-source-overlay-正式链接线切片已验收)。FR-14、FR-15 定义不依赖 Gradle API 的映射模型、`MappingProvider` SPI、离线 fixture 候选解析、实际字节摘要验证和独立决策 canonical 序列化。FR-15 的 fixture 边界不接入真实 provider、网络、外部进程、反编译、重映射、Planner、Worker 或 Gradle 任务。

FR-16 将选中映射而非整份评分决策写入项目用户配置 `gradle/allinmc-loom.lock`。锁绑定数据库、全部请求目标、内容摘要、来源证明和有序转换链；锁正文摘要不是签名。`loomValidate` 只读重放，`loomUpdateLock` 才重新选择。只有同一项目锁文件的最终原子替换需要短时写保护，不锁读取、解析、其他项目或构件。参见 [ADR-0005](docs/adr/0005-explicit-project-mapping-lock.md) 与 [ADR-017](docs/adr/decision-register.md#adr-017-显式发布项目级映射锁文件)。离线 fixture 不证明任何真实 Loader/版本组合受支持。

FR-17 当前实现纯 Planner 输入/输出模型和目标解析器：它只消费内存中的 `LoomSnapshot`、版本数据库、映射决策、Overlay manifest、Java 可用性和显式 backend capability，逐目标返回 resolved/skipped/diagnostics，并保持输入集合不可变和输出排序稳定。FR-17 的职责止于目标解析，不生成节点、边、拓扑顺序或 JSON 计划。

FR-18 已通过本地离线验收，未发版。`api-model` 定义只读图与结果，`engine` 负责构建和独立校验。构建器只展开同一请求中已解析的目标：先逐目标检查节点声明并排除不完整的片段，再将其余片段及显式上下文交给校验器。结构错误拒绝整图；即使部分节点已排好序，也不返回拓扑前缀。成功时，每一步从就绪节点中选 ID 最小者；报告环成员时不含仅被环阻塞的下游。

Phase 5（FR-17、FR-18、FR-19）已通过本地离线汇总验收，未发版。[FR-19](docs/specs/phase-5-build-plan-json.md) 复用同一个不可变请求的一次目标解析及逐目标排除记录；只有 FR-18 的独立校验器接受整图后，`engine` 才按具名字段生成 `api-model` 的 `BuildPlan`。节点 ID、边端点与拓扑序直接取自已校验的图，不从 JSON 反算，也不开放从裸图生成计划的入口。投影不写绝对路径、provenance、时间戳或工作区。未知节点声明含机器路径时，FR-19 改用固定逻辑字段路径和不含原值的中文消息，再稳定排序；不丢诊断，也不改 FR-18 的返回值。

v1 计划的 JSON Schema（2020-12；仓库源文件 `engine/src/main/resources/build-plan.schema.json`）位于 `engine` JAR 根目录，文件名为 `build-plan.schema.json`；`BuildPlanBuilder` 生成计划时不读取该输出 Schema。Schema 只能离线检查形状，不能证明拓扑引用或摘要正确。规划器不探测 JDK、不读写文件或联网、不启动线程或进程，不执行节点、写工作区或实现构件缓存键，也不认定 fixture 对应的真实 Minecraft/Loader 组合受支持。调用与字节边界见 [API](docs/API.md#fr-19-规范-json-计划)，直接依赖与环诊断见 [FR-18 规格](docs/specs/phase-5-build-dag.md)。

[FR-08](docs/PRD.md#fr-08) 的 [Phase 6 本地离线汇总验收](CHANGELOG.md#phase-6-本地离线汇总验收)只覆盖 fixture 适配：配置期固定任务图与节点内 Worker 只演练 `unverified` fixture，不接入真实工具链或构件引擎。该历史结果不覆盖 Fabric 专用执行链。

<a id="fr-08a离线-fixture-计划适配"></a>

### FR-20：离线 fixture 计划适配

- **配置**：插件以固定 `TaskProvider` 惰性注册 `loomPlan`，只连接 `loom.planner.input` 与调用级工作区 Provider，不读取 fixture，也不按计划创建任务或依赖。
- **执行**：`PlannerFixtureLoader` 读取本地 fixture，显式投影字段，并使用 `engine` JAR 随包的 `planner-input.schema.json` 离线检查形状；只允许 `unverified` 记录，映射摘要是声明，不校验映射文件。适配层将不可变 `PlannerRequest` 交给既有纯内存 `BuildPlanBuilder`。
- **发布**：输入或图校验失败不进入写出步骤。成功时，Gradle 任务将完整 JSON 暂存于目标文件同目录，再原子移动到调用级唯一工作区的 `build-plan.json`；不支持原子移动时失败，不做非原子降级。

`loomPlan` 不执行构建节点。任务路径和错误边界见 [API](docs/API.md#loomplan)。

<a id="fr-08b固定任务骨架与失败隔离"></a>

### FR-21：固定任务骨架与失败隔离

FR-21 已通过本地离线验收，未发版。配置期接线、计划检查和内部状态契约继续沿用；节点运算和主动停止策略见下文 FR-22。

- **配置期接线**：插件为每个项目注册一个内部计划检查任务和一个 `loomBuildFixture` 聚合任务。每次声明 fixture 槽位时，通过 `TaskProvider` 在本项目同步注册 12 个静态任务。节点只连接检查任务和同槽位的静态直接前置任务；聚合通过输出 Provider 收集所有槽位类型的状态，无槽位时仍消费检查产物。不添加传递闭包或跨目标边。
- **同一调用的计划检查**：检查任务从本项目的 `loomPlan` 获取输出和实际 fixture 输入，并使用同一工作区服务提供的 `planId`。先校验严格 JSON、随包 v1 Schema 和调用身份，再从同一 fixture 防御性重放一次 `BuildPlanBuilder`，逐字节比较完整计划并核对槽位。通过后原子发布受检原字节为内部 `accepted-plan.json`；节点和聚合只消费受检计划，不各自重放。工作区服务只提供调用标识，不参与调度或加锁。
- **静态图与实际依赖**：静态图是可能出现的直接边的并集，节点任务只按受检计划中的实际直接边消费前置状态。例如启用 `REMAP` 后，`PACKAGE` 不额外读取 `COMPILE` 作为直接前置。未计划的类型记为 `NOT_PLANNED`，不因未选中的边而阻断。
- **FR-21 验收时的行为**：可运行节点在 `@TaskAction` 内同步运算，不提交 Worker。默认 `failFast=false` 时，预期失败按状态传播，独立目标仍可继续，由聚合汇总后报错；当时 `failFast=true` 由检查任务以 `AICL-EXECUTION-POLICY-UNSUPPORTED` 拒绝，不是 FR-22 的现行行为。
- **内部产物**：默认位于 `build/allinmc-loom/fixture-execution/<planId>/`，包括本次调用的受检计划和节点状态。不作为可复用构建缓存，也不是公共执行报告或稳定格式。

历史接线、状态摘要与验收细节见 [FR-21 规格](docs/specs/phase-6-execution-skeleton.md)；现行调用与失败策略见 [`loomBuildFixture` API](docs/API.md#loombuildfixture)。

<a id="fr-08c-worker-隔离与并发预算"></a>

### FR-22 Worker 隔离与并发预算

[FR-22](docs/specs/phase-6-worker-execution.md) 的 fixture 执行机制已通过本地离线验收。固定骨架和单次重放不变，不使用计划拓扑序另起调度循环。

- **先绑定再提交**：用配置期独立接入的本项目 `buildDirectory` 和本次 `planId` 派生预期路径，不从受检文件的父目录反推归属。任务先核对受检计划、槽位、节点与完整目标身份、实际直接前置状态和自己声明的输出。`NOT_PLANNED` 不读取未选前置；它与 `BLOCKED` 都由任务直接发布，不提交 Worker。
- **提交与等待**：校验通过后，仅已计划且所有实际直接前置成功的节点提交 `WorkAction`，每个节点任务最多一项。除默认禁用的内部测试探针模式外，`WorkParameters` 只携带经验证的调用 ID、计划摘要、节点身份、按节点 ID 排序的实际成功前置 ID 与摘要、`fixtureFailure` / `failFast` 布尔快照和已绑定路径。不传 Gradle 模型或构建服务，不让 Worker 重读计划、fixture 或前置文件。提交后任务不显式调用 `await()`、不读写 Worker 结果；Gradle 在节点任务完成前等待 Worker 并传播异常。
- **固定隔离**：队列只由槽位的静态节点类型决定，不改变计划选中哪些节点。

  | `WorkerExecutor` 模式 | 固定节点类型 | 边界 |
  |---|---|---|
  | `noIsolation` | 其余类型（如 `RESOLVE_DATABASE`） | 同 JVM 执行线程安全的 fixture 运算，不修改共享静态状态或系统属性。 |
  | `classLoaderIsolation` | `RESOLVE_MAPPING` | 同 JVM 的类加载边界，不隔离进程级系统属性，不要求每次新建类加载器。 |
  | `processIsolation` | `COMPILE` | 使用 Gradle 默认、与宿主兼容的 Worker JVM 计算合成摘要；不调用编译器，不按计划选 JDK。Gradle 可复用兼容进程；不是安全沙箱。 |

- **项目级用量**：每个项目在本次调用使用一对无状态 `BuildService`，登记名由配额类别和构建内完整项目路径区分。Gradle 9.9.1 在首次注册时采样容量；按 [ADR-018](docs/adr/decision-register.md#adr-018-在本项目配置结束时注册-fixture-配额)，仅在本项目配置结束后首次以最终 DSL 容量注册服务，为已有节点声明 `usesService`，不创建节点或连边。每个节点声明逻辑槽，`COMPILE` 另声明进程槽。Gradle 持有并释放任务（含 Worker）的用量，不共享跨项目或跨调用的预算。计划、检查和聚合不占槽；未计划或阻断的节点可短暂占任务用量，但不会启动 Worker。没有插件调度循环、进程池或全局锁；容量及适用范围见 [API](docs/API.md#loombuildfixture)。
- **发布与失败**：Worker 复用 `engine` 原有状态编码和实际直接前置摘要公式，原子发布节点独占的 `@OutputFile`。继续检查插件内部路径和符号链接，同目录暂存，不覆盖既有目标，不降级为非原子写入；异常仅清理本次操作的暂存。工作区服务只发调用 ID；同次调用各项目可共享 ID，但各自用本项目目录，即使配置缓存复用，新调用也用新 ID。主动停止在发布私有 `FAILED` 后把失败交给 Gradle，不接管调度或取消。

<a id="fr-09bengine-本地构件发布"></a>

### FR-24：engine 本地构件发布

FR-24 的发布协议保持在 `engine`，不携带 Gradle `Project`、`Task`、`Configuration` 或 `BuildService`。调用方显式传入对象根和调用/目标身份；发布器在 `invocations/<invocationId>/targets/<targetToken>/` 下创建 `work/` 与 `outputs/`，用 owner marker 排他认领调用目录，并对路径祖先、普通目录、符号链接和暂存位置执行 NOFOLLOW 检查。

暂存 JAR 在发布前完成长度、受控 ZIP 中央目录、必需 manifest、条目限制和 SHA-256 验证。共享对象按摘要定位，先检查同一 `FileStore` 并运行真实硬链接能力探针，再以不覆盖的 create-if-absent 硬链接竞争发布；终点已有时复验内容而不是覆盖。共享能力明确不可用时，`AUTO` 才在当前目标 `outputs/` 生成独占私有副本；权限、空间、损坏对象和未知 I/O 失败闭锁。FR-24 不实现 manifest、恢复、GC、远程缓存、正式任务或真实工具链。

<a id="fr-09cengine-调用清单与故障恢复"></a>

### FR-25：engine 调用清单与故障恢复

FR-25 在 FR-24 之上增加每调用/每目标的两阶段原子清单，但仍不接正式 Gradle 任务。C1/C2 已在 engine 实现清单模型、规范 JSON 编解码、随包 Schema、pending/finalize、只读恢复分类和显式 abandon；C3 已完成 Linux 独立进程中断/重启、故障注入及同输入/不同输入各 32 JVM 压力验收。清单只使用可迁移相对路径和稳定输入身份，不写入绝对路径、PID、机器名、时间或随机运行时值；最终清单只能以不覆盖语义发布，状态从 `PREPARED` / `VERIFIED` 进入 `COMMITTED` 或 `FAILED`。

重启默认只读分类为 `COMMITTED`、`INCOMPLETE`、`CORRUPT`、`UNKNOWN`，不依据 PID、mtime 或目录年龄自动接管、续跑、清理或 GC。显式 `finalize` 重新校验 owner marker、清单和对象后幂等发布最终清单；显式 `abandon` 只清理当前调用明确绑定的临时路径，保留共享对象、已提交副本和其他调用。Linux 已验收半写/started 后中断、清理失败注入、无效动作非零退出、恢复隔离及同输入/不同输入各 32 JVM 压力；Windows/macOS 另行补验。详见 [FR-25 规格](docs/specs/phase-7-invocation-recovery.md)。

<a id="fr-10afixture-only-backend-spi"></a>

### FR-26：fixture-only Backend SPI

FR-26 在 `api-model` 定义纯值 backend 请求、能力集合、四角色工具链实际描述、remap 决策、封闭 typed steps、解析结果和稳定诊断；`engine` 以显式 `FixtureBackendRegistry`/`FixtureBackendResolver` 选择 fixture backend。它不携带 Gradle Project/Task/Configuration，不访问文件/网络，不启动进程，也不注册正式任务。

解析顺序固定为目标/profile/Loader 匹配、Java 四角色最低要求、required capabilities、remap 决策和步骤拓扑。能力、backend/step ID 和前置关系稳定排序；未知能力、非法前置、重复或循环步骤、工具链/能力/remap 冲突均返回稳定诊断。fixture 成功不是真实 Minecraft/Loader 支持证明；真实 Fabric 目标留给 FR-27。

<a id="fr-10b-第一阶段fabric-fixture-only-边界"></a>

### FR-27 第一阶段：Fabric fixture-only 边界

第一阶段在 `api-model` 建立 `FabricTarget`、`FabricTargetRequest`、`OfficialMetadata`、`FabricMetaMetadata`、`Artifact`、`Provenance`、`MappingProviderBinding` 和 `FabricBuildResult` 等纯值契约；`engine` 的 `FabricMetadataLoader` 只接收离线 `InputStream` fixture，严格拒绝未知字段、`latest`/版本漂移、不合法 HTTP(S) URL、`releaseTime`、构件大小/SHA-1、provenance digest、Loader/Intermediary 绑定和 launcher 库不一致。

`FabricTargetResolver` 只接受 Minecraft `1.21.11` + Fabric Loader `0.20.1`，校验 Fabric Meta stable/Intermediary `1.21.11`，并要求 compiler、worker、runtime Java 不低于 21；四角色身份、typed steps、remap decision 及映射 provider/checksum/版本/命名空间绑定通过稳定逻辑诊断暴露。`RealFabricBackend` 在这条 fixture-only 路径中仅解析：它不联网、不下载、不读任意文件、不启动进程、不执行 compile/package/remap，不接正式 Gradle 任务，也不发布构件。

`FabricBuildResult` 的 `FIXTURE_ONLY` 仅表示 fixture 解析成功且保持 `UNVERIFIED`：`success=true`，清单不为 `COMMITTED`，构件为空；任何解析失败返回 `FAILED`，不得提交清单或携带构件。该批 fixture 验收不覆盖正式 Gradle 任务、compile/package/remap、Minecraft 进程、FR-24、FR-25 正式发布及任何 smoke；正式来源和 Linux 服务端各有独立边界。

<a id="fr-10b-2b2d-engine-执行边界"></a>

### FR-27 的 FR-29–FR-31 engine 执行边界

FR-29–FR-31 在 `engine` 增加独立于 Gradle 真实任务的执行边界。`FabricExecutionMetadataLoader` 通过注入式 `FabricExecutionTransport` 读取 Mojang manifest、精确 version JSON 和 Fabric Meta；`JdkFabricExecutionTransport` 只允许受控 HTTPS、禁止重定向并设置流式响应上限。`FabricProvenanceRecord` 与 verifier 记录来源 URI、声明摘要、实际摘要、验证阶段和解析器版本，所有结果保持可审计。

`FabricExecutionPlan` 是配置纯值投影，`FabricInvocationWorkspace`、`FabricImmutableObjectStore`、`FabricArtifactDownloader`、`FabricArtifactVerifier` 与 `FabricArtifactExecution` 负责调用/目标唯一工作区、不可覆盖对象、长度/SHA-1/SHA-256、ZIP/JAR 及符号链接校验。该边界不接 FR-24、FR-25 正式发布，不把共享对象去重作为正确性前提。

`FabricMappingProvider` 通过 Fabric Meta v2 选择 stable Intermediary/Yarn，构造受控 Maven URL，校验 `.sha256` sidecar 与实际 Tiny/Tiny v2 namespace header，并输出 candidate、provenance 和 transformation path；`MappingResolver` 执行实际 header 校验。该 engine 批次不改变 `fixture://` 的 v1 锁；正式来源采用[独立 v2](#fr-27-正式来源构建)。真实 remap 使用批准的 tiny-remapper 0.15.0 + mapping-io 0.7.1，仅在 process-isolated Worker 中加载。

<a id="fr-10b-2e-编译重映射与打包边界"></a>

### FR-32 编译、重映射与打包边界

FR-32 已在 `api-model`、`engine` 和 `gradle-plugin` 接入 compile/remap/package pipeline。`FabricCompileRequest` 以 Overlay manifest、游戏/依赖构件、mapping facts、四角色 Java/toolchain、release、classpath、processor 和参数白名单形成 canonical identity；模型构造拒绝缺失或非法值，机器路径、PID、时间、调用 ID 和 Gradle 对象不进入可复用身份。

`FabricCompileWorkAction` 使用公共 `JavaToolchainService`/`JavaLauncher`，通过 `processIsolation()` 在 Worker 内调用 `ToolProvider` javac；默认 release 21。`FabricRemapEngine` 由实际 namespace facts 驱动 `NOT_REQUIRED`/`REQUIRED` 决策并拒绝冲突；`FabricRemapWorkAction` 使用批准的 tiny-remapper 0.15.0 + mapping-io 0.7.1，仅在 process-isolated Worker 中运行。正式分支先输出调用独占 raw JAR，再由 `FabricRemapArchive` 按原名排序、零时间戳和固定 DEFLATED 级别重写到独占 staged JAR，保留条目内容并有界校验 CRC/长度；关闭后才计算实际归档 SHA-256/长度并以不覆盖语义发布。preview/probe 与直接源根选择不变。跨时刻同输入红转绿 1/1、离线专项 24/24 与全量离线回归均通过（878 项通过、2 项原联网用例按预期跳过，专项不重复计入），42/42 个 Gradle 动作实际执行，Checkstyle Main/Test、Spotless、`validatePlugins` 通过。限定变更的只读防御复核无阻断，不是整仓审计；本轮未联网复跑，不将现有 move 外推为可移植原子发布；细化合同与历史失败分段见 [§8.15](docs/specs/phase-8-fabric-target.md#815-fr-27-source-overlay-正式链接线)。

`FabricPackageContract` 以固定 entry 顺序、manifest、零时间戳和 DEFLATED 压缩生成 JAR，并由 `FabricPackageVerifier` 在关闭后复验结构、长度和 SHA-256；重复 entry、非法路径和符号链接均拒绝。package 成功返回 `VERIFIED` 候选，按摘要不覆盖发布；失败隔离在当前 staging，返回稳定诊断。

FR-33 发布编排由 `FabricPublicationWorkflow` 连接 package 候选、`ArtifactPublisher` 和 `ArtifactManifestPublisher`：先发布并复验不可变 artifact，再写入 `VERIFIED` pending 清单和稳定 `FabricPublicationSummary` sidecar，最后以不覆盖语义提交 `COMMITTED`。summary sidecar 记录 target、toolchain、mapping、provenance、输入身份和 artifact 结果事实，不修改通用 FR-25 manifest v1，也不把摘要身份混入 input key 或 artifact digest。

Fabric 任务由插件固定注册，可发现；`loom.fabricBuild.enabled` 默认关闭，控制执行而非注册。既有本地链的验收见 [FR-27 本地记录](docs/specs/phase-8-fabric-target.md#813-fr-27-受控本地验收记录)，不覆盖正式来源模式。

<a id="fr-10b-正式来源构建"></a>

### FR-27 正式来源构建

普通 `loomBuildFabric` 仅在启用的 `real` 模式接入 `loomFabricPrepare`，不依赖映射锁更新任务。准备阶段在执行期只读重放独立 v2 锁，验证 Mojang client、Fabric Loader 与编译依赖，输出结构化的构件与来源 facts；server 只保留 descriptor。第一切片编译消费已校验的 classpath 和显式 `sourceRoots`（`official`），Worker 按已验证映射将产物转为 `intermediary`；其历史验收不覆盖后续 Overlay 接线，仍不提供 Yarn/named 编译视图。

任务以托管属性和 `TaskProvider` 传递输入输出。配置阶段不请求官方游戏或映射 HTTP 来源，也不启动进程；默认关闭或只运行 `help` 时不解析 Fabric 工具依赖、不准备构件。正式模式有有效锁且调度 remap 时，Gradle 可解析已声明的 tiny-remapper 工具配置；`fabricToolchain` 显式选择外置依赖的运行变体，不选 shaded 变体。这与准备任务的官方来源获取不同。engine 不依赖 Gradle；编译与重映射使用公共 Worker API 的 `processIsolation()`，不捕获 `Project`、`Task` 或 `Configuration`。正式 remap Worker 的最大堆为 1 GiB，remap 至多 4 线程。

来源或 `--offline` 守卫失败阻断下游，不产生新的 `COMMITTED`；该状态只证明构件发布。见 [验收记录](docs/specs/phase-8-fabric-target.md#814-fr-27-第一正式来源切片)与锁协议 [ADR-024](docs/adr/decision-register.md#adr-024-fabric-正式来源使用独立-v2-映射锁)。

[FR-45](docs/specs/fr-45-wcpe-client-cache.md) 在正式准备 Worker 增加默认关闭的候选字节来源。Gradle 只传目录定位字符串，不枚举或指纹化缓存树。engine 先走 v2 在线重放和官方元数据，再以安全目录句柄只读取得同版本原始 client 的受限副本，以官方长度、摘要及 JAR 格式校验后进入原私有发布；不能安全取用就走原 GET。其他请求与验证不变，不共写、不硬链接、不添加共享状态或构件身份字段。锁更新、preview 和服务端运行任务不接收候选；服务端现有前置模组构建的 `loomFabricPrepare` 仍遵守同一开关。

<a id="fr-10b-source-overlay-正式链接线切片已验收"></a>

### FR-27 Source Overlay 正式链接线（切片已验收）

本轮按已批准的 Phase 3/ADR-016 接线，不新增 DSL、公共任务、依赖或 manifest Schema。仅 `enabled && mode=real && 合法目标 && sourceRoots 为空` 时把现有 `loomResolveSources` 接到正式准备之前；非空直接根优先，不调度 Overlay，未使用 Overlay 的既有语义保持。解析沿用现有 `versionFamily`/`targetId`、四层根声明与冲突策略；Java/资源均按各自根下逻辑路径选择，元数据多候选在准备前失败，单份 `fabric.mod.json` 不合并。

生产者复用同一次解析和 canonical manifest，在调用唯一工作区物化仅选中视图；不重选、不修改用户源树。compile 通过生产任务的托管目录/文件 Provider 消费视图与 manifest，在 Java 21 process-isolated Worker 内复验正文摘要、选中集合和逐文件摘要，只编译选中 Java、原逻辑路径打入资源。package/publish 接同一 manifest 复验编译审计字段和最终包；`AllinMC-Overlay-Manifest-Sha256` 绑定正文摘要，最终包/summary sidecar 的 Overlay 身份及正式 plan/inputKey 贯通，不混用摘要种类。

合同与验收的单一细化真源见 [§8.15](docs/specs/phase-8-fabric-target.md#815-fr-27-source-overlay-正式链接线)：接线阶段的专项、全量回归、静态检查和联网 Overlay 构件验收分段保留为历史数据，不混用 §8.14 或后续修复计数。Configuration Cache 首存与二次复用由离线 TestKit 实际双跑证明，期间修改选中资源；历史联网仅证明 Isolated Projects 下首次保存及构件发布，SEC-001 修复本轮未联网复跑。原扫描发现的 `SEC-001`（物化限额前整文件读取且无候选预算）已通过解析动作共享预算与流式摘要修复，并完成窄测、专项及独立只读复核。详细预算仅以 [Phase 3 §3.3–§3.4](docs/specs/phase-3-source-overlay.md#33-解析算法) 为真源；不更改既有选择/manifest 身份，不承诺限制 Gradle `@InputFiles` 指纹，也不宣称整仓安全全绿。该切片未发版，不扩展运行时、其他 Loader、通用 `loomBuild`、Yarn、离线缓存复用或正式支持声明。

<a id="fr-10b-2g独立-linux-服务端验证入口"></a>

### FR-34：独立 Linux 服务端验证入口

`loomFabricRunServer` 以托管属性和 `TaskProvider` 读取同项目当次发布结果。Gradle 适配层执行时惰性挑选 Java 21 `JavaLauncher`；engine 独立验证精确元数据、官方 bundler、Loader/服务端库、锁定 Tiny 及已发布模组，在调用独占目录使用结构化参数监督同步子进程。正式构建与服务端共用单件上限 64 MiB 的官方构件传输；元数据、摘要旁车等仍各用更小的请求上限。仅遇到读写 I/O 异常时，对同一已校验的 HTTPS GET 以 HTTP/1.1 重发一次，不改变来源、TLS 信任、字节预算或验证流程，也不重试摘要或中断失败。它不改编译或发布链，无后台运行服务或新的共享锁。配置缓存只保存任务图，不缓存外部进程结果。

只有服务端实际就绪、回环握手成功、该模组初始化探针匹配且受控退出完成，才写独立运行报告。失败留诊断，不提升或撤销构件状态；本机回环和工作区隔离不等于沙箱。开发及实机验收的边界见 [Phase 8 §8.16](docs/specs/phase-8-fabric-target.md#816-fr-34-linux-服务端验证入口)。
