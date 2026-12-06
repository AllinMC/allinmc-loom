# Windows / macOS 跳过清单透明化

> 目的：登记 `artifact-filesystem` 跨平台矩阵中受 `assumeTrue` 平台门卫保护的测试，在各平台上的实际跳过行为。依据：[release-gates](../specs/release-gates.md)「不把跳过、未运行当成功」与各规格「跳过不能替代证据」的纪律。跳过或门卫未触发**不等于**通过，只说明该用例在该平台未产生有效证据。

## 1. 门卫类型

engine 测试使用两类平台门卫，均在运行时探测，结果取决于实际运行环境：

| 门卫 | 判定方式 | 触发后果 |
|---|---|---|
| `supportsSymlinks()` | 运行时实际尝试创建符号链接，成功才返回 `true` | 为 `false` 时跳过该用例（或其符号链接分支） |
| POSIX 权限视图 | `FileStore.supportsFileAttributeView(PosixFileAttributeView.class)`，辅以 `!Files.isReadable(...)` 二次确认 | 不支持或当前用户可绕过权限时跳过 UNKNOWN 权限证据 |
| `os.name` 含 `linux` | 仅 Linux 为 `true` | 非 Linux 平台跳过 |

`supportsSymlinks()` 是**运行时探测**，是否跳过不预先确定：GitHub 托管 Windows runner 上创建符号链接通常需要开发者模式或提升权限，实际结果取决于该次运行环境。因此 Windows 上符号链接用例的跳过情况**只能在实跑后按 JUnit XML 的 `<skipped>` 记录确认**，不能预先断言。这正是本清单要消除的"跳过不透明"——复核者须查阅对应 run 的 JUnit XML，而非假设跳过与否。

## 2. 逐用例跳过行为登记

### 2.1 必然跳过 / 必然不执行（平台语义确定）

| 用例 | Windows (NTFS) | macOS (APFS) | 说明 |
|---|---|---|---|
| `ArtifactManifestPublisherTest.classifyReturnsUnknownWhenDirectoryNotReadable` | **必然跳过** | 通常执行* | NTFS 不支持 `PosixFileAttributeView`，POSIX 视图门卫在 Windows 必然为 `false`。macOS APFS 支持 POSIX 视图，通常进入断言；但第二层 `!Files.isReadable` 门卫仍取决于运行用户是否可绕过权限。 |
| `ArtifactManifestPublisherTest.interruptedLinuxProcessBeforeFlushLeavesStableRecoveryClassification` | 未运行 | 未运行 | Linux-only（`os.name` 门卫），CI 中仅在 ubuntu 步骤运行，Windows/macOS 未纳入该步骤，故非"跳过"而是"未运行"。 |
| `ArtifactManifestPublisherTest.interruptedLinuxProcessLeavesObservableRecoveryResidue` | 未运行 | 未运行 | 同上，Linux-only。 |
| `ArtifactManifestPublisherTest.linuxStressSameInputUsesIndependentJvmProcesses` | 未运行 | 未运行 | 同上，Linux-only 压力。 |
| `ArtifactManifestPublisherTest.linuxStressAlternatingInputsRemainSeparated` | 未运行 | 未运行 | 同上，Linux-only 压力。 |

\* macOS 上是否实际断言取决于运行用户对目录权限的绕过能力；若以可绕过权限的用户运行，二次门卫 `assumeTrue(!Files.isReadable(...))` 也会跳过。需按该次 run 的 JUnit XML 确认。

### 2.2 取决于运行时探测（须查 JUnit XML 确认）

下列符号链接相关用例以 `supportsSymlinks()` 为门卫。Windows 上是否跳过**不预先确定**，必须查阅对应 run 的 JUnit XML `<skipped>` 计数确认；macOS（APFS）通常支持符号链接，预期执行：

`ArtifactPublisherTest`（整类纳入矩阵）：

- `symlinkedPublicationPathsAreRejectedWithoutFollowing`
- `storageRootThroughSystemSymlinkPublishes`
- `storageRootThroughSystemSymlinkAcceptsStagedInputWithinWork`
- `storageRootThatIsItselfSymlinkIsStillRejected`
- `stagedDirectoryAndSymlinkAreRejected`

`ArtifactManifestPublisherTest`（按方法纳入矩阵）：

- `writePendingAndFinalizeThroughSystemSymlinkedStorageRoot`

另：`finalManifestConflictsAndWrongTypesFailClosed` 在第 186 行对符号链接分支使用 `assumeTrue(supportsSymlinks())`——其非符号链接断言（冲突、目录、损坏）不受门卫影响、各平台均执行，仅符号链接子分支在 `supportsSymlinks()` 为 `false` 时跳过。

### 2.3 无平台门卫（三平台均实际执行）

矩阵内其余纳入用例无平台门卫，三平台均实际执行并通过，包括：双 miss 竞争、预置冲突、finalize 幂等/闭锁、owner/身份/构件损坏闭锁、只读四分类、abandon 隔离、清理失败可观察、无效动作非零退出、双 JVM 竞争。完整清单见[跨平台矩阵证据摘要](cross-platform-artifact-filesystem.md#3-已跨平台实证的范围三平台均实跑)。

## 3. 复核指引

- 托管 CI 的每次 run 会产出 engine 测试的 JUnit XML；复核某平台某用例是否跳过时，查阅对应 run 构件中 `ArtifactPublisherTest`/`ArtifactManifestPublisherTest` 的 XML，统计 `<testcase>` 内 `<skipped>` 元素。
- **跳过不计入通过**：上述符号链接/POSIX 用例若在某平台被跳过，该平台即缺少对应语义的实证，不得以其他平台的结果补齐。
- 当前跨平台矩阵对**核心恢复语义与发布协议**已在三平台取得实证（见证据摘要）；符号链接边界与 POSIX UNKNOWN 权限证据的平台覆盖存在上述缺口，属如实登记的待补项，不外推。
