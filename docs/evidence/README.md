# 证据归档索引

本目录归档 AllinMC Loom 各 FR 验收的**证据索引与摘要**，以及可直接填充的实机留档模板。它的目的是把散落在各规格正文、维护者本地留存记录中的证据入口集中起来，使复核者能据此判断"哪些已实证、哪些仍待补、如何复跑"。

## 归档纪律

本目录严格遵守 [release-gates](../specs/release-gates.md) 与 [scope-discipline](../../.claude/rules/scope-discipline.md) 的纪律：

- **只归档已有事实**：每条记录必须能对应到一次真实发生过的运行（本地或托管 CI），写明运行环境、命令、结果与边界。绝不把"计划""配置""待办"写成"已验证"。
- **区分证据形态**：原始日志、JUnit XML、托管 CI run 页面是**原始证据**；本目录的 Markdown 是**索引与摘要**。摘要不等于原始证据，只作为入口与复跑指引。
- **可复核性分层**：
  - 托管 CI run 有公开 run 编号与矩阵页面，任何人可联网复核原始日志；
  - 本地实机/本机验收的原始日志由维护者本地留存，仓库内只归档摘要与可复跑命令，复核须由维护者出示原始证据或授权复跑。
- **跳过透明化**：受平台门卫（`assumeTrue`）保护的测试在不同平台上的实际跳过情况必须登记，不得用"跳过"冒充"通过"，也不得让跳过项无记录。
- **不外推**：Linux 的证据不外推到 Windows/macOS；单次实机运行不外推为稳定可重复；合成材料不替代真实官方原件。

## 归档条目

| 条目 | 类型 | 范围 | 状态 |
|---|---|---|---|
| [cross-platform-artifact-filesystem.md](cross-platform-artifact-filesystem.md) | 托管 CI 证据摘要 | FR-24/FR-25 跨平台文件系统矩阵（PR#1 / b4225cd 后） | 核心恢复语义与发布专项已跨平台实证；C3 中断恢复与 32 JVM 压力仍 Linux-only |
| [fabric-real-build-online.md](fabric-real-build-online.md) | 托管 CI 证据摘要 | FR-27 真实 Fabric 联网构建首次验收 | 单次联网构建成功；非正式支持声明 |
| [windows-macos-skip-inventory.md](windows-macos-skip-inventory.md) | 跳过清单透明化 | engine 跨平台矩阵在 Windows/macOS 的 `assumeTrue` 跳过项 | 平台门卫清单已登记 |
| [linux-server-smoke-template.md](linux-server-smoke-template.md) | 实机留档模板 | FR-34 Linux 服务端真实 G7 实机验收 | 模板，供授权实跑后填充 |
| [full-reverify-local.md](full-reverify-local.md) | 本地全量复跑背书 | 全仓 check/validatePlugins（master + FR-24 改动，commit 8a875fd） | 86 套件 1101 测试 0 失败 0 错误；JUnit XML 可复核计数 |

## 待办（联网）

- 原始托管 CI 日志（PR#1 跨平台矩阵 run、fabric-real-build run）的导出与归档需联网操作，属联网待办；本地当前只归档索引、摘要与可复跑命令。
- 上述各条目若后续有新的实际运行补验，应同步更新对应摘要与"已实证 vs 仍待补"边界。
