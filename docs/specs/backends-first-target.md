# FR-10：后端 SPI 与首个已验证现代目标

> 主需求：[FR-10](../PRD.md#4-功能需求fr)

## 1. 背景与目标

本规格汇总 FR-10 后端 SPI 与首个已验证现代目标的范围与验收证据。

## 2. 需求（要什么）

### 范围与非目标

先定义可解释的后端能力、工具链和步骤模型，再用一个精确 Fabric 目标验证官方输入、编译重映射和运行的完整边界。通用正式 backend registry、其他 Loader/目标、通用 `loomBuild`、正式分发和跨平台支持不因该目标通过而视为完成。客户端和正式构件离线复用各自待批准、独立验收。

## 3. 设计（怎么做）

### 依赖与设计边界

依赖 [FR-09 构件引擎](artifact-engine.md)中已验收的对象与清单原语；按 [FR-26 纯值 SPI](backend-spi.md) → [FR-27 Fabric 目标](fabric-target.md)推进。FR-26 保持 Planner/BuildPlan 契约与 fixture 语义；FR-27 的 Gradle 固定任务、Worker 隔离及 Java host/compiler/worker/runtime 不进入纯值模型，也不把 `COMMITTED` 当作运行证据。现行 `real` 只读在线重放独立映射锁，保持默认关闭、`local` preview 和 `loomBuildFixture`。

## 4. 任务拆分

本规格未单列任务拆分；子规格任务见所列各规格。

## 5. 验收标准

已验证的真实目标仅为 Minecraft `1.21.11` + Fabric Loader `0.20.1`、Java 21 的正式构件与本机 Linux 服务端；本地 Maven 候选是另一道门禁。

- **SPI**：按 [FR-26 模型与本地验收](backend-spi.md#71-本地验收记录)核对正反例、不可变性、稳定诊断和原计划 golden；fixture 成功不能充当真实执行。
- **正式构件**：审查来源与许可（技术门禁），证明精确元数据、实际输入字节、锁只读重放、Java 21 编译/重映射/打包和调用级 `COMMITTED`。以 [Phase 8 G0–G8 矩阵](fabric-target.md#85-第二阶段验收矩阵草案)、[第一正式来源](fabric-target.md#814-fr-27-第一正式来源切片)与 [Overlay 独立验收](fabric-target.md#815-fr-27-source-overlay-正式链接线)分批核对。
- **运行与安装**：[Linux 实机 G7/G8](fabric-target.md#819-linux-服务端实机验收)须有同次模组初始化、健康和受控退出；[FR-35 Maven 候选门禁](gradle-candidate-gate.md#5-验收标准)须有严格生产和独立版本化消费者实际执行。实机、候选交付物、托管记录与正式支持/分发审批互不替代；候选只在本地通过，托管未运行。
- **在线 client 原件复用**：[FR-45](wcpe-client-cache.md) 是正式准备中的可选下载优化。受控来源、真实命中和端到端正式构件证据分别判定，不扩展目标。
- **计划不计过关**：[FR-36 锁定正式输入离线复用](locked-offline-reuse.md)的执行仍阻塞，[FR-37 真实客户端 smoke](client-smoke.md)待单独批准；两项均未验证，不覆盖 [Phase 8 原始证据](fabric-target.md)，也不自动授权 FR-11 或发版。

## 6. 风险 / 待定

风险相关内容见 §5「计划不计过关」小节（FR-36 执行阻塞与 FR-37 待批准）。
