
# FR-28：官方来源、映射 Provider 与许可门禁

> 主需求：[FR-28](../PRD.md#4-功能需求fr)

## 1. 背景与目标

本规格为 FR-28 的实施规格，上游边界见 [phase-8-fabric-target](fabric-target.md)。

## 2. 需求（要什么）

### 范围、依赖与边界

在 [FR-26](backend-spi.md) 与 [FR-27 fixture 基线](fabric-target.md#第一阶段已完成)之上，为 `1.21.11` + Fabric Loader `0.20.1` 确认 Mojang/Fabric Meta/Maven 官方来源、映射与兼容工具的公开 API、版本、许可和实际摘要核验责任。该门禁是 FR-29–FR-32 执行接入的前置，不下载或证明构件、不以候选响应替代执行期核验，不审批新 Loader、Yarn/named 正式编译视图、游戏启动或发行。

审查记录必须可溯源至发布来源、版本或修订和许可文本；明确由哪个步骤校验来源 URI、实际 SHA-256、namespace/转换链以及失败行为。批准的 tiny-remapper `0.15.0` 与 mapping-io `0.7.1` 按 [ADR-021](../adr/decision-register.md#adr-021-真实-remap-仅在-process-isolated-worker-执行)隔离于 Worker；候选间的合规责任与实际 JAR/POM 的校验记录不同，任一门禁缺失都不能接入真实执行。

## 3. 设计（怎么做）

设计边界与上游契约见 §2「范围、依赖与边界」及所引规格。

## 4. 任务拆分

实施已随上游 Phase 8 批次完成，未单列任务拆分。

## 5. 验收标准

目标范围内的 G0 技术审查已完成，不等于正式分发审批。

- 逐项核对来源、精确坐标、公开 API、许可证与执行期 checksum/provenance 责任，不能用 `latest`、未知来源、未验证插件实现或未经审查的复制代码作为替代。正式目标当前只选 `official → intermediary`。
- [Phase 8 §8.6](fabric-target.md#86-fr-28-来源审查结论截至-2026-11-20)是审查结论的详细真源；保留当日候选与门禁的原始审查记录由维护者本地留存，获准工具组合再见 [§8.11](fabric-target.md#811-真实-remap-process-isolated-worker-内部-probe已实现)。后续正式来源、真实构件及运行分别验收。正式发行仍需独立复核第三方材料和 Mojang/Fabric 相关分发责任。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
