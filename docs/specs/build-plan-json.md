
# FR-19：规范 JSON 计划与内容身份
> 主需求：[FR-19](../PRD.md#4-功能需求fr)

## 1. 背景与目标

同一个不可变 `PlannerRequest` 只解析一次；合法图产出供离线消费者使用的 v1 JSON，非法图只返回诊断。沿用上述 FR-17、FR-18 的解析与整图校验契约，不进入[原生 Gradle 执行](../../ARCHITECTURE.md#5-关键机制)，遵循[既有 ADR](../adr/decision-register.md)。本功能不探测 JDK、访问文件或网络、启动线程或进程、注册 `loomPlan`、执行节点、写工作区、实现缓存键或认定任何真实 Minecraft/Loader 组合受支持。

前置：[FR-17 目标解析](build-planner.md)、[FR-18 内存 DAG](build-dag.md)。本规格不授权 Gradle 执行接线。

## 2. 需求（要什么）

范围边界见 §1；投影与字节契约的行为需求见 §3「v1 Java 与字节契约」小节。

## 3. 设计（怎么做）

### v1 Java 与字节契约

- `engine` 的 `BuildPlanBuilder.build(PlannerRequest request, String planId)` 返回 `api-model` 的 `BuildPlanResult`。只有 `Success` 携带 `BuildPlan` 并提供 `planId()`、`planSha256()`、`contentBytes()` 和 `jsonBytes()`；返回字节不可用来修改内部状态。`Failure` 只有非空、有序的结构化诊断，无正文、输出、摘要或拓扑前缀。调用方传入的 `planId` 匹配 `[A-Za-z0-9][A-Za-z0-9._-]{0,127}`，含 UUID 也可；非法 ID 产生参数异常，不由引擎自动生成。
- 完整 JSON 是 `{content,planId,planSha256}`。对单独 `content` 对象从 `{` 到 `}` 的确切规范 UTF-8 字节做 SHA-256，得到 64 字符小写十六进制。`schemaVersion:1` 在正文中；`planId`、`planSha256` 均不在正文中。节点 ID、映射文件内容摘要、映射决策摘要、整个计划摘要不是同一种身份；整个计划摘要也不是构件缓存键或签名。
- 所有对象键按 Java 字符串自然序，数组按下表，UTF-8、无 BOM、缩进或结尾换行；标准 JSON 转义，不做 Unicode 归一化、不受默认 locale 影响。用具名字段投影，而非递归序列化模型、绝对路径、provenance、时间戳或工作区。

| `content` 字段 | 来源、排序与语义 |
|---|---|
| `schemaVersion`, `database` | v1；从同一个请求直接取 `schema/snapshotId/contentSha256`。空请求、全跳过和全排除也提供数据库身份。 |
| `requestedTargets` | `{minecraftVersion,loaderId}`；按版本、Loader ID 排序，保留重复声明。 |
| `resolvedTargets` | FR-17 解析成功的所有目标，包括其后被 FR-18 排除的目标。每行 `{target,status,toolchainProfile,backend,java,mapping,overlaySha256}`。`status` 取数据库 wire 值，`backend` 可为空，否则为 `{backendId,profileVersion,remapRequired}`。`java` 分 `host/compiler/worker/runtime`，每栏 `{required,available}`；host 的两个值均为整数，其余要求可空，可用值是升序整数数组，不表示已选 JDK。`mapping` 为 `{resolverVersion,selectionMode,scorePolicyId,selectedScore,decisionSha256}`；模式取枚举名、摘要复用 FR-15 决策投影。 |
| `skippedTargets`, `excludedTargets` | 前者是 FR-17 的 `{targetId,recordId,diagnostics}`，recordId 可能为 null；后者是 FR-18 实际排除的 `{target,diagnostics}`。不靠显示 ID、分割字符串或解析消息关联目标。跳过项依 `(targetId,可空 recordId,诊断序列)` 比较；排除项与解析项均按完整元组排序。 |
| `nodes`, `edges`, `topologicalOrder` | 成功 FR-18 图中的 `{id,target,type}`、`{from,to,reason}` 和完整节点 ID 序列。节点按 ID，边按 `(from,to,reason)`，拓扑保留 FR-18 的最小就绪 ID 算法所得结果。节点以完整 `target` 关联输入；不重复输出每个节点的数据库/Java。 |
| `diagnostics` | FR-18 已合并的诊断按 `PlannerDiagnostic.sorted` 序，只取一遍，不从 skip/exclusion 再追加。顶层及分组行均写 `{code,targetId,fieldPath,message}`，码取 `value()`。当未知节点声明携带机器路径，FR-19 层改用固定逻辑字段路径与不含原值的中文消息，再稳定排序；不改 FR-18 的返回值，不丢失事件。 |

`target` 按 `recordId/minecraftVersion/loaderId/loaderVersion/backendId/backendProfileVersion/mappingIdentity` 逐字段比较（null 在前）。映射身份依 `providerId/mappingVersion/sourceNamespace/targetNamespace/contentSha256` 比较。后端缺失时两字段为 null。由完整元组而非可碰撞的显示 ID 判等；不重排有语义的拓扑。目标被全部跳过时仍可有空的**成功**图，区别于整图失败。

数据库、Overlay 和选中映射的 64 位十六进制摘要在 JSON 中统一为小写，包括上游不同大小写的合法拼写。节点地址和拓扑仍原样取自已验 FR-18 图，不从 JSON 回算：如果上游映射原文已改变 FR-18 的节点地址，它反映的是不同的图；单改数据库或 Overlay 摘要的大小写不改变实际内容身份。

## 4. 任务拆分

实施顺序见 §5「实施、Schema 与验收」小节。

## 5. 验收标准

2026-11-18 规格获批并通过本地离线验收。

### 实施、Schema 与验收

1. 先写失败测试和独立固定字节/摘要样例，再实施。由构图片段保留同一次 FR-17 解析及逐目标排除结果，用与 FR-18 相同的独立 validator 发布。FR-17、FR-18 的入口及算法不变；不得公开绕过校验传入裸图的入口。
2. 新增 `engine/src/main/resources/build-plan.schema.json`（2020-12，本地 `$defs`、嵌套关闭未知字段、封闭节点类型和诊断码、精确 null/摘要/节点 ID 类型），打包为 engine 资源。运行时出计划不读 Schema。Schema 只验形状，不能证明拓扑引用或摘要正确；不提供新 reader/CLI。独立校验须遵守[随包 Schema 注册契约](../API.md#随包-schema-的离线路径断言)。
3. 对空、部分跳过、全部排除、合法无 backend、unverified 告警、多目标、非法原始图分别断言；核对映射、Overlay、Java、数据库和图变化的摘要边界，打乱集合/切换 locale、Unicode 与 JSON 转义、调用 ID 变化、修改返回字节均有回归。独立黄金字节和摘要不得由生产 writer 生成；离线 Schema 正反例另跑。
4. 运行 `:engine:test --tests '*BuildPlan*'` 后强制执行模块测试、全仓 `check validatePlugins`、TestKit 与新项目缓存的隔离 `help` 首存次用。按实际 JUnit 与日志记数；FR-17、FR-18、FR-19 均通过后才作 Phase 5 本地验收，不据此发版或进入 Phase 6。

### 本地验收结果（2026-11-18）

- 投影与失败边界（`engine/src/test/java/cn/allinmc/loom/engine/BuildPlanProjectionTest.java`）36 项、离线 Schema（`engine/src/test/java/cn/allinmc/loom/engine/BuildPlanSchemaTest.java`）172 项、规范字节与输出（`engine/src/test/java/cn/allinmc/loom/engine/BuildPlanWireTest.java`）26 项：专项共 234 项，全数通过。
- 空请求黄金（`engine/src/test/resources/golden/build-plan-empty.json`）和部分排除的双目标黄金（`engine/src/test/resources/golden/build-plan-mixed.json`）均已逐字节对照独立参考；大写摘要来自合法上游时，JSON 使用小写，仍保留 FR-18 图原有节点 ID 及完整拓扑序。
- Gradle 9.9.1 强制离线全仓 422 项（包含上述专项、FR-17、FR-18 回归与 28 项 TestKit）；失败、错误、跳过均为 0。Checkstyle、Spotless、`validatePlugins` 通过；`engine` JAR 中的 Schema 与仓库文件逐字节一致，隔离项目 `help` 首跑写缓存、次跑复用。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
