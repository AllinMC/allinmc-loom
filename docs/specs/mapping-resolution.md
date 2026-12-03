# FR-06：自动、可解释、可锁定的映射解析

> 主需求：[FR-06](../PRD.md#4-功能需求fr)

## 1. 背景与目标

Phase 4 让构建维护者能说明为什么选择了一份映射，并在普通校验中重放同一来源和内容，而不是随候选变化静默漂移。仅验收本地 `unverified` fixture 与项目级 v1 锁，不验收真实来源、下载、反编译、重映射、Planner 或 Minecraft/Loader 后端。后续真实来源切片不回填为 Phase 4 证据。

## 2. 需求（要什么）

本规格为汇总入口，范围内/外边界见 §1 与所列子规格。

## 3. 设计（怎么做）

### 依赖与设计入口

锁的目标身份来自 [FR-03 的 DSL 快照](dsl-and-immutable-model.md)和 [FR-04 的本地数据库](version-database.md)。遵循[自动映射决策](../adr/decision-register.md#adr-005-automatic-mapping)与[显式项目锁 ADR](../adr/0005-explicit-project-mapping-lock.md)；当前任务契约见 [API](../API.md#loomupdatelock)。子规格按依赖顺序推进，各自负责具体契约：

1. [FR-14：Provider SPI 与 fixture 模型](mapping-provider-spi.md)提供请求、候选和来源记录边界。
2. [FR-15：确定性候选解析](mapping-resolver.md)消费 FR-14 的模型，输出可解释的选择或稳定诊断。
3. [FR-16：离线锁及 `loomUpdateLock`](mapping-lockfile.md)消费 FR-15 的选择，验证项目锁的更新与只读重放。

## 4. 任务拆分

本规格未单列任务拆分；子规格任务见所列各规格。

## 5. 验收标准

- 在独立工程用固定目标和 fixture 首次写锁，新增优先级更高的候选后只读重放仍使用旧选择且锁字节不变；确认显式更新才切换，修改选中字节或模拟发布失败时保留原锁。规范证据应保留合法 fixture 信息而排除机器绝对路径。
- 2026-11-18 [未发布日志](../../CHANGELOG.md#未发布版本)和本地汇总记录表明 FR-14、FR-15、FR-16 已通过离线验收；补验发现的 canonical provenance 路径泄露已修复并以回归及可移植性探针验证。Windows、macOS、网络文件系统及真实 provider 不在该次证据内，未发版。本规格不授权后续实现。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
