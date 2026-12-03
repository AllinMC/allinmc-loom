
# FR-33：最终模组对象与调用清单提交

> 主需求：[FR-33](../PRD.md#4-功能需求fr)

## 1. 背景与目标

本规格为 FR-33 的实施规格，上游边界见 [phase-8-fabric-target](fabric-target.md)。

## 2. 需求（要什么）

### 范围、依赖与边界

消费 [FR-32](compile-remap-package.md) 本次 `VERIFIED` 的模组候选；按 [FR-24](artifact-publication.md)无覆盖地发布已复验的对象（具备共享条件时共享，否则按协议使用调用私有副本），随后按 [FR-25](invocation-recovery.md)以不覆盖语义提交 `COMMITTED`。不能用共享对象路径、sidecar 或 Gradle 任务成功替代本次最终清单；共享对象不是 Gradle 普通输出。

Fabric sidecar 绑定目标、工具链、映射、provenance、编译／重映射／源覆盖身份与实际对象，严格规范编码，不改通用 manifest v1，也不混淆不同摘要。重复发布须复验后才可认同；冲突闭锁；失败不产生新的 `COMMITTED`，不移除已发布对象或其他调用，受控残留按 FR-25 处理。此处发布的是**最终模组 JAR**，不改变 [FR-30 输入共享守卫](verified-artifacts.md)，不是可供离线复用的官方输入库，不做游戏运行、远程分发、通用执行报告或 GC。

发布边界区分宿主文件路径与清单中的逻辑字段，见[路径与协议边界](../../ARCHITECTURE.md#路径与协议边界)；通用 manifest v1 沿用 [FR-25 的清单契约](invocation-recovery.md#32-规范-json-字段)。

## 3. 设计（怎么做）

设计边界与上游契约见 §2「范围、依赖与边界」及所引规格。

## 4. 任务拆分

实施已随上游 Phase 8 批次完成，未单列任务拆分。

## 5. 验收标准

engine 编排、正式链发布与独立调用隔离均有证据。

- 按 [§8.10](fabric-target.md#810-fr-33-engine-only-发布编排已实现)及 [G6](fabric-target.md#85-第二阶段验收矩阵草案)比对候选、对象、清单、sidecar 的归属、路径、长度和实际 SHA-256，验证规范 JSON、幂等、冲突与失败不覆盖。
- [§8.14](fabric-target.md#814-fr-27-第一正式来源切片)的正式发布证据独立于 engine-only；[§8.15](fabric-target.md#815-fr-27-source-overlay-正式链接线)分开记录双调用、单侧发布前失败与确定性补验。应保留每次调用的实际对象及清单，验证失败侧不阻断健康侧；这些用例不能替代 Phase 7 文件系统/中断压力或游戏 smoke。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
