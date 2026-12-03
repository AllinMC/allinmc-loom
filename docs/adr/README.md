# 架构决策记录（ADR）

记录本项目的重大架构决策：背景、决策、理由、后果与被否的备选。叙事 ADR 一条一页，便于后来者理解“为什么是这样”。

## 项目叙事 ADR

| 项目本地编号 | 决策 | 状态 |
|---|---|---|
| 0001 | [独立实现与原生 Gradle 执行边界](0001-independent-native-gradle.md) | 已接受 |
| 0002 | [使用 NetworkNT JSON Schema 校验器](0002-json-schema-validator.md) | 已接受 |
| 0003 | [数据库更新任务使用调用级唯一工作区](0003-database-update-unique-workspace.md) | 已接受 |
| 0004 | [Source Overlay 稳定选择与 manifest 边界](0004-source-overlay-manifest.md) | 已接受 |
| 0005 | [按项目显式发布可重放的映射锁](0005-explicit-project-mapping-lock.md) | 已接受 |
| 0006 | [候选门禁由 Gradle Kotlin 组合构建管理](#adr-0006) | 已接受 |
| 0007 | [路径使用类型化 API，随包路径断言离线注册](#adr-0007) | 已接受 |
| 0008 | [engine 公开门面的实现逻辑下沉 internal](0008-engine-logic-internalization.md) | 提议中 |

两份后续叙事 ADR 的正文依赖实现文件，随所引用的实现原样入库。文档基线保留编号和状态，不把索引说明当成新的裁决。

<a id="adr-0006"></a>

### ADR-0006：Gradle Kotlin 候选门禁

叙事原件路径为 `docs/adr/0006-kotlin-candidate-build-logic.md`；现行入口与验证证据见 [FR-35 主规格](../specs/gradle-candidate-gate.md)。

<a id="adr-0007"></a>

### ADR-0007：类型化路径与离线 Schema 路径断言

叙事原件路径为 `docs/adr/0007-offline-path-schema-assertions.md`；对使用者有效的契约见[随包 Schema 的离线路径断言](../API.md#随包-schema-的离线路径断言)。

## 开发包决策登记导航

[`decision-register.md`](decision-register.md) 保留原 `ADR-xxx` 编号及决策正文，是开发包决策登记的真源；上表的 `000x` 是本目录叙事文件的编号，不与登记编号混用或重排。下表均链接到该登记，不另立决策。

[ADR-0002](0002-json-schema-validator.md) 与登记 [ADR-014](decision-register.md#adr-014-phase-2-json-schema-校验库)中的 `schemas/target.schema.json` 保留为当时的仓库路径。现行仓库测试夹具 `integration-tests/src/test/resources/fixtures/target.schema.json` 与[消费项目 DSL 默认路径](../API.md#loomvalidatedatabase)不是同一位置。

| 登记编号 | 决策 | 登记状态 |
|---|---|---|
| ADR-001 | [Product identity](decision-register.md#adr-001-product-identity) | 已接受 |
| ADR-002 | [Independent implementation](decision-register.md#adr-002-independent-implementation) | 已接受 |
| ADR-003 | [Native Gradle execution](decision-register.md#adr-003-native-gradle-execution) | 已接受 |
| ADR-004 | [Source overlays](decision-register.md#adr-004-source-overlays) | 已接受 |
| ADR-005 | [Automatic mapping](decision-register.md#adr-005-automatic-mapping) | 已接受 |
| ADR-006 | [Gradle API discipline](decision-register.md#adr-006-gradle-api-discipline) | 已接受 |
| ADR-007 | [JVM separation](decision-register.md#adr-007-jvm-separation) | 已接受 |
| ADR-008 | [Lock-free artifact correctness](decision-register.md#adr-008-lock-free-artifact-correctness) | 已接受 |
| ADR-009 | [Version database as source of truth](decision-register.md#adr-009-version-database-as-source-of-truth) | 已接受 |
| ADR-010 | [One public plugin ID](decision-register.md#adr-010-one-public-plugin-id) | 已接受 |
| ADR-011 | [Phase 0 构建基线与模块边界](decision-register.md#adr-011-phase-0-构建基线与模块边界) | 已接受 |
| ADR-012 | [Isolated Projects 下的模块本地配置](decision-register.md#adr-012-isolated-projects-下的模块本地配置) | 已接受 |
| ADR-013 | [Phase 1 Java 托管 DSL 与不可变快照边界](decision-register.md#adr-013-phase-1-java-托管-dsl-与不可变快照边界) | 已接受 |
| ADR-014 | [Phase 2 JSON Schema 校验库](decision-register.md#adr-014-phase-2-json-schema-校验库) | 已接受 |
| ADR-015 | [数据库更新任务的调用级唯一工作区](decision-register.md#adr-015-数据库更新任务的调用级唯一工作区) | 已接受 |
| ADR-016 | [Source Overlay 稳定选择与 manifest 边界](decision-register.md#adr-016-source-overlay-稳定选择与-manifest-边界) | 已接受 |
| ADR-017 | [显式发布项目级映射锁文件](decision-register.md#adr-017-显式发布项目级映射锁文件) | 已接受 |
| ADR-018 | [在本项目配置结束时注册 fixture 配额](decision-register.md#adr-018-在本项目配置结束时注册-fixture-配额) | 已接受 |
| ADR-019 | [FR-24 engine 的共享对象发布与私有降级](decision-register.md#adr-019-fr-24-engine-的共享对象发布与私有降级) | 已接受 |
| ADR-020 | [FR-25 两阶段原子清单与保守恢复](decision-register.md#adr-020-fr-25-两阶段原子清单与保守恢复) | 已接受 |
| ADR-021 | [真实 remap 仅在 process-isolated Worker 执行](decision-register.md#adr-021-真实-remap-仅在-process-isolated-worker-执行) | 已接受 |
| ADR-022 | [Fabric 正式任务链先以 opt-in 固定链接线](decision-register.md#adr-022-fabric-正式任务链先以-opt-in-固定链接线) | 已接受；由 ADR-024 部分取代（任务注册与模式边界） |
| ADR-023 | [Fabric 编译器与本地验收版本边界](decision-register.md#adr-023-fabric-编译器与本地验收版本边界) | 已接受 |
| ADR-024 | [Fabric 正式来源使用独立 v2 映射锁](decision-register.md#adr-024-fabric-正式来源使用独立-v2-映射锁) | 已接受（第一正式来源切片已通过联网构件构建与离线专项） |

> ADR 有意稀少，只记录长期影响且有争议的架构取舍。理解当前架构先看 [`../../ARCHITECTURE.md`](../../ARCHITECTURE.md)，需要追溯原因时再按需查看 ADR。
