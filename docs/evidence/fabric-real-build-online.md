# fabric-real-build 真实 Fabric 联网构建证据摘要

> 归档对象：FR-27 真实 Fabric 构建链在干净托管环境的首次联网验收。
> 主规格：[fabric-target](../specs/fabric-target.md)。

## 1. 证据来源

持续集成工作流的 `fabric-real-build` job（见 [`.github/workflows/ci.yml`](../../.github/workflows/ci.yml)）让 FR-27 真实链在干净托管 Ubuntu 环境真正执行，而非 opt-in 跳过。该 job 仅在 master 推送或手动触发时运行——每次都要联网下载官方构件（架构上拒绝跨调用复用），成本较高，故不在普通 push/PR 上跑。

## 2. 实跑记录

- **run 编号**：`47555520908`（GitHub Actions，可联网复核原始日志）。
- **结果**：`BUILD SUCCESSFUL in 2m10s`；端到端冷构建耗时约 130 秒（含 prepare 联网下载官方构件，只记录不卡阈值，用于观察 prepare 瓶颈趋势）。
- **环境**：
  - `AICL_FABRIC_ONLINE_TEST=1`，使 `FabricOfficialOnlineAcceptanceTest` 真正执行而非整类跳过；
  - 宿主与测试 JVM 用 Java 17；compile/remap 工具链经 `JAVA_HOME_21_X64` 注入 Java 21（`set-default: false`）；
  - `org.gradle.java.installations.auto-download=false`，坚持不自动下载、不引入未校验二进制；
  - 外层 `--offline` 仅启动单个 opt-in TestKit，联网发生在内层 TestKit 构建访问 Mojang/Fabric 官方源。
- **测试目标**：`:integration-tests:test --tests 'cn.allinmc.loom.gradle.FabricOfficialOnlineAcceptanceTest'`，产出 `COMMITTED` 发布证据。

## 3. 边界声明

- 这是**单次、单目标**（固定 Minecraft `1.21.11` + Fabric Loader `0.20.1`、Java 21）的联网构建验收，证明真实官方来源链在干净托管环境可端到端执行并提交 `COMMITTED`。
- 不构成正式 Fabric 支持声明、离线构件复用、跨平台或游戏运行证据；不验证客户端/服务端运行。
- 原始日志导出与归档属[联网待办](README.md#待办联网)；本地当前只归档索引、结论与可复跑方式。

## 4. 复跑方式

`fabric-real-build` 仅响应 master 推送或 `workflow_dispatch` 手动触发；本地不具备联网授权时不可复跑。手动触发后在 GitHub Actions 页面选择该工作流即可，矩阵配置与注入见 `ci.yml` 同名 job。
