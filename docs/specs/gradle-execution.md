# FR-08：Gradle 固定任务骨架与离线 Worker 执行

> 主需求：[FR-08](../PRD.md#4-功能需求fr)

## 1. 背景与目标

Phase 6 将 [FR-07 的计划](build-planning.md)交给原生 Gradle 任务图，只演练 `unverified` fixture 的计划、依赖、失败和资源隔离。不是通用 `loomBuild`，不接真实后端或工具链，不生成、缓存、发布真实模组构件或公共执行报告。

## 2. 需求（要什么）

本规格为汇总入口，范围内/外边界见 §1 与所列子规格。

## 3. 设计（怎么做）

### 依赖与设计入口

沿用 [ADR-0001](../adr/0001-independent-native-gradle.md) 的原生 Gradle 边界：配置阶段只登记本项目的固定 `TaskProvider` 与静态依赖，执行阶段消费本次受检计划，不增加任务或依赖，不另起调度器、不用全局锁或共享可变输出。[ADR-018](../adr/decision-register.md#adr-018-在本项目配置结束时注册-fixture-配额)仅裁决配额接线例外，不改变固定图。子规格按依赖顺序为：

1. [FR-20：`loomPlan` 与本地计划适配](plan-task.md)，负责受控输入到完整计划的输出。
2. [FR-21：固定任务骨架与失败隔离](execution-skeleton.md)，负责同调用守门、直接依赖和默认失败传播。
3. [FR-22：fixture Worker、预算和主动停止](worker-execution.md)，在 FR-21 的骨架内接线三种隔离；现行 `failFast=true` 以 FR-22 为准，不沿用 FR-21 当时的拒绝行为。

## 4. 任务拆分

本规格未单列任务拆分；子规格任务见所列各规格。

## 5. 验收标准

- 以独立黄金核对 [计划输出](../API.md#loomplan)，失败不得留下部分计划；实际执行 [`loomBuildFixture`](../API.md#loombuildfixture)，验证守门、直接依赖、默认目标隔离及 `failFast` 的 Gradle 原生语义。用真实 Worker、并发正对照及异常后的槽位释放证明隔离和预算。
- 实际运行双子项目的任务，分别检查配置缓存首存、次跑复用和项目输出隔离；另核对同目录独立调用互不串扰。不以 `help`、`--dry-run` 或单项验收替代汇总证据。复跑入口见[本地离线汇总门禁](../../CONTRIBUTING.md#phase-6-本地离线汇总门禁)。
- 2026-11-19 在 Gradle 9.9.1 / Java 17.0.9 的[本地离线汇总](../../CHANGELOG.md#phase-6-本地离线汇总验收)通过，未发版。只覆盖本机 fixture，不外推 Isolated Projects 稳定支持、跨平台、真实工具链、后端或实机；阶段验收不自动授权后续实现。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
