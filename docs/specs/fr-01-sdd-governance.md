# FR-01：SDD 治理与仓库文档基线

> 主需求：[FR-01](../PRD.md#fr-01)

## 目标与边界

在 Phase 0 建立可维护的需求、设计、协作和发版文档，让维护者能区分规划、实施授权、本地验收和正式交付。范围包括文档导航、项目规则、ADR 索引、版本真源、MIT 许可和忽略配置。插件骨架由 [FR-02](fr-02-plugin-foundation.md) 验收；本规格不改代码、版本、CI 或已接受的决策，也不授权实施任何阶段。

## 治理入口与依赖

本项是 Phase 0 的治理前置，沿用[产品身份](../adr/decision-register.md#adr-001-product-identity)与[独立实现](../adr/decision-register.md#adr-002-independent-implementation)的既有决策。需求与交付状态归 [PRD](../PRD.md)，阶段与 FR 的关系归 PRD 路线；每项工作范围与验收证据归 [功能规格](README.md)。当前机制归 [架构](../../ARCHITECTURE.md)，公共行为归 [API](../API.md)，变更归 [未发布日志](../../CHANGELOG.md#未发布版本)。[维护流程](../../CONTRIBUTING.md)、[规则索引](../../.claude/rules/README.md) 和 [ADR 导航](../adr/README.md) 指向各自的权威入口，不另立一套状态表或决策正文。

## 可核验判据与证据

- 从 [README](../../README.md) 可到达维护文档和规则索引；每项已登记 FR 可定位唯一主规格，反向链接回同一稳定锚点。需保留可复核的历史规格、证据与链接，不将实施草案视作验收或授权。
- 已接受的决策正文不变，登记和叙事编号可区分；版本以根 [`VERSION`](../../VERSION) 为准，[MIT 许可](../../LICENSE)与忽略配置 `.gitignore` 存在，过程证据不成为入库依赖。验收通过但未正式发版的 FR 不标为已交付。
- 2026-11-17 的 Phase 0 本地验收将治理基线列为已完成的前置；[未发布日志](../../CHANGELOG.md#未发布版本) 保留初始化记录。本轮仅核验文档、链接与状态，不产生新的运行或发行证据。
