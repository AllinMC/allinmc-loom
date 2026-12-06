# 跨平台 artifact-filesystem 矩阵证据摘要

> 归档对象：FR-24/FR-25 构件发布与调用清单恢复协议的跨平台文件系统验收。
> 主规格：[artifact-publication](../specs/artifact-publication.md)、[invocation-recovery](../specs/invocation-recovery.md)、[artifact-engine](../specs/artifact-engine.md)。

## 1. 证据来源

修复提交 `b4225cd`（修正构件发布符号链接检查边界并完善跨平台 CI，对应 PR#1）将 `artifact-filesystem` 矩阵接入持续集成。该矩阵在 GitHub 托管真实运行器上实跑，覆盖三类文件系统：

| 矩阵平台 | 托管运行器 | 实际文件系统 |
|---|---|---|
| `ubuntu-latest` | GitHub 托管 Ubuntu | Linux（ext4 等） |
| `windows-latest` | GitHub 托管 Windows | NTFS |
| `macos-latest` | GitHub 托管 macOS | APFS |

`strategy.fail-fast: false` 保证任一平台失败不隐藏其他平台的实际结果；Windows 步骤通过 Git Bash 执行 `./gradlew`。工作流配置见 [`.github/workflows/ci.yml`](../../.github/workflows/ci.yml) 的 `artifact-filesystem` job。

## 2. 实跑记录

PR#1（提交 `b4225cd`）的合并前检查与 master 推送 `b4225cd` 的集成运行中，`artifact-filesystem` 矩阵已在三类托管运行器上实际运行并通过；提交 `b4225cd` 的提交信息亦自述"CI 跨平台矩阵 ubuntu/macos/windows 与 verify 全绿""跨平台矩阵接入系统符号链接存储根清单测试，补上三平台证据链缺口"。这些 run 的矩阵页面与原始日志可通过 GitHub 联网复核；本次本地归档只记录索引与结论，原始日志导出属[联网待办](README.md#待办联网)。

## 3. 已跨平台实证的范围（三平台均实跑）

下列用例在 ubuntu/windows/macos 三个平台均纳入 `--tests` 实跑。对无平台门卫的用例，三平台均实际执行通过；含平台门卫的用例见[跳过清单](windows-macos-skip-inventory.md)的逐平台登记。

**清单 codec 与 Schema**（`ArtifactManifestCodecTest`、`ArtifactManifestSchemaTest` 整类）：

- 规范 JSON 编解码、字段顺序、防御性复制、重复键/未知字段/尾随值/非法 Unicode 拒绝；
- 状态机允许迁移与 `COMMITTED` 不可回退。

**对象发布**（`ArtifactPublisherTest` 整类）：

- 双 miss 唯一暂存、共享 create-if-absent 竞争、预置冲突与摘要/长度/格式校验；
- 私有副本降级、owner marker、路径越界与符号链接拒绝、显式 SHARED 硬链接断言；
- 穿过系统符号链接祖先的存储根发布（含 symlink 平台门卫，逐平台跳过情况见跳过清单）。

**清单发布与恢复核心语义**（`ArtifactManifestPublisherTest` 按方法显式纳入）：

- `pendingUsesUniqueSiblingAndFinalizePublishesCommittedManifest`（finalize 提交与临时文件清理）
- `finalizeDoesNotCreateMissingContext`（finalize 不自动创建现场）
- `matchingFinalManifestIsIdempotentWithoutReplacement`（同内容幂等不覆盖）
- `finalManifestConflictsAndWrongTypesFailClosed`（冲突/类型异常闭锁）
- `malformedPendingOwnerAndIdentityMismatchFailClosed`（owner/身份不匹配闭锁）
- `invalidArtifactFactsFailClosedDuringFinalize`（构件路径/摘要/长度/JAR 损坏闭锁）
- `classifyReturnsFourRecoveryStatusesWithoutSideEffects`（只读四分类无副作用）
- `classifyReturnsUnknownWhenDirectoryNotReadable`（POSIX 权限 UNKNOWN；**POSIX 门卫**，Windows 跳过）
- `abandonCleansOnlyExplicitCurrentInvocationPaths`（abandon 只清理当前调用绑定路径）
- `abandonRejectsArbitraryOutputsFiles`（abandon 拒绝越界 outputs）
- `cleanupFailureIsObservableWithoutFalseSuccess`（清理失败可观察不伪装成功）
- `invalidRecoveryActionExitsNonZeroWithBoundedErrorEvidence`（无效动作非零退出、错误证据不泄露绝对路径）
- `writePendingAndFinalizeThroughSystemSymlinkedStorageRoot`（穿系统符号链接根写入并提交；**symlink 门卫**）
- `twoJvmCompetitionPublishesAtMostOnceAndAllowsOnlyMatchingIdempotency`（双 JVM 竞争最多一次发布、一致方幂等）

## 4. 仍 Linux-only 的范围（仅 Ubuntu 实跑）

下列用例在源码或 CI 中由 `os.name` 平台门卫或矩阵 `if: matrix.os == 'ubuntu-latest'` 限定，**只在 Linux 实跑**，未在 Windows NTFS / macOS APFS 验证，不得外推：

- `interruptedLinuxProcessBeforeFlushLeavesStableRecoveryClassification`（C3 半写中断恢复分类）
- `interruptedLinuxProcessLeavesObservableRecoveryResidue`（C3 started 后中断残留分类）
- `linuxStressSameInputUsesIndependentJvmProcesses`（同输入 32 个独立 JVM 压力）
- `linuxStressAlternatingInputsRemainSeparated`（不同输入 32 个独立 JVM 压力）

CI 中上述四方法仅在 `ubuntu-latest` 步骤单独运行（见 `ci.yml`「运行 Linux 32 JVM 压力验收」步骤）。Windows/macOS 的中断恢复语义与并发压力仍属待补验项。

## 5. 边界声明

- 本摘要只证明**矩阵内显式实跑用例**在三平台（或仅 Linux）的实际通过，不代表完整 engine 回归在 Windows/macOS 的运行；静态检查（Checkstyle/Spotless）随矩阵同跑通过。
- 32 JVM 压力与 C3 中断恢复在 Windows/macOS 上未实跑，不得以 Linux 结果或"配置存在"计为跨平台通过。
- 真实权限/磁盘空间故障注入、断电耐久性不在本矩阵范围，仍未验证。
- 跳过项不构成通过证据；逐平台跳过登记见[跳过清单](windows-macos-skip-inventory.md)。
