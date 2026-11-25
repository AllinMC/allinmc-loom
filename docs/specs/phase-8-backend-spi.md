<a id="fr-10a后端-spi-与能力工具链模型"></a>

# FR-26：后端 SPI 与能力/工具链模型

> 主需求：[FR-26](../PRD.md#fr-26)
>
> 状态：开发中。`engine` / `api-model` 的纯值 SPI 已通过本地离线验收，未发版。P2 / Phase 8 · 上位规格：[FR-10 后端与首个目标](fr-10-backends-first-target.md) · 前置：[FR-24](phase-7-artifact-publication.md)、[FR-25](phase-7-invocation-recovery.md) 的 engine 边界。真实 Fabric 的后续接线和验收另见 [FR-27](phase-8-fabric-target.md)，不计入 FR-26。

## 1. 背景与目标

立项时，`api-model` 只有 Planner 使用的 `BackendCapabilitySnapshot` fixture 快照。FR-26 在此基础上建立不依赖 Gradle 的纯值后端契约，明确支持性、Java 四角色、remap/non-remap 决策、能力和执行步骤；Planner 继续消费既有快照，真实执行不由本 SPI 验收证明。

本 FR 只建立 SPI、模型、fixture backend 和稳定诊断；不联网、不下载、不启动外部工具、不读取 Project/Task/Configuration，不实现真实 Fabric/Forge/NeoForge 支持。

## 2. 范围

### 2.1 范围内

- `api-model` 不可变 backend 请求、支持性结果、能力、工具链描述、typed step 和稳定诊断模型；
- `engine` 纯值 backend registry/resolver 与 fixture backend；
- 能力缺失、目标不匹配、Java 四角色不足、remap 决策冲突和未知 step 的结构化失败；
- 稳定 canonical 投影/摘要（如需要）和测试 fixture；
- 与现有 Planner `BackendCapabilitySnapshot` 的明确适配边界，不改变既有计划 JSON 字节。

### 2.2 明确不做

- 不接 Gradle plugin 任务、Worker、BuildService 或正式 `loomBuild`；
- 不联网、不下载 Mojang/Fabric 元数据、不启动 Java/编译器/游戏进程；
- 不声明 Minecraft/Fabric/Forge/NeoForge 真实版本支持；
- 不选择真实映射 provider，不读取映射文件，不生成模组 JAR；
- 不实现后端注册的全局可变单例；调用方显式提供 registry/fixture 输入。

## 3. 模型契约

### 3.1 BackendRequest

请求必须包含稳定目标身份、版本记录身份、Loader/backend profile、Java 四角色请求最低要求、映射/remap 选择和策略；backend 提供 Java 四角色实际描述。模型只包含字符串、布尔值、数值、集合和值对象，不携带 Gradle 或文件句柄。

### 3.2 SupportResult

支持性结果为成功或结构化不支持诊断：backend ID、目标身份、稳定 code、fieldPath、中文 message 和可选 capability evidence。未知目标、backend 不匹配、能力缺失不得返回“可执行”成功。

### 3.3 BackendCapabilities

能力集合必须防御性复制、稳定排序，至少区分：`CLIENT_RUN`、`SERVER_RUN`、`REMAP`、`SOURCE_NAMESPACE`、`MIXIN_AP`、`JAR_IN_JAR`、`DATA_GENERATION`、`METADATA_VALIDATION`。能力名称不是版本支持证明；fixture backend 的能力只能证明模型行为。

### 3.4 ToolchainDescriptor

描述 Gradle host、compiler、worker、runtime 四角色的实际 Java 值和工具身份摘要；请求通过 JavaRoleRequirements 提供四角色最低要求，缺失角色必须稳定失败。ToolchainDescriptor 不选择实际 JDK，不访问环境，不启动进程。

### 3.5 BackendStep

step 使用封闭枚举/受控类型：`RESOLVE_METADATA`、`PREPARE_GAME_ARTIFACT`、`RESOLVE_MAPPINGS`、`COMPILE`、`REMAP`、`PACKAGE`、`RUN_CLIENT`、`RUN_SERVER`。每步包含稳定 step ID、输入/输出逻辑身份、直接前置 ID、required capabilities 和是否产生可发布 artifact；不包含 Path、Project、Task 或任意命令字符串。

### 3.6 BackendResolution

成功结果包含 backend/profile 身份、capabilities、toolchain descriptor、remap decision、按稳定拓扑排序的 typed steps 和可解释 evidence。失败结果只含稳定 diagnostics，不返回部分可执行图。

## 4. Engine fixture resolver

- `FixtureBackendRegistry` 接收不可变 backend 列表，按 backend ID 稳定排序，拒绝重复 ID；不使用静态可变状态。
- `FixtureBackendResolver` 对显式请求选择唯一 backend，先校验目标/profile，再校验 Java 和 required capabilities，最后生成步骤；没有唯一匹配时返回稳定失败。
- fixture backend 至少覆盖：全能力成功、缺 CLIENT_RUN、缺 SERVER_RUN、缺 REMAP、Java runtime 不满足、未知 step/重复 step/非法直接依赖、remapRequired 与 capabilities 冲突。
- Planner 既有 `BackendCapabilitySnapshot` 继续作为输入快照；FR-26 不重写 FR-07/08 的计划格式，不将 BackendResolution 自动接入现有任务图。

## 5. 错误约定

建议稳定前缀 `AICL-BACKEND-`：

- `AICL-BACKEND-INPUT-INVALID`
- `AICL-BACKEND-NOT-FOUND`
- `AICL-BACKEND-UNSUPPORTED`
- `AICL-BACKEND-CAPABILITY-MISSING`
- `AICL-BACKEND-TOOLCHAIN-MISSING`
- `AICL-BACKEND-REMAP-CONFLICT`
- `AICL-BACKEND-STEP-INVALID`
- `AICL-BACKEND-STEP-CYCLE`
- `AICL-BACKEND-DUPLICATE`

诊断不得包含机器绝对路径、PID、时间、随机 UUID、原始命令行或秘密。

## 6. 测试与验收

- 模型构造防御性复制、稳定排序、空值/重复/未知能力拒绝；相同输入得到相同 canonical 投影。
- registry 重复 ID、未知 backend、目标/profile 不匹配均稳定失败。
- fixture backend 的成功/能力缺失/Java 缺失/remap 冲突/非法 step/循环依赖测试覆盖完整。
- 纯 SPI/engine 测试不访问网络、文件、Gradle API 或外部进程；可用静态检查/架构测试证明。
- 现有 Phase 0–7 engine 全量回归通过；不改变既有 Planner/BuildPlan golden 字节和 TestKit 行为。
- 不把 fixture 成功结果写成真实 Fabric/Loader 支持证据；FR-27 必须另立规格并依赖本 FR 验收。

## 7. 任务拆分

- [x] 定义 api-model backend 请求、能力、工具链、步骤、结果和诊断模型。
- [x] 定义 engine fixture registry/resolver 与稳定投影。
- [x] 先写 C1 红测：模型、重复 backend、能力/Java/remap/step 失败矩阵。
- [x] 实现纯值 SPI，保持不依赖 Gradle/文件/网络/进程。
- [x] 运行 backend 专项、engine 全量、Checkstyle、Spotless；核对 Planner/BuildPlan 回归。
- [x] 本批文档同步 API/ARCHITECTURE/CHANGELOG；FR-27 另立规格。收尾时登记的后续范围仅为 fixture-only 验收和第二阶段规格起草，不构成当时对真实执行的授权。

## 7.1 本地验收记录

2026 年 11 月 20 日在 Linux、Java 17、Gradle 9.9.1 下完成 FR-26 engine/api-model 验收：当时批次的 `BackendResolverTest` 29/29；engine 全量 30 个 JUnit XML 套件、632/632，失败、错误、跳过均为 0。另有本规格此前登记的 `BackendResolverTest` 回归 XML 18/18；两次不同范围的计数不相加。本记录只证明 fixture backend SPI、能力／工具链模型和稳定诊断，不证明真实 Minecraft/Loader/backend 支持。

## 8. 依赖与后续

FR-26 验收是 [FR-27](phase-8-fabric-target.md) 分期接入的前置。后者的 fixture、正式来源、构件与运行各有自己的合同和证据，本规格不替代任一验收，亦不证明通用正式 backend registry 已接入。
