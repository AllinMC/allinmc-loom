<a id="功能规格phase-5-fr-07a-planner-不可变输入输出模型与目标解析"></a>

# 功能规格：Phase 5 FR-17 Planner 不可变输入输出模型与目标解析
> 主需求：[FR-17](../PRD.md#fr-17)
> 状态：FR-17 已通过本机离线验收（2026-11-18，未发版）　·　阶段：Phase 5　·　原验收工作区：master（未创建提交）。

## 1. 背景与目标

Phase 4 已提供可解释、可锁定的离线映射解析与项目锁文件，但尚无组件把 DSL、版本数据库、映射、源覆盖和后端能力组合成统一的目标解析结果。FR-17 建立 Phase 5 Planner 的纯值边界：输入已验证的不可变快照和显式 fixture 能力，输出已解析目标或结构化跳过结果。

本规格只覆盖 Planner 的输入/输出模型和目标解析，不生成 DAG、不输出最终计划 JSON、不注册 Gradle 任务、不执行构建。

## 2. 范围

### 2.1 范围内

- 在 `api-model` 中增加 Planner 的不可变请求、目标身份、能力、Java 角色可用性、解析目标、跳过目标和结构化诊断模型。
- 在 `engine` 中实现不依赖 Gradle API、网络、文件写入或外部进程的纯目标解析器。
- 使用现有 `LoomSnapshot`、`VersionDatabaseSnapshot`、`VersionRecord`、`MappingResolutionDecision`、`OverlayManifest` 和 Phase 4 锁定身份作为输入事实。
- 对每个请求目标绑定版本数据库记录，检查状态、Loader、Java 角色、映射、Overlay 和后端 fixture capability。
- 输出 resolved targets、skipped targets 和稳定诊断；一个目标缺失能力不得阻断无关目标。
- 将未验证 fixture 与缺失真实后端能力明确表示为诊断或跳过，不伪造 stable 支持。

### 2.2 不做

- 不实现 FR-18 的节点、边、拓扑排序、环检测或 DAG 构建。
- 不实现 FR-19 的 canonical JSON 计划、Schema、`planSha256` 或 `loomPlan` 任务。
- 不新增 Gradle 任务、TaskProvider、Worker、BuildService、Project/Task 依赖或配置阶段 I/O。
- 不访问网络、不读取外部映射/后端文件、不启动编译器、重映射器或 Minecraft。
- 不实现真实 Fabric、Forge、NeoForge 或 Minecraft backend；后端能力只通过显式 fixture capability 输入表达。
- 不改变现有 `MappingProvider`、锁文件或 Source Overlay 公共契约。

## 3. 设计

### 3.1 模块边界

| 模块 | FR-17 变更 | 约束 |
|---|---|---|
| `api-model` | Planner 输入/输出值模型、诊断码、状态枚举 | 纯 Java 17；只含不可变值，不含 Gradle、Path、线程或句柄 |
| `engine` | 目标解析器与纯单元测试 | 只消费内存快照和显式能力；不写文件、不联网 |
| `gradle-plugin` | 不变更 | `loomPlan` 留给 FR-19/Phase 6 边界，FR-17 不注册任务 |

Planner 解析器的依赖方向保持 `gradle-plugin -> engine -> api-model`。Planner 不反向依赖 Gradle，也不调用现有 Gradle 任务。

### 3.2 Planner 请求

新增不可变 `PlannerRequest`，建议字段如下：

- `LoomSnapshot snapshot`：已通过 Phase 1 校验的 DSL 快照。
- `VersionDatabaseSnapshot database`：已通过 Phase 2 Schema、provenance 和摘要校验的数据库快照。
- `List<PlannerTargetInput> targetInputs`：每个请求目标对应的离线解析输入。
- `JavaAvailability javaAvailability`：调用方明确提供的 host/compiler/worker/runtime 可用版本，不由 Planner 探测 JDK。
- `PlannerPolicy policy`：目标状态、未验证目标和能力缺失的处理策略。

`PlannerRequest` 在构造时防御性复制并按目标身份稳定排序；不保存数据库文件路径、工作区路径、当前时间或调用 ID。

### 3.3 目标输入与身份

新增 `PlannerTargetInput`，用于把请求目标需要的 Phase 4 结果和后端 fixture 能力绑定到同一目标：

- `String recordId`：版本数据库记录 ID。
- `MappingResolutionDecision mapping`：FR-15 的解析决策；锁定模式必须来自 FR-16 的选中身份。
- `OverlayManifest overlay`：Phase 3 的稳定 manifest。
- `BackendCapabilitySnapshot backend`：显式 fixture 后端能力；允许为空，表示当前没有可用后端。

`PlannerTargetInput` 不重复保存 Minecraft/Loader 字符串；这些值必须从数据库 `VersionRecord` 和 `LoomTarget` 绑定结果得到，避免两个来源漂移。

新增 `PlannerTargetIdentity`，至少包含：

- `minecraftVersion`
- `loaderId`
- `loaderVersion`
- `backendProfile`
- `mappingIdentity`

`mappingIdentity` 使用选中映射的 provider、版本、源/目标命名空间和 content SHA-256；不使用整份 AUTO 决策摘要作为目标基础身份。Overlay manifest 的 content SHA-256、Java 角色和 backend profile 在解析结果中保留，供 FR-18、FR-19 使用。

### 3.4 Java 与 backend capability

新增 `JavaAvailability`：

- `int hostJava`
- `Set<Integer> compilerJavas`
- `Set<Integer> runtimeJavas`
- `Set<Integer> workerJavas`

集合按数值稳定排序并不可修改。Planner 只比较 `VersionRecord.java()` 的要求；缺少或不满足角色时跳过目标，不尝试安装、发现或启动 Java。

新增 `BackendCapabilitySnapshot`：

- `String backendId`
- `String profileVersion`
- `Set<String> capabilities`
- `Set<String> plannedNodeTypes`
- `boolean remapRequired`

FR-17 只检查能力是否显式存在，不根据 backend ID 推断能力。策略要求后端或指定能力而输入未提供后端时，生成稳定跳过诊断。只有 `requireBackend=false` 且 `requiredBackendCapabilities` 为空时才允许省略后端，此时 `ResolvedTarget.backend` 和 `identity.backendProfile` 均为 `null`，不使用数据库后端名称替代。排序键用空字段区分缺失与任何合法的非空白 profile；不生成“看起来支持”的 backend 节点。能力集合按字符串稳定排序并不可修改。

### 3.5 Planner policy

新增 `PlannerPolicy`：

- `Set<DatabaseStatus> allowedStatuses`
- `boolean allowUnverified`
- `boolean requireBackend`
- `Set<String> requiredBackendCapabilities`

默认策略：允许 `experimental`、`preview`、`stable`，不允许 `deprecated`、`unsupported`；`allowUnverified=false`；`requireBackend=true`；后端能力集合为空。策略只影响目标是否可进入解析结果，不在 FR-17 内执行 `failFast` 或并发。

### 3.6 解析输出

新增 `PlannerResolution`：

- `List<ResolvedTarget> resolvedTargets`
- `List<SkippedTarget> skippedTargets`
- `List<PlannerDiagnostic> diagnostics`

列表按 `PlannerTargetIdentity` 或稳定 `targetId` 排序，构造后不可修改。FR-18 将消费 `resolvedTargets`，FR-19 将序列化完整解析结果。

新增 `ResolvedTarget`：

- `PlannerTargetIdentity identity`
- `String recordId`
- `VersionRecord versionRecord`
- `MappingResolutionDecision mapping`
- `OverlayManifest overlay`
- `BackendCapabilitySnapshot backend`
- `JavaAvailability javaAvailability`

`ResolvedTarget` 不包含 Gradle 对象、文件路径或可变缓存状态。

新增 `SkippedTarget`：

- `String targetId`
- `String recordId`（若尚未绑定可为空）
- `List<PlannerDiagnostic> diagnostics`

### 3.7 稳定诊断

新增 `PlannerDiagnosticCode`，第一批固定以下 code：

- `AICL-TARGET-UNAVAILABLE`：请求目标没有数据库记录。
- `AICL-TARGET-STATUS-NOT-ALLOWED`：目标状态不符合 PlannerPolicy。
- `AICL-TARGET-UNVERIFIED`：目标为 unverified 且策略未允许。
- `AICL-LOADER-NO-RELEASE`：Loader 记录缺失或 Loader 身份不匹配。
- `AICL-JAVA-TOOLCHAIN-MISSING`：host/compiler/runtime/worker 任一角色不满足。
- `AICL-MAPPING-NO-PATH`：缺少可用映射决策或映射决策不完整。
- `AICL-OVERLAY-MISSING`：目标没有稳定 Source Overlay manifest。
- `AICL-BACKEND-CAPABILITY-MISSING`：缺少 backend 或声明能力不足。
- `AICL-TARGET-INPUT-DUPLICATE`：同一 recordId 或目标身份重复输入。

新增 `PlannerDiagnostic`：

- `PlannerDiagnosticCode code`
- `String targetId`
- `String fieldPath`
- `String message`

`message` 必须是稳定中文解释；诊断不携带异常堆栈、绝对路径、时间、PID 或随机 ID。每个跳过目标至少有一条诊断；同一目标的诊断按 code、fieldPath 稳定排序。

### 3.8 目标解析顺序

Planner 对每个 `LoomSnapshot.targets()` 按声明快照中的目标身份解析，但输出顺序固定。每个目标按照以下顺序检查：

1. 请求目标是否重复，是否能绑定唯一 `VersionRecord`。
2. Minecraft 与 Loader 是否精确匹配数据库记录。
3. 记录状态是否允许，`unverified` 是否被策略允许。
4. Loader 版本与记录身份是否完整。
5. host/compiler/runtime/worker Java 角色是否满足。
6. 是否存在与 `recordId` 匹配的 mapping decision；其 selected resolution 与目标身份是否完整。
7. 是否存在目标 Overlay manifest，且 manifest target/minecraft/loader 身份一致。
8. 按策略检查 backend 是否必需；提供的 backend 必须匹配记录并满足 `requiredBackendCapabilities`。

任一步骤失败，目标进入 `SkippedTarget`；解析器仍继续处理其他目标。没有任何目标可解析时返回空 resolved 列表和完整 diagnostics，不构造虚假计划节点。

## 4. 任务拆分

- [x] 在 `api-model` 增加 PlannerRequest、PlannerTargetInput、PlannerTargetIdentity、JavaAvailability、BackendCapabilitySnapshot、PlannerPolicy、PlannerResolution、ResolvedTarget、SkippedTarget、PlannerDiagnostic 和诊断码。
- [x] 为所有模型添加空值校验、防御性复制、稳定排序和不可变性测试。
- [x] 在 `engine` 增加纯目标解析器；覆盖单目标、双目标、部分跳过、重复目标、状态、Java、映射、Overlay、backend capability 和未验证策略。
- [x] 验证目标/输入声明顺序变化不改变解析输出顺序、身份和诊断排序。
- [x] 验证 `api-model`/`engine` 不引用 Gradle API、文件 I/O、网络或外部进程。
- [x] 同步 `docs/PRD.md`、`ARCHITECTURE.md`、`docs/API.md` 和 `CHANGELOG.md`；明确 FR-18 DAG、FR-19 JSON 计划、Phase 6 任务接线尚未实现。
- [x] 运行受影响模块单测和现有全量回归；不注册 `loomPlan`，不进入 FR-18。

## 5. 验收标准

- PlannerRequest 及其所有子模型在 `api-model` 独立编译，所有集合/映射不可变且按契约稳定排序，不携带 Gradle/API/Path/线程/缓存句柄。
- 相同快照和语义输入仅改变列表、集合或 provider 声明顺序时，PlannerResolution 的目标身份、resolved/skipped 顺序和 diagnostics 顺序完全一致。
- 数据库中不存在的目标、重复目标、Loader/记录不匹配、状态不允许、unverified 未获允许、Java 角色不足、mapping 缺失、Overlay 缺失、必需的 backend 缺失或能力不足均产生稳定诊断和可定位 fieldPath；一个目标跳过不影响其他目标。
- resolved target identity 至少包含 Minecraft、Loader、Loader version、backend profile 和 mapping lock identity；不能只包含 Minecraft 版本。
- 默认缺少 backend 的目标必须跳过并返回 `AICL-BACKEND-CAPABILITY-MISSING`；仅按 §3.4 显式允许无后端时，可返回不带 backend profile 的稳定目标身份。这不表示后端可执行，不生成占位节点。
- Planner 不访问网络、不读写文件、不启动进程、不依赖 Gradle API；FR-18 的 DAG、FR-19 的 JSON 计划和 `loomPlan` 任务没有提前实现。
- 单元测试覆盖至少一个可解析 fixture 目标、两个独立目标、一个跳过目标和全量跳过；相关模块测试与既有 Phase 0–4 回归通过。

## 6. 风险 / 待定

- 当前数据库 fixture 的 backend/Loader/Java 角色可能为 null 或 unverified；测试必须明确这些目标默认跳过，不得伪装成真实支持。
- `MappingResolutionDecision` 当前不直接携带目标身份；Planner 必须通过 `recordId`/目标输入绑定校验，不能仅信任 mapping provider 字段。
- `OverlayManifest` 目前是单目标 manifest；多目标规划只允许按 target identity 关联，不在 FR-17 自动合并 Overlay。
- FR-18 将在 `ResolvedTarget` 上生成节点和边；FR-17 不提前添加 node/edge 字段，避免把 DAG 结构锁死在目标解析模型中。
- FR-19 将定义计划 JSON Schema、invocation planId 与 content digest；FR-17 不实现序列化器或摘要字段。
