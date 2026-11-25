<a id="fr-08cfixture-worker-隔离并发预算与失败停止"></a>

# FR-22：fixture Worker 隔离、并发预算与失败停止
> 主需求：[FR-22](../PRD.md#fr-22)
> 状态：规格已获用户批准，2026-11-19 已通过 FR-22 单项本地离线验收，未发版。P1 / Phase 6 · 历史分解链接：[PRD：FR-22](../PRD.md#fr-08-phase-6-分解严格依赖链) · 前置：[FR-20](phase-6-plan-task.md)、[FR-21](phase-6-execution-skeleton.md)（均已通过本地离线验收）。

## 1. 背景与目标

FR-21 已在真实 Gradle 任务图上验证固定槽位和直接依赖，但节点运算仍在 `@TaskAction` 中同步执行，`failFast=true` 仍被计划检查拒绝。FR-22 只演进 `loomBuildFixture`：先用真实 `noIsolation` Worker 验证原有运算和状态契约，再验证另外两种隔离及配额，最后验证主动停止与 Gradle 原生失败行为的衔接。离线 fixture 仍是 `unverified`，任何通过结果都不证明实际 Minecraft、Loader 或后端受支持。

## 2. 需求与范围

- 保留“固定任务骨架 + 计划输入”：配置阶段只注册已有 `TaskProvider` 和静态边，执行阶段只消费本项目本次调用的受检计划。保留 `loomPlan`、计划检查的一次防御性重放、受检计划原字节、槽位身份、状态结构及直接前置摘要公式。不改计划模型、v1 Schema 或黄金文件，不依赖拓扑序另起调度循环。
- 每个已计划且所有实际直接前置成功的节点恰提交一个 `WorkAction`；`NOT_PLANNED`、`BLOCKED` 不提交。不存在的节点也不读取未选中的静态前置。仅 Worker 执行原 fixture 运算，不从任务中重复执行。
- 生效的策略只取当前项目 `loom.execution` 的 `parallel`、`maxWorkers`、`maxProcesses`、`failFast`；`planner.input` 中的 `snapshot.execution` 只属于规划输入，不覆盖实际执行策略。保留默认值 `true`、`8`、`3`、`false`，无新增公共 DSL、任务、状态字段或隔离选项。
- 本批不接真实工具链或 Java 选型，不下载、不调用 remapper、编译器或 Minecraft，不生成模组 JAR；不引入 `maxLegacyProcesses` 的执行效果、`memoryBudget`、正式 `loomBuild`、构件缓存/发布、公共执行报告或动态任务图。

## 3. 设计

### 3.1 任务、Worker 与文件归属

1. 在节点任务中按 FR-21 校验受检计划、调用 ID、槽位、完整节点身份、已声明的输出归属和实际直接前置状态。将受检计划及前置的文件属性与从本项目 `buildDirectory` 和调用 ID 独立绑定的预期路径比较，不能由待检查文件的父目录反推所属项目。静态边仍是并集，实际直接边才是逻辑依赖；例如启用 `REMAP` 后，`PACKAGE` 不把 `COMPILE` 当作额外的实际直接依赖。`NOT_PLANNED`、`BLOCKED` 仍由任务直接发布。其余节点把已验证前置投影为按节点 ID 排序的 `(nodeId, fixtureResultSha256)` 不可变值；Worker 不重读计划、fixture 或前置文件。
2. 任务声明所有输入/输出（包括策略输入），内部状态不缓存为构件。`WorkParameters` 白名单：调用 ID、计划摘要、由任务验证的槽位/类型/节点 ID/完整目标元组、实际成功前置的 ID 与摘要、`fixtureFailure` 和 `failFast` 布尔快照、派生并已校验的工作区与本节点输出路径。使用托管标量/不可变集合和文件属性；不传 `Project`、`Task`、扩展、`Configuration`、`SourceSet`、文件集合模型、BuildService、可变图或闭包，不让 Worker 读取 DSL、选择工具或用输入文本改写输出路径。
3. 节点任务用注入的 `WorkerExecutor` 选择一个队列并提交一次。沿用 Gradle 在所属任务完成前等待 Worker 和传播异常的机制：提交动作返回后不继续读写该 Worker 的结果，不在提交动作中显式 `await()` 阻住同项目其他任务。唯一 `WorkAction` 复用 `engine` 的纯结果/序列化逻辑、原样计算 FR-21 摘要或生成预期失败状态，并原子发布该任务声明的 `@OutputFile`；普通运算要么完整发布，要么失败。Worker 不派生后台线程、子任务或额外进程。Gradle 原生负责 Worker 的等待、失败和退出；后续任务只读声明的输出。参见 [Worker API](https://docs.gradle.org/9.9.1/userguide/worker_api.html) 和 [`WorkQueue.submit` / `await`](https://docs.gradle.org/9.9.1/javadoc/org/gradle/workers/WorkQueue.html)。
4. 继续使用本项目 `buildDirectory/allinmc-loom/fixture-execution/<planId>/`。`InvocationWorkspaceService` 只发放调用 ID；同一构建中的项目可以共享 ID，但各自只写本项目的工作区，每次新调用（包括配置缓存命中）用新 ID。Writer 复用 FR-21 的路径绑定/符号链接检查、节点独占输出、同目录暂存、原子发布与不覆盖规则；不支持原子发布即失败，不作非原子降级。异常仅清理本节点、本次操作持有的暂存文件；禁止清扫其他节点、项目或调用。生产执行不增加探针文件；验收专用探针只写当前测试调用专属的内部目录，不进入计划、业务状态或公共报告。

### 3.2 隔离模式

先让所有可运行节点通过 `noIsolation` 基线，再用固定类型映射完成三种隔离。映射只用于 fixture，自配置期的槽位类型决定，与计划内容、声明顺序和环境无关。本批验收要求三种队列都从真实 `loomBuildFixture` 节点触发，不用 mock、另起演示任务或失败后降级到另一模式。

| 最终模式 | 固定节点类型 | 边界 |
|---|---|---|
| `noIsolation` | 除下两行以外的类型（如 `RESOLVE_DATABASE`） | 纯、线程安全的 fixture 运算；不修改系统属性或共享静态状态，不假定独占线程。 |
| `classLoaderIsolation` | `RESOLVE_MAPPING` | 同一 JVM 内验证类装载边界；不声称隔离进程级系统属性，也不要求每次提交都是全新类加载器。 |
| `processIsolation` | `COMPILE` | 仅让合成摘要工作在 Gradle 托管的 Worker JVM 内运行，不调用编译器。使用 Gradle 默认、与宿主兼容的 Worker JVM；不根据计划中的 Java 角色选择 JDK。兼容进程可由 Gradle 复用，不要求每个节点创建或销毁一个 JVM。不称为安全沙箱。 |

上述映射不改变节点是否入图；例如 `backend=null` 不会因此新增 `COMPILE`。现行隔离与并发边界见[架构的 FR-22 节](../../ARCHITECTURE.md#fr-22-worker-隔离与并发预算)，配额注册例外以 [ADR-018](../adr/decision-register.md#adr-018-在本项目配置结束时注册-fixture-配额) 为限。保留 [ADR-0001](../adr/0001-independent-native-gradle.md)、[ADR-003/006/007/008](../adr/decision-register.md#adr-003-native-gradle-execution)。此处 ADR-003 是 `docs/adr/decision-register.md` 登记的原生 Gradle 执行决策，执行边界见上引叙事 ADR-0001。[叙事 ADR-0003](../adr/0003-database-update-unique-workspace.md) 则是 Phase 2 数据库更新工作区决策（登记 [ADR-015](../adr/decision-register.md#adr-015-数据库更新任务的调用级唯一工作区)），不是同一项决策。

### 3.3 并发预算

- **作用域是本项目、本次 Gradle 调用的 fixture 节点**；不同项目各用自己的 DSL 配额，不加总成全仓上限，不跨独立调用共享。Gradle 自身的 `--max-workers` / `org.gradle.workers.max`、任务图、可用资源继续约束实际并发。配额是上限，不保证一定达到、调度顺序或公平性。
- 定义逻辑上限 `L = parallel ? maxWorkers : 1`。每个节点任务占一个逻辑槽直到其任务（含 Worker）完成，所以至多有 `L` 个已提交未完成的 fixture WorkAction。`parallel=false` 只把本项目的 fixture 逻辑上限设为 1，不改 Gradle 或其他项目设置。计划、守门和聚合不占此配额。
- `maxProcesses=P` 是**额外的** process 槽：每个 `processIsolation` 节点既占一个逻辑槽，又占一个 process 槽，因此同时在途的 process-isolated fixture 任务最多 `min(L,P)`。其他隔离模式不占 process 槽。它不是所有活着的 JVM、Gradle 空闲 Worker daemon、子进程/RSS 或整机资源的上限；插件不枚举、不杀进程、不自行开进程池。
- 只用 Gradle 公共 BuildService 注册与调度：本项目注册两个无状态用量服务，名称以配额类别和本构建内的完整、无碰撞项目路径区分，不复用工作区服务、不以根项目汇总。在当前项目普通 DSL 配置结束时定稿配额，以最终容量在首次 `registerIfAbsent` 的回调内设置 `maxParallelUsages`。按 [ADR-018](../adr/decision-register.md#adr-018-在本项目配置结束时注册-fixture-配额) 允许本项目 `afterEvaluate` 仅注册这两项服务、给已有节点声明 `usesService`（每节点占逻辑槽，固定 `COMPILE` 另占 process 槽）；不在回调注册任务、连接依赖、访问其他项目或调度。Gradle 持有/释放任务用量，不需要插件锁；`NOT_PLANNED`、`BLOCKED` 节点可能短暂占任务槽，但不会提交或启动 Worker。参见 [`BuildServiceSpec.getMaxParallelUsages`](https://docs.gradle.org/9.9.1/javadoc/org/gradle/api/services/BuildServiceSpec.html#getMaxParallelUsages())。
- `maxWorkers`、`maxProcesses` 均为正整数，即使 `parallel=false`、无 process 节点或空计划也不接受无效值。涉及 fixture 执行时，从任务图准备或计划检查统一以 `AICL-EXECUTION-POLICY-INVALID` 和准确 DSL 字段路径拒绝；不发布受检计划、节点状态，不提交 Worker。两处消费同一受管值；允许 `loomPlan` 已独立写出合法计划，不改变其独立契约。配置只读声明/接 Provider，不解析 fixture、不执行 Worker。禁止全局 semaphore、隐藏执行器、执行监听器调度、跨项目可变访问和 Gradle 内部 API。

### 3.4 失败语义

| 场景 | 节点结果和调度 |
|---|---|
| `failFast=false`，预期 fixture 失败 | Worker 原子发布 `FAILED` 并正常返回，所属 Gradle 节点任务成功；实际后继发布 `BLOCKED`，`blockedBy` 恰为实际直接失败/阻断前置 ID。独立目标不加 `--continue` 也能继续；在所有状态齐备后由聚合按 `(slotToken,type,nodeId)` 稳定汇总并以 `AICL-EXECUTION-FIXTURE-NODE-FAILED` 失败。 |
| `failFast=true`，预期 fixture 失败 | 移除 FR-21 的 `AICL-EXECUTION-POLICY-UNSUPPORTED` 守门拒绝；正常计划先受检。Worker 先原子发布同格式的 `FAILED`，再以 `AICL-EXECUTION-FIXTURE-NODE-FAILED`（附槽位、节点身份和 `failFast` 上下文）抛出业务失败，由 Worker API 使所属 Gradle 节点任务真实失败。不补写未运行后继的 `BLOCKED`；有失败依赖的后继及聚合不执行。 |
| 任一模式，真实异常 | 无效计划、槽位/路径或状态绑定错误、缺文件、提交/序列化/进程启动/运行意外、I/O 或原子发布失败一律真失败。保留既有计划/状态错误码或 Gradle 原生原因，不包装成 fixture 业务 `FAILED`，不发布部分或伪造的业务状态。 |

`true` 只决定何时向 Gradle 报告任务失败，不实现全局停止标志或排队清除。不加 `--continue` 时，接受 Gradle 原生停止规则；已开始的独立工作不由插件取消，竞争中不能承诺某一独立节点一定没开始。显式 `--continue` 时，无失败依赖的任务仍可按 Gradle 规则继续；插件不读取/改写该参数。构建外部取消与超时仍由 Gradle 负责，不保证被强行中断的工作能发布状态。参见[Gradle 失败与 `--continue`](https://docs.gradle.org/9.9.1/userguide/command_line_interface.html#sec:continue_build_on_failure)。

## 4. 审核通过后的任务拆分

- [x] 先补断言：在 `engine` 验证可序列化的成功前置投影、原有摘要/状态与输入错误；在 TestKit 先用 `noIsolation` 验证实际节点单提交、FR-21 兼容和异常边界。`engine` 不依赖 Gradle。
- [x] 在 `gradle-plugin` 接入单次提交与工作区绑定，先通过 `noIsolation` 基线，再接固定三模式和两类服务用量；增加真实 Worker 的隔离、并发和负向用例。
- [x] 实现 `failFast=true` 并替换 FR-21 的 `true` 拒绝断言，保留 FR-21 的默认隔离与其余回归；实跑配置缓存、项目隔离和独立调用。
- [x] 据实际结果同步 PRD、ARCHITECTURE、API、CHANGELOG 及范围规则，保存可复核日志/结果。规格通过不等于 Phase 6 验收或交付；如需偏离已接受 ADR 或收紧为全仓/整机预算，先提交决策，不暗用内部 API 或全局锁。

## 5. 可重复的离线验收

**环境。** 开发基线固定本机已缓存的 Gradle 9.9.1、Java 17、本地插件 classpath/TestKit 与本地文件系统。复用现有双 Fabric fixture（1.20.1 / 1.21.1，按受检计划断言所需节点存在）、空请求、跳过/排除及可选节点用例；不增加网络仓库。TestKit 各调用均 `--offline --no-build-cache --console=plain`，使用独立临时工程，实际运行 `loomBuildFixture`；不以 `help`、`--dry-run` 或 `TaskOutcome.SUCCESS` 代替 Worker/业务证据。

**取证方法。** TestKit 在真实节点的 WorkAction 内取证；允许沿用 `fixtureFailure` 一类的封闭内部测试机制，仅支持记录、有限会合和预定意外异常，不接受任意命令、类名、回调、路径或计划改写。探针默认禁用，不是公共接口。任务侧和 Worker 侧分别在本地读取同一固定探针类的**每次定义时生成的不可变标记**（放在被测的类加载范围内，不从参数复制），并记录各自进程身份；在同 JVM 内用此标记判别类是否由不同加载器定义。相对 PID 仅用来证明同/异进程，不写死 PID，不依赖 `ps`、线程名、Java 版本或进程总数。探针只产出证据，不代写业务状态。

**并发测量。** 用任务专属、只创建一次的 `entered` / `finished` 记录和测试控制器的放行信号；只有 WorkAction 已进入才写 `entered`，完成实际工作、即将退出才写 `finished`。确保候选互不依赖，若前置不同，用 TestKit 专用共同守门任务使两组前置先完成、两候选同时具备资格。使用有明确截止（如单次会合 120 秒）的文件事件会合；超时列出调用/节点和未到事件，验收失败、不跳过，并在测试退出时放行已入场候选。正对照要求两个 `entered` 均先于任一放行，证明真实重叠；单槽对照同图分次放行，检查等待窗口最多一项、首项完成后第二项确实进入且两项均产出结果。测插件上限时让不占被测槽的测试哨兵在等待窗口内完成，排除构建没有进展；仅测 Gradle 自身单 worker 上限时不等待哨兵。不能以固定 `sleep`、总耗时、日志顺序或一次恰好串行作为限额证据；须结合实际会合和公开任务用量配置断言。同项目并行用例显式启用 `--configuration-cache --max-workers=6`，不给候选互加先后边；[配置缓存可用的同项目并行](https://docs.gradle.org/9.9.1/userguide/configuration_cache.html)仍须由正对照实证。

| 编号 / 验收项 | 设置与可核验结果 |
|---|---|
| W1 · 基线与静态图 | 先跑实际 `noIsolation`。声明置换、Groovy/Kotlin 接线、直接边及 12 个槽位类型不变；坏 fixture 的 `help`/`--dry-run` 不解析、不写出、不提交 Worker。原计划与受检计划逐字节相等；固定输入/调用 ID 对比节点状态字节，跨次调用只归一化 `planId` 再比较。用独立摘要公式覆盖有/无 REMAP、artifact/资源/mixin 汇入、基础节点、空图。对每个可运行节点恰一份真实 Worker 记录；`NOT_PLANNED`/`BLOCKED` 为零，包括对未选节点注入业务故障时。 |
| W2 · 三种真实隔离 | 在同次成功调用确认已计划 `RESOLVE_DATABASE`、`RESOLVE_MAPPING`、`COMPILE` 的 Worker：分别为同 JVM/同定义加载器、同 JVM/不同定义加载器、不同 JVM（与所属 Gradle 任务对照）。三个结果都匹配 W1 的摘要/状态。不要求每次类加载或进程冷启动；不接受把三类都提交到同一模式也通过。 |
| W3 · 绑定与原子性 | 覆盖受检计划损坏、把托管文件属性指向外调用或外项目（包括同调用且字节相同）的计划/状态、槽位不符、前置身份或输出绑定错误；内部非法符号链接及既有目标不能被写入或覆盖。违规输入到达受影响节点前/任务内即失败，目标节点无 Worker 记录（发布故障例外）、无部分业务输出；发布失败只清理己方暂存。不声称用摘要辨别复制到合法位置的完全相同字节。保持 FR-21 诊断。 |
| W4 · 逻辑预算 | 双目标各选独立 `RESOLVE_DATABASE` 会合；`parallel=true, maxWorkers=2` 要求峰值至少 2，改为 `maxWorkers=1` 要求峰值 1；恢复 `maxWorkers=2` 但 `parallel=false` 仍为 1。另用 `--max-workers=1` 证明不绕过 Gradle 自身上限。对逻辑/进程服务用途与上限作逐类型断言；用相互矛盾的 fixture 快照验证实际预算仍只从 Gradle DSL 取得。 |
| W5 · 进程预算是额外限制 | 对两个独立目标的 `COMPILE`：`L=2,P=2` 要求真实 process Worker 重叠；仅改 `P=1` 峰值为 1，两项均完成；同配置下两个 `noIsolation` 候选仍须重叠。再用不同目标的 process/in-process 候选验证 `L=1,P=2` 下两者不能重叠、`L=2,P=1` 下可以重叠。候选需满足前置并在正对照验证本身可并行；不把空闲 JVM 数量当预算断言。 |
| W6 · 守门 | 分别对 `maxWorkers`、`maxProcesses` 给 `0`、负数；同时覆盖 `parallel=false`、空计划或没有 `COMPILE` 的非空计划。断言 `AICL-EXECUTION-POLICY-INVALID` 与准确字段、无受检计划/状态/Worker；默认与合法正整数仍正常。仅运行 `loomPlan` 不受 fixture 执行预算守门影响。 |
| W7 · 默认与主动失败 | 沿用双目标 `fixtureFailure`，用 `--max-workers=1` 和 TestKit 临时 `mustRunAfter`（不是生产依赖）让独立乙排在甲的 `COMPILE` 故障后。不加 `--continue`：`false` 时甲任务成功、私有状态 `FAILED`，真实后继 `BLOCKED`、乙成功、聚合失败；`true` 时守门成功、甲任务真失败且 `FAILED` 已发布，甲后继、乙尚未启动的该任务及聚合没有执行/状态。对照 fixture `snapshot.execution.failFast` 与 DSL 相反仍遵守 DSL。 |
| W8 · 已启动与 `--continue` | 并行场景先用会合确认乙的独立 Worker 已在运行，再使甲在 `true` 下真失败；用甲的 TestKit 专用 Gradle finalizer 写任务退出信号，确认甲任务退出后再放行乙，最后核对甲 `TaskOutcome.FAILED` 与乙已入场的 Worker/状态均完成。测试 finalizer 只取证，不成为生产任务或控制插件调度。另跑 `true --continue`，用测试先后约束让乙在甲失败后开始：乙仍完成，甲的依赖后继与聚合不执行，本次返回非零。`false --continue` 中，预期失败仍按默认业务状态路径。 |
| W9 · 真实异常与槽位回收 | 在两种 `failFast` 下分别让真实 WorkAction 抛预定意外，并测失败发布或坏状态；断言所属任务真失败、非业务 `FAILED`、无节点成品/部分文件。用 `maxWorkers=1,maxProcesses=1 --continue` 让独立目标在 process 故障后再进入并完成实际工作，证明同调用的逻辑/进程槽均不泄漏。无需插件销毁空闲 daemon。 |
| W10 · 缓存和项目隔离 | 真执行三模式；同项目 `--configuration-cache` 首次保存、同命令次跑复用、两次不同 `planId` 且均有新 Worker 证据和同等状态；变更 DSL 上限后按新值生效。再以 `--isolated-projects --configuration-cache --max-workers=6` 实跑 `:one:loomBuildFixture :two:loomBuildFixture` 首存次用，`:one` 的单槽被试验候选占用时，`:two` 的两个候选应能同时进入；各项目仍遵守自己的上限。同次 ID 可相同、输出仍分目录且无根项目代写。Gradle 隔离只标为本机基线。 |
| W11 · 独立调用 | 同一只读 fixture 输入工程、同一目标及 build 目录，两个独立 TestKit runner 使用已缓存分发、独立 TestKit home 和 `--project-cache-dir` 并发执行；两个调用都用单槽且要先各有 WorkAction 进入，再放行。核对不同 `planId`、互不等待同一个插件槽、各自状态/证据完整。用同一测试脚本接受的单次调用 TestKit 测试参数仅向一方注入故障，校验另一方完整成功，以及早先调用留存文件字节及路径不变。串行双跑不替代本项。 |

**验收命令。** 指定已缓存 Gradle 路径 `GRADLE_9_9_1_BIN`；新增专项统一命名为 `*FixtureWorker*Test`。条目均须由测试结果、运行日志和对应状态/探针文件证明；全仓门禁含 Checkstyle、Spotless 和 `validatePlugins`。未运行或跳过的项不计通过。

```bash
G="${GRADLE_9_9_1_BIN:?请指定本机已缓存的 Gradle 9.9.1 可执行文件}"
F=(--offline --no-daemon --no-build-cache --rerun-tasks --console=plain)
"$G" :engine:test --tests '*FixtureNodeStateTest' :engine:checkstyleMain :engine:checkstyleTest :engine:spotlessCheck "${F[@]}"
"$G" :integration-tests:test --tests '*FixtureWorker*Test' --tests '*LoomBuildFixture*Test' :gradle-plugin:validatePlugins :gradle-plugin:checkstyleMain :integration-tests:checkstyleTest :gradle-plugin:spotlessCheck :integration-tests:spotlessCheck "${F[@]}"
"$G" :api-model:test :engine:test :integration-tests:test check validatePlugins "${F[@]}"
```

## 6. 已确认边界与实现风险

1. 配额按项目/调用而非整仓或整机计算；固定类型选择隔离而不新增 DSL；`failFast=true` 报真 Gradle 失败而不接管取消。以上是 FR-22 的实现范围，不是 FR-21 基线行为。
2. [公开 BuildService 限制](https://docs.gradle.org/9.9.1/javadoc/org/gradle/api/services/BuildServiceRegistration.html#getMaxParallelUsages())作用于任务，并不天然限制 Worker 数量；仅在“每节点最多一项，所属任务完成前 WorkAction 已结束”的前提下成立。真实并行正对照、异常槽位回收以及配置缓存复用都是硬门槛。若公共 API 与该前提在基线实跑中不符，回到规格评审，不换成插件私有的阻塞锁或执行器。
3. 本机离线门禁不承诺其他 Gradle/JVM/文件系统组合、全机内存限制、真实后端或稳定 Isolated Projects 支持。运行中的 Gradle Worker daemon 可复用，插件对其不做进程寿命承诺。

### 配额接线裁决（2026-11-19）

Gradle 9.9.1 本地最小试验确认：`registerIfAbsent` 首次注册时固定调度容量。事后改登记属性可读回新值，却不改变实际限流；把 DSL Provider 传给提前调用的注册回调，同样会在注册时取值。该问题在没有 Worker 的普通任务上即可重现。容量正确注册时，隐式等待保持用量直至 Worker 结束，无需引入显式 `await()`。

用户已批准 [ADR-018](../adr/decision-register.md#adr-018-在本项目配置结束时注册-fixture-配额) 的窄例外：允许仅在本项目配置结束时首次注册两项预算服务，并给已登记的节点声明 `usesService`。不使用回调创建任务、改动依赖、读取其他项目或调度工作；配置缓存命中时复用已保存的声明，不需要重跑回调。坏预算仍只在 fixture 守门报错，不能影响 `help` 或独立 `loomPlan`。该注册方式已在单项目 Isolated Projects 最小试验验证；仍以生产双子项目实跑和全仓门禁作为验收证据。

## 7. 本地离线验收（2026-11-19）

Gradle 9.9.1 / Java 17 实跑 W1–W11。配额专项 12/12；fixture TestKit 51/51（含 FR-21 回归 20 项）；全仓 41 个 JUnit 套件、659/659，失败、错误、跳过均为 0。Checkstyle、Spotless、`validatePlugins` 通过。真实双子项目复验 Configuration Cache 首存/复用、项目独立配额和各自输出；同目录独立调用实际重叠且输出不冲突。见[未发布变更日志](../../CHANGELOG.md#未发布版本)。本次为单项验收，不代表 Phase 6 汇总验收、正式发布或真实工具链支持。
