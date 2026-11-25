# FR-07：纯构建规划与确定性 DAG

> 主需求：[FR-07](../PRD.md#fr-07)

## 目标与边界

Phase 5 把已验证的不可变输入及显式 fixture 能力转为可解释的目标结果、确定性依赖图与可比对的计划。规划在 `api-model` / `engine` 内完成，不探测外部工具，不访问文件或网络，也不执行节点。`loomPlan` 的 Gradle 接线、Worker、真实 backend 和构件缓存均不在此项验收内。

## 依赖与设计入口

消费 [FR-03 的 DSL 快照](phase-1-dsl-and-immutable-model.md)、[FR-04 的数据库记录](phase-2-version-database.md)、[FR-05 的 Overlay manifest](phase-3-source-overlay.md)和 [FR-06 的锁定映射身份](fr-06-mapping-resolution.md)，不在规划过程中重新解析来源。规划与执行的分层见[架构](../../ARCHITECTURE.md#7-关键裁决与不做项)；目标与节点身份以各子规格为准，规范字节见 [API](../API.md#fr-19-规范-json-计划)。子规格按依赖顺序为：

1. [FR-17：不可变模型与目标解析](phase-5-build-planner.md)，产出已解析或跳过的目标与稳定诊断。
2. [FR-18：内存 DAG 与校验](phase-5-build-dag.md)，保留目标隔离和结构失败的不同边界。
3. [FR-19：规范 JSON 与内容身份](phase-5-build-plan-json.md)，只将合法图投影到 v1 计划。

## 汇总验收与证据

- 双目标用例中，一个目标的声明错误不吞掉另一个合法目标；非法边或环使整图只返回诊断，不发布部分图或计划。用独立黄金样本核验成功计划的正文、摘要和完整 JSON；仅改变输入声明顺序或调用 ID 不改变同语义正文的摘要。
- 2026-11-18 [未发布日志](../../CHANGELOG.md#未发布版本)记录 FR-17、FR-18、FR-19 的本地离线汇总通过，包括独立黄金、全仓回归及随包 Schema 核对。维护者可按 [FR-19 门禁](../../CONTRIBUTING.md#fr-19-本地离线门禁维护者)复验。结果只证明纯规划，不证明阶段 6 执行、实机/真实后端或正式交付；本规格不授权后续实现。
