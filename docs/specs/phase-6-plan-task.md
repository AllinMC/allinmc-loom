<a id="fr-08aloomplan-任务与本地-fixture-计划适配"></a>

# FR-20：`loomPlan` 任务与本地 Fixture 计划适配
> 主需求：[FR-20](../PRD.md#fr-20)
> 2026-11-18 规格已批准；2026-11-19 已通过 FR-20 本地离线验收，未发版。前置：[Phase 5 FR-17、FR-18、FR-19](fr-07-build-planner.md)已验收。本次单项记录不含固定 DAG 骨架或 Worker；后续完成情况见 [FR-08 汇总](fr-08-gradle-execution.md)。

## 1. 目标与边界

在不把 Gradle 对象带入 Planner 的前提下，将本地、严格校验的 planner fixture 转换为不可变 `PlannerRequest`，调用既有 `BuildPlanBuilder`，由 Gradle `loomPlan` 任务在当前调用的唯一工作区输出完整 `BuildPlan` JSON。fixture 只用于离线验证，记录保持 `unverified`，不代表真实 Minecraft/Loader/backend 支持。

本 FR 不执行 DAG 节点，不注册动态任务，不实现真实后端、真实映射源、编译、重映射、Worker、缓存键、不可变构件发布、诊断报告文件或 CLI；不改变 FR-17、FR-18、FR-19 的模型和纯内存语义。

## 2. 输入与输出

- 新增 `loom.planner.input` 托管 `RegularFileProperty`，默认指向项目内 `fixtures/allinmc-loom.planner.json`。配置阶段只连接 Provider，不读取文件。
- fixture 顶层使用 `schemaVersion: 1`，包含 `snapshot`、`database`、`targetInputs`、`javaAvailability` 和 `policy`。执行时以严格 UTF-8 读取一个 JSON 根值，拒绝重复键、未知字段、时间、随机/调用标识、机器绝对路径，并用随 `engine` 打包的 planner-input v1 Schema（仓库源文件 `engine/src/main/resources/planner-input.schema.json`）检查形状，启用方式见[随包 Schema 注册契约](../API.md#随包-schema-的离线路径断言)。现有 Planner 校验目标与图的语义。记录只允许 `unverified`；映射和 Overlay SHA-256 是 fixture 声明，不下载或校验真实文件。双目标示例 fixture 为 `integration-tests/src/test/resources/fixtures/planner-input-valid.json`。
- `loomPlan` 在执行阶段读取 fixture，调用 `PlannerFixtureLoader.load(Path)` 和 `BuildPlanBuilder.build(request, planId)`。合法空图也输出完整计划；非法输入或结构失败在写出前终止。成功计划先暂存在同目录的临时文件，再原子发布到 `build/allinmc-loom/plans/<invocation-workspace>/build-plan.json`。文件系统不支持原子移动时报错，不降级为直接写最终文件；失败会清理本任务的临时文件。
- `planId` 采用当前 `InvocationWorkspaceService` 的调用级 ID；该 ID 只在 JSON 外层出现，不改变正文或 `planSha256`。输出目录是调用级唯一目录，不作为可复用缓存键。

## 3. Gradle 边界

`AllinMcLoomPlugin` 使用 `tasks.register` 注册 `LoomPlanTask`。任务只声明托管标量、`@InputFile` fixture 和 `@OutputFile`，并以 `@DisableCachingByDefault` 表明当前不承诺缓存复用。任务 Action 只把已解析的文件路径和不可变值传给 engine；不得传递 Project、Task、Configuration、Extension 或 FileCollection 到 Planner/未来 Worker。配置阶段禁止读 fixture、数据库、锁、源树、网络、JDK 或启动进程。

本 FR 只产出计划，不根据计划在执行阶段创建 TaskProvider 或依赖。固定任务骨架和计划输入消费属于 FR-21。

## 4. 任务拆分

- [x] 新增 Planner fixture schema 和纯值 loader。
- [x] 新增 engine loader 的合法/非法/不可变性/路径安全测试。
- [x] 新增 `PlannerSpec`、`LoomPlanTask` 和懒注册接线。
- [x] 新增 TestKit：注册惰性、成功黄金、失败无部分输出、唯一 workspace、Configuration Cache、Isolated Projects。
- [x] 同步 PRD、API、ARCHITECTURE、CONTRIBUTING、CHANGELOG 和范围规则。

## 5. 验收标准

1. `help`、`tasks` 或 `--dry-run` 不读取 fixture，不写计划输出；`loomPlan` 执行时才读取并校验 fixture。
2. 合法 fixture 输出的 JSON 与独立黄金逐字节一致；两次调用正文和 `planSha256` 相同，调用级输出目录不同。
3. 缺字段、未知字段、错误 loader/摘要/枚举、重复绑定、非法 Java 候选、绝对路径或工作区标识均稳定失败；失败不产生计划文件。
4. `loomPlan` 通过 Gradle 9.9.1 TestKit 的配置缓存首跑/复用和 `--isolated-projects`；`validatePlugins`、Checkstyle、Spotless 通过。
5. 生产代码无 Gradle 内部 API、反射、未托管线程、全局锁或执行期动态任务注册；真实 backend 和 Worker 不在本 FR 的支持声明内。

### 本地实测（2026-11-19）

Gradle 9.9.1 离线：loader 26 项、Schema 71 项、`loomPlan` TestKit 9 项，FR-20 共 106/106；全仓 33 套件、528/528（含 37 项 TestKit），失败、错误、跳过均为 0。双 `unverified` 目标的输出与独立黄金正文 `integration-tests/src/test/resources/golden/loom-plan-fixture-v1.content.json` 逐字节一致（22 个节点、30 条直接边）；写出冲突保留原内容并清除临时文件。双子项目 `loomPlan` 在 Isolated Projects 下首次存储配置缓存、再次复用；`validatePlugins`、Checkstyle、Spotless 均通过。

## 6. 风险与后续

当前生产 DSL 尚不能从真实数据库/锁/Overlay/backend 组装完整请求，因此 fixture loader 是明确的离线适配边界。FR-21 必须另行设计固定任务骨架如何消费计划；FR-22 再单独验证 Worker 隔离和资源语义。