# 产品需求文档（PRD）：AllinMC Loom

> 需求单一真源。本文描述产品目标、范围、验收与路线；细化设计和证据由 [§4 登记](#4-功能需求fr)所链的各 FR 主规格承载。当前结构与公共契约分别见[架构](../ARCHITECTURE.md)和 [API](API.md)，重大决策见[决策登记](adr/decision-register.md)与 [ADR](adr/README.md)。

## 1. 背景与目标

AllinMC Loom 是独立的 Gradle Minecraft 模组开发插件与构建基础设施，目标是在一个简洁 DSL 下支持 Minecraft 1.6–26.x 范围内真实存在且经过验证的 Fabric、Forge、NeoForge 组合。它为多版本、多 Loader 项目提供可解释的版本与映射解析、确定性的源代码覆盖层、原生 Gradle 任务图、隔离执行、不可变构件和机器可读报告。

Phase 0–3 已通过阶段验收，Phase 4–6 已通过本地离线汇总验收。Phase 7 的 engine 能力已有 Linux 进程与文件系统证据；Phase 8 已验证一个精确 Fabric 构建及 Linux 服务端和独立插件候选安装。其余范围按 [FR 登记表](#4-功能需求fr) 分别记录，不推定跨平台或其他目标可用。未正式发版；产品目标中的版本范围不是支持矩阵。

### 非目标

- 不 fork Fabric Loom、Architectury Loom、ForgeGradle 或 Stonecutter。
- 不实现自有字节码 remapper/decompiler，除非后续有明确缺口并完成许可与兼容性评审。
- 不依赖 Gradle 内部 API、反射访问 Gradle 内部实现或修改 Gradle daemon。
- 不承诺所有 Minecraft/Loader/Java 组合可用；权威支持状态由版本数据库和验证证据决定。
- 不引入运行时服务、数据库或强制远程元数据服务。
- 不使用全局构建锁、JAR 锁或共享可变输出路径。

## 2. 角色

- **模组开发者**：通过 `loom {}` 声明 Minecraft、Loader、映射、源覆盖和执行策略。
- **构建与 CI 维护者**：需要可复现、可缓存、可并发运行且可审计的构建计划、报告和事件。
- **AllinMC Loom 维护者**：维护公共 API、版本数据库、后端 SPI、测试矩阵和发布门禁。
- **编码代理/自动化工具**：消费 JSON/NDJSON 计划、进度、诊断和构件清单。

## 3. 用户故事

- 作为模组开发者，我希望只使用一个插件 ID 和一个 DSL，以便声明多个 Minecraft/Loader 目标。
- 作为 CI 维护者，我希望每个目标的解析、跳过原因、映射和工具链都可解释，以便诊断构建结果。
- 作为并发构建执行者，我希望每次调用拥有独立工作区和不可变构件，以便相同目标并行构建不会互相覆盖。
- 作为项目维护者，我希望配置缓存、公共 Gradle API 和 Isolated Projects 约束可验证，以便升级 Gradle 时及时发现回归。

## 4. 功能需求（FR）

本节是**唯一 FR 登记表**。顶层能力和可独立验收的交付切片共用一套纯数字编号：从 `FR-01` 起，至少两位、不足两位时前补零，连续且不复用；新增条目取现有最大编号加一，使用对应的稳定小写 HTML 锚点（如 `fr-44`）。每条都有唯一主规格。下列分阶段表只用于导航，不各自重新编号；前置列记录技术顺序，不授予实施权限。阶段任务、一次性演练和缺陷修复归入对应 FR 的规格或证据，不为同一能力重复编号。

交付状态统一为 **计划 / 开发中 / 已交付@版本**。本地、离线或实机验收属于独立证据，不转成正式交付；只有完成对应验收且纳入正式发布，才写 `已交付@版本`。当前 [`VERSION`](../VERSION) 记录 `0.1.0`，尚无正式发行。需求登记和历史验收不授予实施或扩大验证范围的权限，执行须遵循[范围纪律](../.claude/rules/scope-discipline.md)。

### 顶层 FR（Phase 0–11）

| 编号 | 阶段 | 能力 | 优先级 | 交付状态 | 前置 FR | 已有证据或待办 | 主规格 |
|---|---|---|---|---|---|---|---|
| <a id="fr-01"></a> FR-01 | Phase 0 | SDD 治理、文档导航、版本与许可基线 | P1 | 开发中 | — | 阶段基线已验收；本轮补齐需求与规格治理 | [规格](specs/fr-01-sdd-governance.md) |
| <a id="fr-02"></a> FR-02 | Phase 0 | 注册插件 ID `cn.allinmc.loom` 和 `loom` 扩展 | P1 | 开发中 | FR-01 | 插件骨架及应用测试已验收 | [规格](specs/fr-02-plugin-foundation.md) |
| <a id="fr-03"></a> FR-03 | Phase 1 | Kotlin/Groovy 托管 DSL 与不可变模型 | P1 | 开发中 | FR-02 | 阶段验收通过；声明有效不代表真实目标已支持 | [规格](specs/phase-1-dsl-and-immutable-model.md) |
| <a id="fr-04"></a> FR-04 | Phase 2 | 带来源、校验和和锁定引用的版本数据库快照 | P1 | 开发中 | FR-03 | 本地快照与 fixture 验收通过；不代表生产支持矩阵 | [规格](specs/phase-2-version-database.md) |
| <a id="fr-05"></a> FR-05 | Phase 3 | 确定性的 shared/version/Loader/target 源覆盖解析 | P1 | 开发中 | FR-03 | 选择、冲突、路径与稳定 manifest 已验收 | [规格](specs/phase-3-source-overlay.md) |
| <a id="fr-06"></a> FR-06 | Phase 4 | 自动、可解释、可锁定的映射解析 | P1 | 开发中 | FR-04 | FR-14–FR-16 离线 fixture 汇总验收通过；真实来源另见 FR-31 | [规格](specs/fr-06-mapping-resolution.md) |
| <a id="fr-07"></a> FR-07 | Phase 5 | 纯函数构建规划器、确定性 DAG 及诊断 | P1 | 开发中 | FR-04、FR-05、FR-16 | FR-17–FR-19 本地离线汇总验收；只规划，不执行 | [规格](specs/fr-07-build-planner.md) |
| <a id="fr-08"></a> FR-08 | Phase 6 | 原生 Gradle 任务图适配与 Worker 执行 | P1 | 开发中 | FR-19 | FR-20–FR-22 本地离线汇总验收，仅 fixture 入口 | [规格](specs/fr-08-gradle-execution.md) |
| <a id="fr-09"></a> FR-09 | Phase 7 | 独占工作区、不可变构件发布和故障恢复 | P1 | 开发中 | FR-08 | engine 与 Linux 进程验收已落地；NTFS/APFS 仍待实测 | [规格](specs/fr-09-artifact-engine.md) |
| <a id="fr-10"></a> FR-10 | Phase 8 | 后端 SPI 与首个真实现代目标 | P2 | 开发中 | FR-24、FR-25 | 首个 Linux Fabric 目标通过单目标技术验收；非正式支持 | [规格](specs/fr-10-backends-first-target.md) |
| <a id="fr-11"></a> FR-11 | Phase 9 | 独立接入 Fabric、Forge、NeoForge 后端 | P2 | 计划 | FR-27 | 未启动；先复核 Fabric 门禁、确认范围，逐个验证确切组合 | [规格](specs/fr-11-loader-expansion.md) |
| <a id="fr-12"></a> FR-12 | Phase 10 | 历史工具链与一个代表性 legacy 目标 | P2 | 计划 | FR-11 | 未启动；目标/工具版本与许可待选定 | [规格](specs/fr-12-legacy-toolchains.md) |
| <a id="fr-13"></a> FR-13 | Phase 11 | 通用任务、机器可读接口与完整发行门禁 | P3 | 计划 | FR-11、FR-12 | fixture 计划和本地候选可复用但不是完整通用交付 | [规格](specs/fr-13-agent-and-release.md) |

### FR-06 Phase 4 分解（范围已确认）

严格顺序 `FR-14 → FR-15 → FR-16`。本期只用离线 fixture provider，不下载真实映射、不反编译或重映射；canonical provenance 不能包含机器绝对路径。真实 provider 接入有独立门禁，不由 fixture 支持状态推导。

| 编号 | 阶段 | 能力 | 优先级 | 交付状态 | 前置 FR | 已有证据或待办 | 主规格 |
|---|---|---|---|---|---|---|---|
| <a id="fr-14"></a><a id="fr-06a"></a> FR-14 | Phase 4 | Mapping Provider SPI 与离线 fixture 值模型 | P1 | 开发中 | FR-04 | 本地验收；机密路径修复和可移植性探针已验证 | [规格](specs/phase-4-mapping-provider-spi.md) |
| <a id="fr-15"></a><a id="fr-06b"></a> FR-15 | Phase 4 | 确定性候选选择、校验和与可解释决策 | P1 | 开发中 | FR-14 | 本地验收；锁定优先、评分、歧义拒绝和实际字节校验 | [规格](specs/phase-4-mapping-resolver.md) |
| <a id="fr-16"></a><a id="fr-06c"></a> FR-16 | Phase 4 | 项目映射锁、只读重放和显式更新 | P1 | 开发中 | FR-15 | 本地验收；`loomValidate` 只读，`loomUpdateLock` 主动更新，失败保旧锁 | [规格](specs/phase-4-mapping-lockfile.md) |

### FR-07 Phase 5 分解（严格依赖链）

严格顺序 `FR-17 → FR-18 → FR-19`。三项已有本地离线汇总验收；规划器不依赖 Gradle、文件、网络或进程，不调度构建。

| 编号 | 阶段 | 能力 | 优先级 | 交付状态 | 前置 FR | 已有证据或待办 | 主规格 |
|---|---|---|---|---|---|---|---|
| <a id="fr-17"></a><a id="fr-07a"></a> FR-17 | Phase 5 | Planner 不可变输入/输出与目标解析 | P1 | 开发中 | FR-04、FR-05、FR-16 | 本地验收；数据库、Java、映射、Overlay、后端能力分目标判定 | [规格](specs/phase-5-build-planner.md) |
| <a id="fr-18"></a><a id="fr-07b"></a> FR-18 | Phase 5 | 确定性 DAG、全图校验和循环诊断 | P1 | 开发中 | FR-17 | 本地验收；无效声明只排除对应目标，结构错误拒绝整图 | [规格](specs/phase-5-build-dag.md) |
| <a id="fr-19"></a><a id="fr-07c"></a> FR-19 | Phase 5 | 规范 JSON 计划、v1 Schema 与 `planSha256` | P1 | 开发中 | FR-18 | 本地验收；调用 ID 不进内容摘要，写盘接线由 FR-20 实现 | [规格](specs/phase-5-build-plan-json.md) |

### FR-08 Phase 6 分解（严格依赖链）

严格顺序 `FR-20 → FR-21 → FR-22`，已有[本地离线汇总验收](../CHANGELOG.md#phase-6-本地离线汇总验收)。配置期只接固定 `TaskProvider` 和静态依赖；执行期消费受验计划，不动态建图。两入口均限 `unverified` fixture，不注册正式 `loomBuild` 或接真实工具链。

| 编号 | 阶段 | 能力 | 优先级 | 交付状态 | 前置 FR | 已有证据或待办 | 主规格 |
|---|---|---|---|---|---|---|---|
| <a id="fr-20"></a><a id="fr-08a"></a> FR-20 | Phase 6 | `loomPlan` 适配和原子发布完整计划 | P1 | 开发中 | FR-19 | 本地验收；仅执行期读本地输入，失败不写部分计划 | [规格](specs/phase-6-plan-task.md) |
| <a id="fr-21"></a><a id="fr-08b"></a> FR-21 | Phase 6 | DAG 到固定执行骨架及失败隔离 | P1 | 开发中 | FR-20 | 本地验收；`loomBuildFixture` 只跑经过重放校验的槽位 | [规格](specs/phase-6-execution-skeleton.md) |
| <a id="fr-22"></a><a id="fr-08c"></a> FR-22 | Phase 6 | Worker 三档隔离、资源预算与 `failFast` | P1 | 开发中 | FR-21 | 本地验收；同骨架接 Worker，`failFast` 使用 Gradle 原生失败 | [规格](specs/phase-6-worker-execution.md) |

<a id="fr-09-phase-7-分解严格依赖链fr-09a-已单项验收"></a>

### FR-09 Phase 7 分解（严格依赖链，FR-23 已单项验收）

严格顺序 `FR-23 → FR-24 → FR-25`。Linux 已有半写/`started` 后中断、清理失败、非零退出及同输入与不同输入各 32 个 JVM 证据；范围不外推到 NTFS、APFS 或断电耐久性。跨平台 CI 配置只是一条验收路径。本批不接通用 `loomBuild`、远程缓存、自动清扫或通用公开报告。

| 编号 | 阶段 | 能力 | 优先级 | 交付状态 | 前置 FR | 已有证据或待办 | 主规格 |
|---|---|---|---|---|---|---|---|
| <a id="fr-23"></a><a id="fr-09a"></a> FR-23 | Phase 7 | 规范输入键、分域白名单和 SHA-256 | P1 | 开发中 | FR-08 | 本地离线单项通过；纯值，不写文件或寻址对象 | [规格](specs/phase-7-cache-key.md) |
| <a id="fr-24"></a><a id="fr-09b"></a> FR-24 | Phase 7 | 工作区认领、完整性验证与不可覆盖发布 | P1 | 开发中 | FR-23 | engine Linux 通过；共享安全不可用时保有独立副本；跨平台待验 | [规格](specs/phase-7-artifact-publication.md) |
| <a id="fr-25"></a><a id="fr-09c"></a> FR-25 | Phase 7 | 调用清单、故障分类和显式恢复流程 | P1 | 开发中 | FR-24 | C1/C2 及 Linux C3 通过；其余文件系统只接门禁路径，未运行验收 | [规格](specs/phase-7-invocation-recovery.md) |

### FR-10 Phase 8 分解（严格串行依赖）

先完成 fixture SPI，再打通固定目标。唯一真实目标仍是 Minecraft `1.21.11` + Fabric Loader `0.20.1`、Java 21。`real` 默认关闭；正式编译是 `official → intermediary`，有独立 v2 映射锁、来源校验和可选 Source Overlay。Linux 服务端 G7/G8 与插件 Maven 候选安装是两份证据，后者不验证构建或运行模组。现行正式输入仍按 ADR-024 仅在线；保留原 v1、preview 和 fixture 行为。客户端、Windows/macOS、其他版本/Loader、正式分发与稳定支持均未取得对应验收或审批。

| 编号 | 阶段 | 能力 | 优先级 | 交付状态 | 前置 FR | 已有证据或待办 | 主规格 |
|---|---|---|---|---|---|---|---|
| <a id="fr-26"></a><a id="fr-10a"></a> FR-26 | Phase 8 | 后端 SPI、纯值能力和四角色工具链 | P2 | 开发中 | FR-24、FR-25 | 本地离线已验收；fixture registry 不证明真实目标 | [规格](specs/phase-8-backend-spi.md) |
| <a id="fr-27"></a><a id="fr-10b"></a> FR-27 | Phase 8 | 首个真实 Fabric 构建与单目标验收 | P2 | 开发中 | FR-26 | Linux 实机与本地插件候选分别通过；不扩大支持矩阵 | [规格](specs/phase-8-fabric-target.md) |
| <a id="fr-28"></a><a id="fr-10b-2a"></a> FR-28 | Phase 8 | 官方来源、Provider、工具 API 和许可门禁 | P2 | 开发中 | FR-26 | 选定组合的来源和工具门禁已审；正式分发另审 | [规格](specs/fr-10b-2a-source-approval.md) |
| <a id="fr-29"></a><a id="fr-10b-2b"></a> FR-29 | Phase 8 | 执行期获取元数据与来源验证 | P2 | 开发中 | FR-28 | engine 受控验证及正式准备链覆盖；不在配置期请求 | [规格](specs/fr-10b-2b-metadata.md) |
| <a id="fr-30"></a><a id="fr-10b-2c"></a> FR-30 | Phase 8 | 调用级下载、存放和实际字节验证 | P2 | 开发中 | FR-29 | 原构件长度、摘要、归档与路径验证已落地；不等于跨调用离线输入复用 | [规格](specs/fr-10b-2c-verified-artifacts.md) |
| <a id="fr-31"></a><a id="fr-10b-2d"></a> FR-31 | Phase 8 | 官方映射 Provider、独立 v2 锁与 remap 决策 | P2 | 开发中 | FR-29、FR-30 | 正式普通构建只读重放，fixture v1 不变；无 Yarn/named 扩展 | [规格](specs/fr-10b-2d-official-mappings.md) |
| <a id="fr-32"></a><a id="fr-10b-2e"></a> FR-32 | Phase 8 | 编译、隔离重映射、确定性打包与 Overlay | P2 | 开发中 | FR-30、FR-31、FR-05 | Java 21 真实链与确定性归档、Overlay 已分段验收 | [规格](specs/fr-10b-2e-compile-remap-package.md) |
| <a id="fr-33"></a><a id="fr-10b-2f"></a> FR-33 | Phase 8 | 已验证模组构件及调用清单发布 | P2 | 开发中 | FR-32、FR-24、FR-25 | `VERIFIED → COMMITTED` 已验证；状态不证明 Minecraft 已运行 | [规格](specs/fr-10b-2f-artifact-commit.md) |
| <a id="fr-34"></a><a id="fr-10b-2g"></a> FR-34 | Phase 8 | 独立 Linux 服务端运行与健康验证 | P2 | 开发中 | FR-33 | 真实就绪、模组加载、回环与受控退出通过；客户端另列 | [规格](specs/fr-10b-2g-linux-server-smoke.md) |
| <a id="fr-35"></a><a id="fr-10b-2h"></a> FR-35 | Phase 8 | 正式 Gradle 接线和本地插件 Maven 候选门禁 | P2 | 开发中 | FR-33 | 同次严格生产与独立安装双跑已验；手动工作流仅静态核对 | [规格](specs/fr-10b-2h-gradle-candidate-gate.md) |
| <a id="fr-36"></a><a id="fr-10b-3"></a> FR-36 | Phase 8 | 锁定正式 Fabric 编译输入的离线复用 | P2 | 计划 | FR-31、FR-35 | **执行阻塞**；登记双锁/显式预热方案，不改变现行仅在线行为，不解锁 | [规格](specs/fr-10b-3-locked-offline-reuse.md) |
| <a id="fr-37"></a><a id="fr-10b-4"></a> FR-37 | Phase 8 | 固定 Fabric 目标的独立客户端 smoke | P2 | 计划 | FR-34 | 运行与验收未授权；GUI/健康信号和入口待定，服务端证据不能代替 | [规格](specs/fr-10b-4-client-smoke.md) |
| <a id="fr-45"></a> FR-45 | Phase 8 | 正式在线准备只读复用 WCPE 布局的官方 client JAR | P2 | 开发中 | FR-29、FR-30、FR-31、FR-35 | 受控命中只省一次 GET、规范结果与直下一致；接线及守卫已隔离验证，标准门禁和真实命中待验，不解锁 FR-36 | [规格](specs/fr-45-wcpe-client-cache.md) |

<a id="fr-1113-phase-911-规划"></a>

### FR-11–FR-13 Phase 9–11 规划

FR-38–FR-41 保留原计划的技术顺序和范围。Phase 9 首次 Fabric 通用适配仍只使用 Phase 8 的同一组合；更多版本属于逐目标评审的路线，不是已选目标。Phase 11 复用既有离线 JSON 和候选检查，不把局部能力算作统一入口或正式发行。

| 编号 | 阶段 | 能力 | 优先级 | 交付状态 | 前置 FR | 已有证据或待办 | 主规格 |
|---|---|---|---|---|---|---|---|
| <a id="fr-38"></a><a id="fr-11a"></a> FR-38 | Phase 9 | 共享后端 Provider registry 和执行适配契约 | P2 | 计划 | FR-27 | 真实来源、映射锁与服务端给首期门槛；未授权启动通用接线 | [规格](specs/fr-11a-backend-registry.md) |
| <a id="fr-39"></a><a id="fr-11b"></a> FR-39 | Phase 9 | 把现有 Fabric 目标接入通用后端 | P2 | 计划 | FR-38 | 不新增第二个 Fabric 版本；必须重验真实路径和失败隔离 | [规格](specs/fr-11b-fabric-adapter.md) |
| <a id="fr-40"></a><a id="fr-11c"></a> FR-40 | Phase 9 | Forge 一个现代目标的独立后端 | P2 | 计划 | FR-39 | 目标、来源、映射、工具库、安装资料和运行类型待选定/验证 | [规格](specs/fr-11c-forge-target.md) |
| <a id="fr-41"></a><a id="fr-11d"></a> FR-41 | Phase 9 | NeoForge 一个现代目标的独立后端 | P2 | 计划 | FR-40 | 不假冒 Forge 版本分支；需独立元数据、运行、依赖和可验结果 | [规格](specs/fr-11d-neoforge-target.md) |
| <a id="fr-42"></a><a id="fr-13a"></a> FR-42 | Phase 11 | 统一 JSON/NDJSON 计划、进度、诊断与执行结果 | P3 | 计划 | FR-19、FR-12 | fixture 规范 JSON 已有，通用报告/进度事件未接 | [规格](specs/fr-13a-machine-interface.md) |
| <a id="fr-43"></a><a id="fr-13b"></a> FR-43 | Phase 11 | 通用 `loomBuild` / `loomVerify` / `loomReport` 与计划入口演进 | P3 | 计划 | FR-42、FR-41 | 三个通用任务未注册；保留现有专用入口与显式锁更新 | [规格](specs/fr-13b-unified-tasks.md) |
| <a id="fr-44"></a><a id="fr-13c"></a> FR-44 | Phase 11 | 分层验证、支持矩阵与正式发行门禁 | P3 | 计划 | FR-43、FR-12、FR-35 | 已有本地候选/工作流配置；托管、分发材料及正式发行仍需真实证据与授权 | [规格](specs/fr-13c-release-gates.md) |

## 5. 非功能需求（NFR）

- **Gradle 兼容性**：只使用现代公共 Gradle API；配置缓存兼容是强制要求，Isolated Projects 是一等设计约束和 CI 目标，但在 Gradle 仍为 incubating 时不宣称稳定。
- **确定性**：相同 DSL、锁文件、元数据快照、源树、依赖和工具链身份必须生成相同的规范化计划。
- **并发安全**：独立目标可独立调度；相同输入允许重复并行执行；任何执行不得写入其他调用的工作区。
- **可复现性**：映射、Loader、数据库快照和后端工具链必须可追踪、可校验和可锁定。
- **安全性**：外部元数据、归档、路径和工具输入必须校验来源、校验和、路径边界与格式；禁止凭据进入源码、日志和构件。
- **可诊断性**：跳过、回退、能力缺失和失败必须有稳定错误码、文本解释和机器可读输出。
- **可维护性**：公共模型/规划器不依赖 Gradle Project/Task；模块依赖方向保持单向。

## 6. 验收标准

1. SDD 治理文档、ADR、规则、许可、版本和忽略配置完整；除显式模板外无待替换占位符。Phase 0–11 均有登记项；FR 编号、主规格和反向链接一一对应，前置关系无循环。
2. 每个阶段和子 FR 以其主规格声明范围、非目标、前置和可独立核验的判据。Phase 4 仅验证离线映射契约，不包含真实映射来源或后端。实施、实机、联网与 CI 的授权与登记状态分开。
3. 插件应用、DSL、版本数据库、覆盖层、映射、规划器、执行适配器、构件并发和后端能力按相应规格提供自动化及适用集成证据。按实际通过、失败、跳过、未跑分别记账，并保留命令和环境；不拿历史或其他路径证据代替本次验收。
4. `validatePlugins`、TestKit 配置缓存复用、Isolated Projects 冒烟测试、并发和跨平台文件系统按阶段纳入验收。工作流配置或静态校验不当作平台上实际运行的通过证据。
5. 稳定目标必须有精确元数据解析、编译/打包、构件校验、Loader 元数据校验，以及所声明的客户端/服务端对应独立运行证据。候选安装、模组构件发布和运行支持三者分别确认。
6. 机器可读计划、报告、事件与调用清单按 FR-13 各自的契约与阶段证据交付。发版前保持开发中或计划状态；正式发布和支持矩阵的状态不从本地候选推导。

## 7. 分期（路线）

阶段导航仅以本节分期和 [§4 登记](#4-功能需求fr)的「阶段」列为准。从该列定位 Phase 0–11，再进入对应 FR 的唯一主规格查看范围、非目标、前置与验收判据。

- **第一期（MVP）**：Phase 0–6，[FR-01](#fr-01) 至 [FR-08](#fr-08)。基础各期已按规定范围验收，未正式发版。[FR-05](#fr-05) 是独立源覆盖解析，不包含 Phase 8 的正式 Fabric 编译接线；Phase 4–6 的验收限于各自的本地离线契约。
- **第二期**：Phase 7–9，[FR-09](#fr-09) 不可变构件引擎、[FR-10](#fr-10) 首个现代目标和 [FR-11](#fr-11) Loader 扩展。Phase 7 的 Linux 验收不能代替 NTFS/APFS 实测。当前技术节点为 Phase 8、固定 Fabric 单目标，构件、服务端与候选安装证据分开；[锁定正式构件离线复用](#fr-36)仍阻塞，[客户端验收](#fr-37)未授权。Phase 9 未启动，逐目标审核精确来源、工具链与运行证据。
- **第三期**：Phase 10–11，[FR-12](#fr-12) 只选一个可核验的代表性历史目标，[FR-13](#fr-13) 对应通用入口、机器接口与[分层发行门禁](#fr-44)。均未启动；计划任务名不是可运行命令，门禁设计不是运行或发行证据。

实际执行须符合当次[授权范围](../.claude/rules/scope-discipline.md)，不能由阶段进度、规格登记或先前验收自动解锁。

## 8. 术语表

- **Loader**：Fabric、Forge 或 NeoForge 等 Minecraft 模组加载器。
- **源覆盖层（Source Overlay）**：按 shared、Minecraft 版本族、Loader、精确目标优先级选择有效源文件的机制。
- **规划器（Planner）**：把不可变配置和锁定元数据转换为确定性构建 DAG 的纯组件。
- **后端 SPI**：面向 Loader/版本族的公共能力与构建步骤扩展接口。
- **调用工作区**：一次 Gradle 调用独占的临时工作与输出目录。
- **不可变构件**：发布后不覆盖、以内容身份和校验和引用的构件对象。
- **Configuration Cache**：Gradle 配置缓存能力。
- **Isolated Projects**：Gradle 的项目隔离能力，当前仍为 incubating。
