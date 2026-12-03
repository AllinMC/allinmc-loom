
# FR-21：固定 Gradle 任务骨架与 fixture 失败隔离
> 主需求：[FR-21](../PRD.md#4-功能需求fr)

## 1. 背景与目标

用真实 Gradle 任务图执行一次本地 fixture 演练：每个已声明目标有独立的固定骨架；同一调用的已校验计划决定实际存在的节点与直接前置。在默认 `failFast=false` 下，一个预期 fixture 失败不需要 `--continue` 就能让独立目标继续，最终构建仍失败。成功只证明计划适配和调度，不意味着编译、打包了真实模组或有受支持的 Loader。

沿用已确定的“固定骨架 + 计划输入”与 [ADR-0001](../adr/0001-independent-native-gradle.md)。本批不改变 `loomPlan`、FR-17、FR-18、FR-19 计划语义或公开 JSON v1 Schema；不新增 Worker、JDK 选择、资源预算、真实后端、构件/缓存、通用计划导入或公共执行报告。`failFast=true` 执行语义仍归 FR-22。正式 `loomBuild`、`loomBuildTarget`、`loomVerify`、`loomReport` 不在本批注册。工作区服务只提供调用标识，不兼任调度或锁。

P1 / Phase 6；前置：[FR-20](plan-task.md)。文中 `failFast=true` 的拒绝是 FR-21 的历史基线；现行行为以 [FR-22](worker-execution.md) 为准。

## 2. 需求（要什么）

范围边界见 §1；行为需求见 §3 各小节。

## 3. 设计（怎么做）

### 2. 调用与配置阶段

- 已新增 fixture 专用入口 `loomBuildFixture`，以及 `loom.planner.target(String minecraftVersion, String loaderId)`。Groovy 和 Kotlin 均在 `loom { planner { ... } }` 块传入两个显式字符串；`loom.planner.input` 保持 FR-20 的默认值与可覆盖行为。`loomPlan` 单独调用不要求声明骨架。fixture 槽位不是未来通用多版本 DSL。
- 槽位键是结构化 `(minecraftVersion, loaderId)`，表示**请求目标**，不是 FR-18 的完整目标身份。版本采用 `[A-Za-z0-9][A-Za-z0-9._-]{0,63}`，Loader 只接收 `fabric`、`forge`、`neoforge`。非法或重复声明在配置时报告 `AICL-EXECUTION-SLOT-INVALID`（`loom.planner.target`）；不从 `minecraft.version` 的单值或 fixture 推断目标，不展开版本范围。同一 Loader 的两版本可各自声明。槽位令牌为 `slot-v1-` 加 SHA-256 小写十六进制：输入为 ASCII `AICL-FIXTURE-SLOT-v1`，随后按版本、Loader 顺序，各写 4 字节大端 UTF-8 字节数及原文。不同槽位产生同一令牌时配置失败；声明置换不改变命名或边。实际内部任务名使用该令牌和固定类型名，不是 CLI 契约。
- `apply` 新增且只新增两个固定任务：内部计划检查与 `loomBuildFixture` 聚合。此时接好 `loomPlan` → 检查 → 聚合的固定输入 Provider；检查的托管槽位输入与聚合的节点 `@InputFiles` 初始为空。每次脚本执行 `planner.target()`，在本项目同步登记该槽位的 12 个 `TaskProvider`，追加槽位值到检查的托管输入、追加这 12 个输出 Provider 到聚合输入。追加由 DSL 调用者在配置阶段完成，不在节点任务的懒配置动作中反向接线；每个懒配置动作只配置自身。配置用注册器不进入任务参数，不在执行期访问扩展、`Project` 或 `TaskContainer`。
- 项目内静态依赖用 `TaskProvider` / 输出 Provider 表达，不调用 `TaskProvider.get()` 强制实现任务。`loomBuildFixture` 的节点状态输入严格是**已声明槽位的每种类型状态**（不是只依赖 `VERIFY`）；无槽位时该文件集合为空，但依然消费检查任务的 `accepted-plan.json`。`help`、`tasks`、`--dry-run` 不解析 fixture 或计划，不读锁和源树，不写任务输出。禁止 `afterEvaluate` / task graph 监听器替代接线、执行期注册、跨项目模型访问、内部 API 和自制执行器。参见 Gradle 9.9.1 的[构建生命周期](https://docs.gradle.org/9.9.1/userguide/build_lifecycle_intermediate.html)与[配置避免](https://docs.gradle.org/9.9.1/userguide/task_configuration_avoidance.html)。

### 3. 同一调用的计划检查

1. 一个项目一个检查任务。其必需 `@InputFile` 分别接本项目 `loomPlan` 的 `@OutputFile` 和实际 fixture 输入（通过该任务的 `flatMap` Provider），用公共依赖保证先产计划；预期 `planId` 是与 `loomPlan` 共用的 `InvocationWorkspaceService` Provider，另以托管 `@Input` 声明槽位集合与 `loom.execution.failFast`。不支持指定其他计划路径、上次输出或另一项目的计划。Gradle 若在任务动作前拦截必需文件缺失，保留原生诊断，不声称该路径必有插件错误码。
2. 执行期严格读一次计划文件的 UTF-8 原字节，解析单根 JSON，拒绝 BOM、重复字段、尾随值及未知版本；用随包 v1 BuildPlan Schema（仓库源文件 `engine/src/main/resources/build-plan.schema.json`）验形状（不加载外部引用），核对 `planId` 等于预期调用 ID。检查任务从同一个 fixture 重新加载一次，调用既有 `BuildPlanBuilder` 作**一次**防御性重放。要求收到的完整信封与重放结果逐字节相等，从而同时验正文精确字节、`planSha256` 和 FR-18 校验过的图。即每次调用一个项目内，`loomPlan` 生成一次，检查任务再重放一次，不为每个节点重放；不是另一计划来源，不从待检查节点反推期望类型，不发布重放字节。比较证明与当前本地 fixture 一致，不是签名或外部真实性保证。
3. 骨架额外要求 `content.requestedTargets` 与已声明槽位一一匹配（含跳过或排除项；拒绝重复、漏项、多项），不改变 FR-19 保留重复请求的 wire 语义。每个槽位至多绑定一条未排除的解析元组。节点必须精确匹配 `resolvedTargets[].target` 的 `recordId`、`minecraftVersion`、`loaderId`、`loaderVersion`、`backendId`、`backendProfileVersion` 及 `mappingIdentity` 的 `providerId`、`mappingVersion`、`sourceNamespace`、`targetNamespace`、`contentSha256`，且完整元组不在 `excludedTargets`；同槽位每类型至多一节点。不按显示 `targetId` 合并，不从投影重算原始节点 ID。`BuildEdge.from → to` 为直接前置到消费节点，按 `id` 解端点，以实际两端类型核对 `reason` 和静态模板，不从 `reason` 猜端点。`topologicalOrder` 不驱动执行循环。
4. 任一检查失败即阻断所有节点动作。通过后，才原子发布本项目本调用内部 `accepted-plan.json`（受检原字节，`@OutputFile`）。节点和聚合任务以托管文件输入消费它，只读计划中对应节点和边，不再访问原输出或 fixture；不在静态状态、共享服务或 task action 中保存任务对象。引擎可新增不依赖 Gradle 的读取/校验辅助，不开放传入裸图执行或导入任意计划的入口。

### 4. 静态直接前置与节点逻辑

下表为同一槽位内的**静态边并集**。配置期只登记这些 `dependsOn`（另加消费检查产物和最终汇集状态的生命周期边），不连传递闭包、不串联目标。执行期只按计划中指向当前节点的**直接边**判阻断；并集里未被选中的边不承载逻辑依赖。

| 槽位节点 | 静态直接前置（类型） |
|---|---|
| `RESOLVE_DATABASE` | 无 |
| `RESOLVE_MAPPING`、`RESOLVE_SOURCE_OVERLAY`、`RESOLVE_MINECRAFT_ARTIFACTS`、`RESOLVE_LOADER_ARTIFACTS` | `RESOLVE_DATABASE` |
| `PREPARE_DEVELOPMENT_CLASSPATH` | 两个 `RESOLVE_*_ARTIFACTS`、`RESOLVE_MAPPING`、`RESOLVE_SOURCE_OVERLAY` |
| `COMPILE` | `PREPARE_DEVELOPMENT_CLASSPATH` |
| `PROCESS_RESOURCES`、`PROCESS_MIXINS`、`REMAP` | `COMPILE` |
| `PACKAGE` | `COMPILE`、`REMAP`、`PROCESS_RESOURCES`、`PROCESS_MIXINS` |
| `VERIFY` | `PACKAGE` |

具体语义以 [FR-18 §3](build-dag.md#3-节点选择与直接依赖)为准：没有 artifact/资源/mixin 节点就没有相应逻辑前置；`PACKAGE` 只选 `COMPILE` 与 `REMAP` 之一，后者仅在要求重映射时生效。每个骨架任务只有一个槽位和一个类型；只有节点**已计划、且所有实际直接前置都成功**时，才执行一次本地 fixture 运算。该运算输出小写 `fixtureResultSha256`：SHA-256 的 UTF-8 输入是 `AICL-FIXTURE-NODE-v1\n`、当前节点 ID、`\n`，再按实际前置节点 ID 升序附加 `前置ID=前置fixtureResultSha256\n`；`\n` 均为真实 LF。它只证明执行并消费了实际前置输出，不是制品、签名或缓存键。`backend=null` 时只演练计划中存在的基础节点；不得补造执行节点，不在任务内部执行其他节点。

### 5. 状态、失败传播与诊断

- 每个槽位类型任务独占写一份内部状态：`SUCCEEDED`（fixture 运算成功）、`NOT_PLANNED`（本槽没有该类型节点）、`FAILED`（fixture 动作返回可预期失败）、`BLOCKED`（实际直接前置 `FAILED`/`BLOCKED`）。不存在的节点先记录 `NOT_PLANNED`，不检查未选前置，也不执行 fixture 动作；不能用 `onlyIf` 跳过状态发布。`BLOCKED` 也没有 fixture 动作。默认模式下这三个非成功的逻辑状态都可以对应实际运行成功的 Gradle `TaskAction`；以状态文件而非 `TaskOutcome.SUCCESS` 判业务结果。对于本来已计划的前置，缺状态、身份不符或 `NOT_PLANNED` 是基础设施错误。
- 工作区默认在本项目构建目录 `allinmc-loom/fixture-execution/<planId>/`，状态放在 `nodes/<slotToken>/<type>.json`。字段固定为 `planId`、`planSha256`、`slotToken`、`minecraftVersion`、`loaderId`、`type`、`nodeId`、`target`（完整元组）、`status`、`blockedBy`、`fixtureResultSha256`。`nodeId/target` 只在 `NOT_PLANNED` 时为 null，结果摘要只在 `SUCCEEDED` 时非空，`blockedBy` 仅为 `BLOCKED` 时有内容，精确列出失败或被阻断的实际直接前置 ID（排序）。消费端核对同一调用/计划、静态输出归属、槽位/类型和 `accepted-plan.json` 的节点 ID/完整元组，并校验这些状态关系。状态路径由配置期槽位与 Provider 绑定，不从计划或状态中的文本拼路径。用 `@OutputFile`、显式 `@InputFiles` 和托管标量；`@DisableCachingByDefault`，不把输出当作可复用缓存。内部文件同目录暂存后原子发布，不支持则失败，不向其他任务或其他调用的输出写入。
- 可预期失败由内部节点任务 `@Input` 布尔值 `fixtureFailure`（默认 false）触发；仅对已计划且未阻断的 fixture 动作有效。不是公共 `loom` 开关，不接受命令、类型名、任意异常消息、路径或图改写。TestKit 选择指定槽位/类型设置该值，不用 I/O 失败模拟业务失败。
- FR-21 验证默认 `loom.execution.failFast=false`：节点遇到预期 fixture 失败只写 `FAILED`，实际后继写 `BLOCKED`，独立目标继续，无需 `--continue`。最终聚合任务读齐所有状态并按 `(slotToken,type,nodeId)` 排序汇报失败与阻断，返回非零。这里的 DSL 值不取 `planner.input` 的 `snapshot.execution.failFast`。如果 DSL 的有效值是 `true`，检查任务在生成内部产物前返回 `AICL-EXECUTION-POLICY-UNSUPPORTED`（`loom.execution.failFast`）；不得悄悄改成 false。主动停止策略、Worker 和预算仍按 FR-22 单独评审。对真实 Gradle 任务异常保留[Gradle 的默认失败和 `--continue` 规则](https://docs.gradle.org/9.9.1/userguide/command_line_interface.html)，不修改启动参数或承诺取消已运行任务。
- 无效计划、槽位不符、状态坏/缺失、I/O 或意外异常直接让相应 Gradle 任务失败；原生依赖阻断后继和聚合，不要求生成未调度任务的状态。计划读、解析、字节或重放不符用 `AICL-EXECUTION-PLAN-INVALID`（信封字段或 `/content`）；不能绑定槽位用 `AICL-EXECUTION-TARGET-MISMATCH`（`/content/requestedTargets` 或相应图字段）；内部状态及发布异常用 `AICL-EXECUTION-STATE-INVALID`；聚合的 fixture 失败用 `AICL-EXECUTION-FIXTURE-NODE-FAILED`。附逻辑字段路径，有节点时附槽位及 ID，不回显输入绝对路径或任意诊断全文。全跳过/全排除且槽位匹配时，每个已声明槽位的所有类型均写 `NOT_PLANNED`、无 fixture 工作，聚合成功；空声明且计划请求为空时成功且没有节点状态文件。

## 4. 任务拆分

### 6. 任务拆分与验收矩阵

先用红测钉住守门、静态边与失败契约，再实现。建议 `engine` 单元测试校验/投影，`gradle-plugin` 完成配置接线和内部状态，`integration-tests` 验证真实 Gradle 行为。已有 `loomPlan` 和 Phase 5 黄金不改、不重新生成。验收后同步 PRD、API、ARCHITECTURE、CHANGELOG 与范围规则；如实现需要改动已接受 ADR，先提交明确决策，不在代码中偏离。

| 验收点 | 可重复证据 |
|---|---|
| 注册和静态图 | Groovy/Kotlin 各声明目标；默认 `help` 和含坏 fixture 的 `loomBuildFixture --dry-run` 不解析输入、不产生输出。双版本同一个 Loader 恰有两个 12 槽任务组，未声明的组不出现；置换声明不改名。用 TestKit 专用公开 `TaskDependencies` 探针（仅该用例禁用配置缓存）比较 12 类型任务之间的直接边集合；另比较零与双槽位两种配置时聚合的节点输入分别为空和 24 份，且两种都消费检查输出。探针不调用 `TaskProvider.get()` 强制实现任务。dry-run 只证明任务顺序，不能代替边断言。 |
| 执行期计划拒绝 | 单元分别断言畸形、重复键、未知版本、仅错调用、仅错摘要、形状合法但缺边或端点不符；换正文再计算自摘要仍不得通过重放。TestKit 通过测试专用动作替换本次 `loomPlan` 输出，另测漏/多声明；断言检查任务失败且无内部计划和节点状态。对缺失必需输入允许 Gradle 在动作前拒绝。FR-20 单跑及黄金仍通过。 |
| 实际边与空图 | 双目标分别覆盖有/无 REMAP，以及 artifact、资源、mixin 各自的可选汇入。用独立参考对比演练摘要和实际 `blockedBy`，特别是非重映射时 `REMAP` 记录 `NOT_PLANNED`，不阻断 `PACKAGE`，重映射时 `PACKAGE` 的证据不再直接包含 `COMPILE`。另测基础三节点、零请求、部分/全跳过、部分/全排除；按状态文件判 `NOT_PLANNED`，不把 Gradle `SUCCESS` 当作执行结果。 |
| 失败传播 | 默认模式、不加 `--continue`：故障只注入甲的一个实际节点，甲的真实下游写 `BLOCKED`（阻断者恰等于实际失败/阻断的直接前置），乙在故障后仍产出 `SUCCEEDED`，最后聚合 FAILED 并报告稳定码。乙的先后只用 TestKit 的 `mustRunAfter` 验证，不进生产边表。分别测忽略对未计划节点的故障注入、DSL 显式 `true` 的稳定拒绝，以及真实检查/状态错误直接失败并由原生依赖阻断；受阻的 Gradle 任务不应留下业务输出。 |
| 隔离和全仓门禁 | 真实 `loomBuildFixture` 在 Gradle 9.9.1 的 `--configuration-cache` 首存、次用；两个子项目 `--isolated-projects` 实跑首存、次用且不越界，下一调用使用不同输出目录。核对确实执行而非误用缓存。先跑新增守门/映射单元和 `LoomBuildFixtureTaskTest`，再离线强制重跑模块测试、全仓 `check validatePlugins`、Spotless / Checkstyle，保留实际 JUnit 与日志。 |

## 5. 验收标准

2026-11-19 规格获用户批准并通过 FR-21 本地离线验收。

### 8. 独立评审记录

两次独立只读评审分别复核静态任务图/失败传播和计划绑定/隔离。根据意见明确了 DSL 调用时的同步注册、槽位编码、完整元组和状态校验、同一 fixture 重放及可观察的验收证据；把 `failFast=true` 执行语义保留在 FR-22。该结论仅是设计评审，Gradle 任务图、配置缓存和隔离项目在 FR-21 实现后仍须实跑验证。

### 9. 本地验收（2026-11-19）

Gradle 9.9.1 离线强制重跑：计划校验 43 项、状态 32 项、TestKit 20 项，FR-21 共 95/95；全仓 37 套件、623/623（含 57 项 TestKit），失败、错误和跳过均为 0。真实 `loomBuildFixture` 已验证 Groovy/Kotlin 静态边、错误计划守门、默认失败隔离、配置缓存首存次用和双子项目隔离。Checkstyle、Spotless、`validatePlugins` 通过；项目隔离仍为孵化特性，仅证明本机基线。本次未执行真实构建、未发版；FR-22 另审。

## 6. 风险 / 待定

### 7. 交接前的产品决策

用户已选择 fixture 专用槽位声明，可复用 FR-20 的同 Loader 多版本 fixture。本批不复用单值 `minecraft.version` 与 `loaders.ids` 推导目标，也不将该入口视作未来通用多版本 DSL。只有通过本规格的可重复验收，才记录 FR-21 的本地验收结果。
