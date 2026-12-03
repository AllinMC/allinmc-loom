# ADR-0008：engine 公开门面的实现逻辑下沉 internal

## 状态

提议中

## 背景

`engine` 模块根包 `cn.allinmc.loom.engine` 平铺了上百个类型，违反 `architecture-invariants` §1"模块内按职责划分实现包"的约束。深入核查（见本 ADR 附属分析）确认其根源不是简单的"文件放错目录"，而是两层结构性问题：

1. **38 个公开契约/门面类自身承载实现逻辑**。这些类型（`BuildPlanBuilder`、`FabricArtifactDownloader`、`MappingResolver`、`PlannerFixtureLoader` 等）被 `docs/API.md`、`ARCHITECTURE.md` 点名，是公开契约，`architecture-invariants` 与 ADR 要求"公开类型 FQCN 不变"，因此不能整体改包，只能把方法体内的实现逻辑下沉到 `engine.internal`，根包转为薄门面委托壳。
2. **15 个 package-private 协作类深嵌在门面协作网中**。它们承载 `internal` 尚无等价物的实质逻辑（`ArtifactPathRules` 的摘要/文本校验、`BuildPlanJson` 的计划投影、`FabricMappingArchive` 的 ZIP 结构复验、`MappingLockCodec` 的规范编解码等），孤立搬迁会被迫提升为 public，反而扩大 API 表面。

已有的迁移模板证明路线正确：`BuildDagValidator` → `internal.planner.DagValidation`、`ChecksumVerifier` → `internal.digest.Sha256`、`FabricServerRunner` → `internal.fabric.server.FabricServerRun` 等约 12 个公开门面已是纯委托壳，实现完全在 `internal`。本决策把这一未完成的模式推广到全部公开门面。

当前状态：`gradle-plugin` 的实现类已按职责收编进 `gradle.internal` 各子包，插件根包仅余 DSL 契约/入口，布局整洁。`engine` 侧 `internal` 各职责子包虽已建立并承载部分实现，约 12 个公开门面也已是纯委托壳，但其余公开门面仍自带实现逻辑、15 个 package-private 协作类仍滞留根包未归位——`engine` 是四个模块中分包唯一未收口的。

## 决策

按既有"公开门面委托 `internal` 实现"模板，把 `engine` 根包 38 个公开契约/门面类的实现逻辑系统性下沉到 `engine.internal` 对应职责子包，根包保留 FQCN 不变的薄门面；同步把 15 个承载实质逻辑的 package-private 协作类归位到对应子包。公开类型 FQCN、公开方法签名、行为语义全部保持不变。

迁移目标子包沿用现有职责划分：`internal/artifact`、`internal/planner`、`internal/database`、`internal/overlay`、`internal/fixture`、`internal/mapping`、`internal/fabric`（含嵌套 `packaging`/`server`/`official`）、`internal/digest`、`internal/identity`、`internal/schema`。

## 理由

- **符合架构不变量**：直接落实"模块内按职责划分实现包"，消除根包平铺，让 `internal` 成为唯一实现所在。
- **不破坏公共契约**：FQCN 与公开签名不变，下游（`gradle-plugin`、候选消费方、API 文档承诺）零感知。这是与"改包"方案的根本区别，后者违反已接受的架构决策。
- **沿用已验证模板**：约 12 个门面已是该模式成品并经 863 个测试验证，证明模式可行、测试可有效兜底。
- **消除冗余适配层**：门面自带实现使根包与 `internal` 之间形成套娃式中转，造成类型分叉与认知负担，下沉后门面直调 `internal`，层次清晰。

## 后果

正面：

- `engine` 根包从约 108 个类型收敛到纯公开契约/薄门面，职责边界清晰可读。
- 实现集中于 `internal`，package-private 协作类归位后不再被迫扩大可见性。
- 依赖方向统一为门面 → 契约/实现，不再有内部反向依赖。

负面与约束：

- **工作量大且为语义重构**：`PlannerFixtureLoader`（844 行）、`MappingLockCodec`（518 行）、`FabricExecutionMetadataLoader`（509 行）等单类即大型重构，全部 38 个门面是数百处方法体迁移。
- **测试假绿风险**：行为保持依赖测试覆盖；覆盖不足的路径（尤其并发、文件系统边界、错误投影）可能在重排语句时引入偏差而测试未捕获。
- 必须**分切片、逐子包推进**，每片独立可验收，禁止一次性大爆炸迁移。
- 下沉过程中若发现某公开类型实为未使用的内部实现，应先确认其契约地位再决定是否下沉或降级，不得擅自改包。

## 备选方案

- **整体改包进 internal**：把公开实现类直接移入 `internal` 并改 FQCN、同步改 API 文档。落选——违反"公开类型 FQCN 不变"的已接受架构决策，破坏对外承诺。
- **仅迁 package-private 类不动门面逻辑**：落选——核查证实这些类多被根包门面引用，孤立搬迁被迫提升 public，扩大 API 表面，方向错误。
- **维持现状记为技术债**：落选——根包平铺持续恶化可读性，且与 `gradle-plugin` 已完成的整洁布局形成不一致，长期成本更高。

## 执行切片建议（非决策正文，供立项参考)

按子包耦合度从低到高分批，每批独立可测试验收：

1. `internal/digest`+`internal/identity`+`internal/database`（`ChecksumVerifier` 已薄、`InputKeyCodec`、`VersionDatabaseLoader`/`VersionSchemaValidator`）。
2. `internal/planner`（`BuildPlanBuilder` 编排、`PlannerFixtureLoader` 解析主体、`InputKeyCodec`、`LoomSnapshotBuilder`）。
3. `internal/overlay`（`OverlaySelectedSources`、`SourceOverlayResolver`）。
4. `internal/mapping`（`MappingLockCodec`/`MappingLockPublisher`/`MappingLockWorkflow`/序列化器/`MappingResolver` 逻辑）。
5. `internal/artifact`（`ArtifactManifestCodec`/`ArtifactPublisher`/`ArtifactManifestPublisher` 逻辑）。
6. `internal/fabric`（最大的一批：下载、执行元数据、打包、服务端、来源、映射、发布各 workflow 逻辑）。
7. `internal/fixture`（`FixtureBackendRegistry`/`FixtureBackendResolver`/`FixtureExecutionPlan`/`FixtureMappingProvider`/`FixtureNodeState` 序列化逻辑）。

每片完成后跑 `:engine:check`（863 测试）+ `:integration-tests:check`（133 测试）验证零回归，再推进下一片。
