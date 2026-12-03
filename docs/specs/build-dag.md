
# 功能规格：Phase 5 FR-18 确定性 DAG 构建、校验与循环诊断
> 主需求：[FR-18](../PRD.md#4-功能需求fr)

## 1. 背景与目标

`engine` 的唯一构建入口是 `BuildDagBuilder.build(PlannerRequest request)`：对**同一个** request 调用 `PlannerTargetResolver.resolve(request)`，只展开 `resolution.resolvedTargets()`。跳过的目标没有节点；直接传递 `resolution.diagnostics()` 一次，不再从 `skippedTargets` 追加相同诊断。解析契约见 [FR-17](build-planner.md)；本图不是[用于执行的 Gradle 原生任务图](../../ARCHITECTURE.md#5-关键机制)。

本阶段只规划只读内存 DAG。不探测 JDK，不读文件、联网、调用 Gradle 或启动进程；不实现真实后端、缓存、执行器、发布或运行节点。计划 JSON、Schema 和 `planSha256` 属于 FR-19；`loomPlan`、TaskProvider 和 Worker 接线属于 Phase 6。

独立目标的声明错误按目标隔离，图结构错误整图拒绝。此结论不包含 FR-19 或 Phase 6。

## 2. 需求（要什么）

范围边界见 §1；节点生成、依赖与失败语义的行为需求见 §3 各小节。

## 3. 设计（怎么做）

### 2. 节点身份与输出模型（`api-model`）

**谁的哪个节点？** `BuildNode` 保留 `id`、显示用 `targetId`、结构化目标元组、`type` 和具名输入身份。每个目标每种类型至多一个节点。目标元组按以下顺序取值：`recordId`、`minecraftVersion`、`loaderId.value()`、`loaderVersion`、`backend.backendId`、`backend.profileVersion`、选中映射的 `providerId / mappingVersion / sourceNamespace / targetNamespace / contentSha256`。backend 缺失时两个字段分别为 null；不拆解 FR-17 拼接的 `backendProfile`。目标分组和跨目标校验比较完整元组，不比较仅含 Loader 和 MC 的显示 ID。

节点 ID 采用 `v1:` 加 SHA-256 小写十六进制。摘要输入为固定前缀 `AICL-DAG-v1` 的 ASCII 字节，依次编码上述各字段及节点类型的枚举名：每字段先写四字节大端有符号 UTF-8 **字节数**，再写原文 UTF-8；null 只写长度 −1，空串只写 0。不得用 `sortKey()`、record/Map 的 `toString()` 或裸分隔符拼接。

**使用什么输入？** 每个节点持有下列只读事实；同值可复用，但不共享跨目标节点。节点 ID 是图内地址，这些输入既不是最终缓存键，也不是计划摘要。

| 输入 | 唯一来源与取值 |
|---|---|
| 数据库 | `request.database()` 的 `schema / snapshotId / contentSha256`；不从 `ResolvedTarget` 猜测，不重新散列文件 |
| 目标、映射、后端 | 已解析记录、上述选中映射五字段和两个后端字段；不用 AUTO 决策摘要或数据库后端名替代 |
| Overlay | `resolved.overlay().contentSha256()`，不遍历源树 |
| Java | `resolved.versionRecord().java()` 的要求与调用方 `javaAvailability` 分栏：host=`hostMin / hostJava`，compiler=`compiler / compilerJavas`，worker=`worker / workerJavas`，runtime=`runtime / runtimeJavas`。保留可空要求，候选集合按数值升序；不把可用版本写成选中的 JDK |

`BuildEdge(from, to, reason)` 表示直接前置 → 消费节点；`reason` 固定取两端类型的枚举名组成的规则标识。`BuildDag(nodes, edges, topologicalOrder, diagnostics)` 只接收已校验图；集合及嵌套输入防御性复制、不可修改。节点按 ID，边按 `(from,to,reason)`，诊断按 `PlannerDiagnostic.sorted` 排序；拓扑顺序另见 §4。不含执行句柄、时间、路径、PID、调用 ID 或随机数。

### 3. 节点选择与直接依赖

每个通过检查的目标固定生成表中前三个基础节点，由 planner 所有。其余节点只识别 `backend.plannedNodeTypes` 中对应的枚举名：仅将 ASCII `a`–`z` 转大写后匹配，不依赖 locale，不支持简称或隐式别名；`compile` 即 `COMPILE`。基础类型即使被列出也不重复生成；未知标识导致目标失败。`backend.capabilities` 是 FR-17 的策略能力集合，不是节点集合。

FR-17 已合法解析的 `backend=null` 目标只保留三个基础节点和两条基础边，没有执行节点，不表示可执行。非空 backend 的空声明同样不补节点。FR-17 **不检查** `remapRequired` 与节点声明的一致性：为 true 却未声明 `REMAP` 时由 FR-18 排除该目标；为 false 时即使声明也不生成 `REMAP`。

下表是生成和校验共用的直接依赖契约：中列缺节点即目标声明不完整，右列节点可省，但一旦生成就必须连边。表中「准备」「映射」「覆盖」「数据库」分别指相应的完整节点名，不是可接受的输入别名。

| 节点类型 | 必需直接前置 | 若存在则必须连入 |
|---|---|---|
| `RESOLVE_DATABASE` | 无 | — |
| `RESOLVE_MAPPING` | 数据库 | — |
| `RESOLVE_SOURCE_OVERLAY` | 数据库 | — |
| `RESOLVE_MINECRAFT_ARTIFACTS`、`RESOLVE_LOADER_ARTIFACTS`（各自独立） | 数据库 | — |
| `PREPARE_DEVELOPMENT_CLASSPATH` | 映射、覆盖 | 已生成的两类 artifact 节点，各连一条 |
| `COMPILE` | 准备 | — |
| `PROCESS_RESOURCES`、`PROCESS_MIXINS`（各自独立） | `COMPILE` | — |
| `REMAP`（仅需重映射时） | `COMPILE` | — |
| `PACKAGE` | 非重映射：`COMPILE`；需重映射：`REMAP` | `PROCESS_RESOURCES`、`PROCESS_MIXINS` 各自汇入 |
| `VERIFY` | `PACKAGE` | — |

声明后置节点不隐含声明其前置。不得从其他目标借节点、补占位节点，或用传递路径代替表中的直接边。

### 4. 失败边界与拓扑顺序

1. **声明错误只排除目标。** 构建器在合并前按 §3 检查各目标：未知标识或需要却未声明 `REMAP`，记 `AICL-BACKEND-CAPABILITY-MISSING`；声明节点缺前置，记 `AICL-PLAN-PREREQUISITE-MISSING`。整段丢弃（含基础节点和边），保留诊断，不改变 FR-17 的 resolution，也不阻断其他目标。空请求、全部跳过或全部被排除：成功返回空图、空拓扑序及已有诊断。
2. **图本身错误使整图失败。** 合并后调用可独立测试的纯接口 `BuildDagValidator.validate(context, rawNodes, rawEdges)`；上下文显式给出数据库身份、被接纳目标的完整元组、输入身份、期望节点类型和 remap 要求。原始列表保留重复项，不能先转成 Map/Set 掩盖错误。校验器核对节点身份、允许类型、期望节点及 §3 直接边，不重跑解析、不读文件、不调用 Gradle。`build` 与 `validate` 均返回互斥结果：成功携带 `BuildDag`；结构化失败只携带诊断，不携带图或拓扑前缀。

| 提交图的错误 | 稳定诊断码 |
|---|---|
| 重复节点 ID | `AICL-PLAN-NODE-DUPLICATE` |
| 边端点不存在 | `AICL-PLAN-EDGE-UNKNOWN` |
| 节点身份与上下文不符 / 类型未获允许 | `AICL-PLAN-IDENTITY-MISMATCH` / `AICL-BACKEND-CAPABILITY-MISSING` |
| 边连接不同目标元组 | `AICL-PLAN-CROSS-TARGET-DEPENDENCY` |
| 缺期望节点或缺必需直接边（即使两端都在） | `AICL-PLAN-PREREQUISITE-MISSING` |
| 自环 / 多节点环 | `AICL-PLAN-SELF-CYCLE` / `AICL-PLAN-CYCLE` |

新增图错误码以 `PlannerDiagnosticCode` 枚举项承载对应 `value()`；复用 FR-17 的 `PlannerDiagnostic(code,targetId,fieldPath,message)`。无可归属目标时 `targetId` 固定为 `graph`；字段路径按稳定节点 ID、端点或声明值定位，不用列表下标。中文消息指出缺哪种前置、哪条边或哪些节点在环上。整图失败也保留已收集的目标诊断。

确定性 Kahn：ready 集合按 Java `String.compareTo` 排序，每次取最小 ID，删除出边、加入新就绪节点。只在输出全部节点时发布此顺序；合法拓扑序可能不止一种。若未出尽，在剩余子图上求强连通分量，只把多节点分量或有自环的单节点报告为环成员，按 ID 排序；被环阻塞的下游不是环成员。

**两个最小例子**

- 甲声明 `PREPARE_DEVELOPMENT_CLASSPATH, compile, PACKAGE`，无需 remap；乙声明相同但 `remapRequired=true`。结果只有甲的三个基础节点及准备、编译、打包节点；乙无任何节点或边，诊断指明缺 `REMAP`。
- 在同一合法片段的 `准备 → COMPILE → PACKAGE` 上额外提交 `COMPILE → 准备`。整图失败，`AICL-PLAN-CYCLE` 只列准备与编译的 ID；`PACKAGE` 被阻塞但不在环上。

## 4. 任务拆分

实施顺序见 §5「实施顺序与验收矩阵」小节。

## 5. 验收标准

规格于 2026-11-18 获批，FR-18 已通过本地离线验收。

### 5. 实施顺序与验收矩阵

先为节点身份、目标隔离与非法图写测试并记录红测，再实现 `api-model` / `engine`，最后复跑 FR-17、阶段 0–4 回归及质量门禁。下表各项已于 2026-11-18 通过本地离线验收。

| 离线用例 | 可核对结果 |
|---|---|
| 空请求、全跳过、FR-17 部分跳过、合法无 backend | 对应片段为空或仅三个基础节点、两条边；FR-17 诊断各传一次 |
| 空声明；仅 `capabilities` 有 compile；小写 `compile`；未知简称 | 前两例无可选节点；小写与大写等价且仍要求准备节点；未知值使整个目标被排除 |
| §3 各行；remap 开/关；资源与 mixin 均启用、单独启用、均不启用 | 精确对比类型和直接边集合；分支汇入打包；不补节点。甲乙例验证目标隔离 |
| 显示 ID 相同但 loaderVersion、拆分后的 backend 字段或任一 mapping 字段不同；字段含分隔符、非 ASCII 或 null | 结构化元组和节点 ID 可区分；按元组检测跨目标边，不因共享摘要而合并 |
| 只改变数据库身份、Overlay 摘要或某一角色可用值 | 节点输入身份对应栏改变，未变目标元组的节点 ID 不变；不推断已选 JDK |
| 对合法图分别注入 §4 每项错误；删除分支汇合边或编译直接前置边 | 返回对应结构化失败，无图、无前缀；两节点环例不误报下游 |
| 打乱目标、能力、节点及边的输入顺序，切换默认 locale；尝试修改输入和输出集合 | 节点、边、诊断、拓扑顺序逐项相等；多个就绪节点先取最小 ID；修改源集合不影响结果，输出不可写 |

专项共 54 项：构图与隔离（`engine/src/test/java/cn/allinmc/loom/engine/BuildDagBuilderTest.java`）25 项、身份与不可变性（`engine/src/test/java/cn/allinmc/loom/engine/BuildDagIdentityTest.java`）5 项、独立校验与拓扑（`engine/src/test/java/cn/allinmc/loom/engine/BuildDagValidatorTest.java`）24 项。全仓 188 项（含专项及 28 项 TestKit 测试），失败、错误、跳过均为 0。Checkstyle、Spotless、`validatePlugins` 均通过；另外用独立项目缓存连续执行两次 `help --isolated-projects --configuration-cache`，确认首跑写入、次跑复用。上述验证不执行图中的节点，也不验证真实 Minecraft/Loader 组合。

复验命令（`G` 指向本机已缓存的 Gradle 9.9.1 可执行文件，依赖已缓存）：

```sh
"$G" :engine:test --tests '*BuildDag*' :engine:checkstyleTest :engine:spotlessCheck --offline --no-daemon --no-build-cache --rerun-tasks --console=plain
"$G" :api-model:test :engine:test :integration-tests:test check validatePlugins --offline --no-daemon --no-build-cache --rerun-tasks --console=plain
```

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
