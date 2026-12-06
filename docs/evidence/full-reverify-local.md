# 全量复跑复验记录（本地 · 含 FR-24 改动状态）

> 归档约定见 [README](README.md)。本条为**全量复跑背书**：将分散在 CHANGELOG/规格中的
> "本机自证"测试计数升级为一次可复核的完整复跑记录。复跑对象为最接近待发布状态的
> 代码（master + FR-24 错误分类改动）。

## 执行环境

| 项 | 值 |
|---|---|
| 分支 | `fix/fr24-publish-fault-injection` |
| commit | `8a875fd90b0d03a970af27b585fc1c34eddf35aa` |
| 日期 | 2026-12-06 |
| OS | Linux 6.12.86+deb13-amd64 x86_64 |
| Java（宿主） | OpenJDK 17.0.9 |
| Gradle | 9.9.1（仓库 Wrapper） |

## 复跑命令

```
./gradlew check validatePlugins --offline --no-daemon --console=plain --rerun-tasks
./gradlew help --offline --no-daemon --console=plain -Dorg.gradle.unsafe.isolated-projects=true
```

说明：`--rerun-tasks` 强制全量重跑（非增量缓存），串行单进程避免并发污染；
`--offline` 验证离线构建完整性。两件均为维护指南规定的复跑门禁口径。

## 结果

- `check validatePlugins`：**BUILD SUCCESSFUL in 3m 28s**（退出码 0）
- Isolated Projects 烟囱：**BUILD SUCCESSFUL**（退出码 0）

### 测试计数（自 JUnit XML 逐套件统计，非人工转述）

| 模块 | 套件 | 测试 | 失败 | 错误 | 跳过 |
|---|---|---|---|---|---|
| api-model | 3 | 10 | 0 | 0 | 0 |
| engine | 49 | 891 | 0 | 0 | 0 |
| gradle-plugin | 3 | 5 | 0 | 0 | 0 |
| integration-tests | 24 | 133 | 0 | 0 | 2 |
| build-logic | 7 | 62 | 0 | 0 | 0 |
| **总计** | **86** | **1101** | **0** | **0** | **2** |

### 跳过说明

`integration-tests` 的 2 个跳过均为 `FR-10B Fabric 官方来源联网构建验收`
（`FabricOfficialOnlineAcceptanceTest`）：该测试以 `@EnabledIfEnvironmentVariable(
AICL_FABRIC_ONLINE_TEST=1)` 为联网 opt-in 门槛，离线复跑未设此变量，**按设计整类跳过**，
非失败。其联网证据另见 [fabric-real-build 首次联网验证](fabric-real-build-online.md)。

### flaky 情况

本次串行单进程复跑**未出现** `LoomFixtureWorkerBudgetTest` 失败。该套件在全量并发跑时
存在资源竞争 flaky（master 既有、非本次改动引入），串行干净环境下稳定。此现象如实记录，
不掩盖；并发 flaky 根因治理属独立事项，不在本批发版范围。

## 边界

- 本复跑在 Linux 单平台进行；Windows NTFS、macOS APFS 的完整回归未包含，跨平台边界见
  [跨平台矩阵证据摘要](cross-platform-artifact-filesystem.md) 与
  [跳过清单](windows-macos-skip-inventory.md)。
- engine 891/891 与规格 `artifact-publication.md`、CHANGELOG 记载的计数一致；
  `ArtifactPublicationFaultInjectionTest` 为 13/13。
- 本记录为本地复跑证据；托管 CI 的对应验证以合并后流水线为准。原始构建日志见仓库
  `.tmp/full-reverify-pr1.log`（不入库），JUnit XML 于各模块 `build/test-results/`。
