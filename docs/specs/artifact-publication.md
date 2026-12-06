
# FR-24：工作区、校验与不可变对象发布

> 主需求：[FR-24](../PRD.md#4-功能需求fr)

## 1. 背景与目标

FR-23 已锁定纯值输入键，但没有文件系统对象或构件发布能力。FR-24 建立一个本地、内容寻址、不可变对象发布协议：每次调用和目标拥有独立工作区，输出先在调用级暂存并完成格式/长度/SHA-256 校验；在实际文件系统证明安全 create-if-absent 时，多个调用可竞争发布同一内容对象；否则每个调用保留自己的已校验副本。正确性不依赖物理去重、输入键索引或全局锁。

本规格只覆盖对象工作区、内容校验、共享对象发布和私有副本降级；不实现调用清单的最终提交/中断恢复矩阵（FR-25）、正式 `loomBuild`、真实编译/重映射、远程缓存、淘汰/GC 或公共报告。

P1 / Phase 7 · 上位规格：[FR-09 构件引擎](artifact-engine.md) · 前置：[FR-23](cache-key.md)。

## 2. 需求（要什么）

- 调用方必须显式提供已校验的本地存储根；FR-24 不新增公共 Gradle DSL、不选择项目 `build` 根或 Gradle 用户目录作为默认共享根。
- 根内布局固定为：
  - `invocations/<invocation-id>/targets/<target-token>/work/`
  - `invocations/<invocation-id>/targets/<target-token>/outputs/`
  - `objects/sha256/<prefix>/<artifact-digest>.jar`
  - `manifests/<invocation-id>/<target-token>.json`（最终提交由 FR-25 完成）
- `invocation-id` 使用新的单级目录排他认领；目标 token 由完整、已验证的目标身份规范派生。碰撞、路径类型异常、符号链接和所有权 marker 不匹配均 fail closed，不接管、不复用、不清扫已有目录。
- 复用边界只按已知、可信的 `ArtifactDigest` 做内容校验和寻址。FR-24 不建立或持久化“输入键 → 产物”索引；未知摘要允许重复生成，生成后可按实际字节安全去重。
- 共享发布采用“共享优先、私有降级”：只有实际 `FileStore` 和运行时测试证明安全 create-if-absent 后才尝试共享对象；明确不支持共享原语或跨 FileStore 时保留调用级私有副本。权限、空间不足、损坏对象和未知 I/O 不得静默伪装成不支持或正常未命中。
- 不做：全局构建/JAR/输出锁、single-flight、远程存储、默认根配置、对象淘汰、断电事务、真实工具链、真实模组 JAR 或正式发布任务。

## 3. 设计（怎么做）

### 3.1 纯值与路径边界

- 生产协议接收：显式本地根、调用 ID、目标 token、预期 `ArtifactDigest`（可空表示未知摘要）、受控 JAR 结构限制和发布模式。调用 ID/目标 token 先按固定字符集和长度校验；路径只由固定目录名、已校验 token 和摘要派生，不拼接自由文本。
- 根、调用目录和目标目录不得是符号链接；拒绝目录外逃逸、绝对/`..` 路径、普通文件冒充目录、既有 marker 不匹配和跨调用路径。每次清理只接受当前调用/当前尝试的已绑定路径，不能根据目录扫描结果扩大范围。
  - 符号链接防护的边界：本契约防御的是存储根**本体及其内部**（`invocations/`、`objects/`、`targets/`、`manifests/` 等引擎管理子树）被植入符号链接，导致共享对象被重定向到存储根之外或清理误删外部文件。存储根**之上的祖先系统前缀**（如 macOS 上 `/var` 指向 `/private/var`、`/tmp` 为符号链接）属于操作系统固定布局，与解析后的真实路径指向同一物理位置，不属于本威胁模型；协议在入口将祖先前缀解析为真实路径（`toRealPath`），本体及内部的符号链接仍按 `NOFOLLOW_LINKS` 语义 fail closed 拒绝。
- 调用目录的 owner marker 使用同目录、不可变的调用 ID/协议版本投影；创建已存在的合法目录必须 fail closed 或换用新调用 ID。marker 不作为内容键，不包含机器路径或时间。
- FR-24 可以在 engine 提供不依赖 Gradle 的发布协议，在 Gradle adapter 由现有调用级 Provider 显式传入根和 ID；不把 Project、Task、Configuration 或 BuildService 带入 engine。是否接到正式任务留待后续范围确认。

### 3.2 暂存与内容验证

1. 为当前调用/目标在 `work/` 创建唯一暂存文件；同一物理暂存路径不得被两个执行使用。
2. 关闭所有写者，再验证文件是普通文件、大小在协议上限内、ZIP/JAR 中央目录和必需条目可读；不解包、不执行内容，限制条目数、名称长度和读取量。
3. 计算实际长度和小写 SHA-256；有可信预期摘要时必须完全匹配。验证后不得再从任何路径写入这份底层文件。
4. 暂存验证失败只清理当前暂存；不得删除共享对象、其他调用目录或既有成功输出。任何清理失败都保留原错误并记录不确定状态，不将其包装为成功。

### 3.3 共享对象发布

- 共享模式只在目标对象目录和暂存位于同一已核验 `FileStore`，且当前运行器已通过 create-if-absent 竞争探针时启用。候选实现使用已关闭、已验证的暂存普通文件创建最终对象目录项；禁止先判断不存在再 `ATOMIC_MOVE`，禁止共享终点慢写、普通拷贝、`REPLACE_EXISTING` 或构件锁。
- 硬链接只提供目录项，不提供操作系统只读属性；共享对象发布成功后必须复验最终对象的普通文件类型、长度、SHA-256 和格式，并在清单提交前删除当前调用持有的暂存别名，不保留可写别名，也不把共享对象路径作为 Gradle 输出。
- 终点已存在时，不能以 mtime 判断正确性。先做安全路径检查，再读取并复验长度、摘要和格式；匹配则返回共享引用，不改变对象；不匹配、类型异常或无法确认是合法竞争则失败并保留现场。
- `FileAlreadyExistsException` 只能作为待确认的创建竞争信号；若回读不存在、目标损坏或 I/O 类型不明，不能泛化成命中或 fallback。

### 3.4 私有副本降级

- 只有明确证明共享原语不支持、目标与暂存不在同一 FileStore，或本次运行器预先选择私有模式时，才进入私有副本路径。权限、空间不足、损坏对象和未知 I/O 在共享模式中直接失败。
- 私有副本先在当前目标的 `outputs/` 同目录独占暂存，关闭并复验格式、长度和 SHA-256 后，再以不覆盖的 create-new/原子发布语义生成独占最终文件。不能完成私有原子发布或复验，就不产生成功引用。
- 私有副本的最终路径只属于当前调用/目标；成功后只能由后续 FR-25 的当前调用清单引用。FR-24 不删除其他调用副本，也不自动 GC 死调用。
- 共享与私有两种结果都必须返回明确存储范围、相对引用、长度和 `ArtifactDigest`；这只是内部协议值，不是 Phase 11 公共报告。

## 4. 任务拆分

- [x] 定义 engine 内部的对象根、调用认领、目标 token、暂存和发布结果不可变模型。
- [x] 实现路径边界、owner marker、符号链接/类型拒绝和当前调用范围清理。
- [x] 实现受控 JAR 验证、长度/SHA-256 校验、已知摘要复用和不匹配拒绝。
- [x] 实现共享 create-if-absent 探针与发布；明确竞争、损坏对象、未知 I/O 的错误分类。
- [x] 实现“共享不支持时私有副本”协议；禁止 `REPLACE_EXISTING` 和全局锁。
- [x] 新增 engine/独立进程测试：双 miss、对象竞争、预置冲突、工作区 ID 碰撞、路径越界、符号链接和发布后暂存别名清理。
- [x] 在真实 Linux 文件系统先验收 FR-24 单项。
- [x] 后续 [FR-25 C3 Linux](invocation-recovery.md#c1c2c3-linux-验收记录) 补验跨调用清理隔离、清理失败注入，以及同输入／不同输入各 32 个独立 JVM 的对象和清单并发发布；不计入 FR-24 原 18 项专项，不外推至未测平台或真实权限、磁盘空间故障。
- [x] 跨平台 CI（`.github/workflows/ci.yml`）自提交 `b4225cd`（PR#1）起在 ubuntu/windows/macos 实跑 `ArtifactPublisherTest` 整类及清单 codec/schema 专项并通过，覆盖对象发布、竞争、符号链接边界与显式 SHARED 硬链接断言的核心语义。仍待补：C3 中断恢复与两个 32 JVM 压力方法仅在 Linux 执行，未在 NTFS/APFS 实证；符号链接用例在 Windows 受运行时门卫、POSIX UNKNOWN 权限用例在 Windows 必然跳过，逐平台登记见[跳过清单](../evidence/windows-macos-skip-inventory.md)。
- [x] 本批文档同步 FR-24 状态、API/架构边界和未发布变更日志；不把后续 FR-25 实施计入本批。

## 5. 验收标准

- 调用根由测试方显式提供；同 ID 目录碰撞、marker 不匹配、路径类型异常或符号链接均拒绝接管，既有文件字节不变。
- 两个独立进程在同一 FileStore 对同一已验证 JAR 同时 miss：各有唯一暂存；共享能力通过时最多一个共享对象且两边读回完整匹配字节，竞争失败方不覆盖；共享能力明确不可用时各得到自己的完整私有副本。
- 已存在同摘要对象复用且字节/mtime 不被覆盖；错误摘要、格式坏、目录/符号链接目标、权限/空间/未知 I/O 按明确错误分类失败，不静默降级。
- 共享发布成功后当前暂存别名已删除且没有可写别名；对象文件只由内容摘要路径定位，不能被目标显示名或任意文本改写路径。
- 私有副本在最终发布前完成长度、SHA-256 和格式复验；不完整或复验失败时没有成功引用。
- 两组至少 32 个独立进程的同输入压力与不同输入压力通过：唯一工作区、无全局锁、摘要一致、无半成品可见、任一调用清理不影响其他调用。
- 进程中断、跨 FileStore/不支持共享原语和异常清理测试都有明确退出码及残留判定；不把进程 kill 结果扩展为断电耐久性结论。
- 对象发布与清单核心语义在 Linux、Windows NTFS、macOS APFS 分别有跨平台 CI 实跑证据（见[跨平台矩阵证据摘要](../evidence/cross-platform-artifact-filesystem.md)）；但 32 进程压力与 C3 中断恢复仍仅 Linux 实证、真实权限／空间故障注入未覆盖，且符号链接/POSIX 用例在 Windows 存在跳过缺口，故 FR-24 与 Phase 7 仍不得标记跨平台通过，仅登记已实证的核心语义边界。
- FR-23、FR-24 专项和 Phase 0–6 回归通过后，才可进入 FR-25 规格与实现；不注册正式 `loomBuild`，不声明真实工具链或公共报告。

### 本批次 engine 验收记录

2026 年 11 月 19 日在 Linux 本地文件系统、Java 17 和仓库 Gradle Wrapper（Gradle 9.9.1）上执行，命令均使用 `--offline --no-daemon --no-build-cache --rerun-tasks --console=plain`：

- FR-24 专项：`ArtifactPublisherTest` 18/18 通过，包含双 JVM 竞争辅助、标识长度边界和私有终点不覆盖测试；`checkstyleMain`、`checkstyleTest` 和 `spotlessCheck` 通过。
- engine 回归：26 个 JUnit XML 套件、593/593 项通过，失败、错误、跳过均为 0；`checkstyleMain`、`checkstyleTest` 和 `spotlessCheck` 通过。
- 最新加固后的专项与 engine 回归原始日志由维护者本地留存；这些过程证据不属于发布内容。复跑命令见根[维护指南](../../CONTRIBUTING.md#5-测试与质量)。

这是 FR-24 单项的历史基线：当时未运行 32 进程压力、跨调用清理隔离、Windows NTFS、macOS APFS 或真实权限／空间故障注入，也未纳入 FR-25 和正式 Gradle 接线。后续 [C3 Linux 证据](invocation-recovery.md#c1c2c3-linux-验收记录) 不回计此批。

其后，跨平台 CI 自提交 `b4225cd`（PR#1）起已在 ubuntu/windows/macos 实跑 `ArtifactPublisherTest` 整类及清单 codec/schema 专项并通过，对象发布、竞争、路径/符号链接边界与显式 SHARED 硬链接断言的核心语义已在三类文件系统取得实跑证据（含显式硬链接断言，见[跨平台矩阵证据摘要](../evidence/cross-platform-artifact-filesystem.md)）。但 C3 中断恢复、两个 32 JVM 压力方法与真实权限／空间故障注入仍仅 Linux 或未覆盖，符号链接/POSIX 用例在 Windows 的跳过缺口见[跳过清单](../evidence/windows-macos-skip-inventory.md)；上述未覆盖项仍不计为通过。Phase 8 的最终模组发布是独立接线，不改变本 FR 的 engine 范围。

### 权限/空间/未知 I/O 错误分类的模拟注入验收记录

2026 年 12 月 6 日在 Linux 本地文件系统、Java 17 和仓库 Gradle Wrapper（Gradle 9.9.1）上执行，命令使用 `--offline --no-daemon`。本批次为发布期"权限/空间/未知 I/O"错误在 `AICL-ARTIFACT-PUBLISH` 内的细分，配套纯值分类器与模拟故障注入测试：

- 错误分类设计：`ArtifactPublisher` 原本把所有发布期 `IOException`/`SecurityException` 统一包成单一 `PUBLISH_CODE`（`AICL-ARTIFACT-PUBLISH`），无权限/空间/未知区分。本批次在 `ArtifactPublicationException` 新增三个子错误码，由纯值分类器 `ArtifactPublicationFaultClassifier`（package-private，无副作用、平台无关、可独立单测）按 cause 链归一：
  - `AICL-ARTIFACT-PUBLISH-PERMISSION`：cause 链含 `AccessDeniedException` 或 `SecurityException`；
  - `AICL-ARTIFACT-PUBLISH-SPACE`：cause 链含 `FileSystemException` 且其 reason/message 含空间耗尽特征（`no space`/`not enough space`/`disk quota`，大小写不敏感）；权限优先于空间；
  - `AICL-ARTIFACT-PUBLISH-UNKNOWN`：其他 `IOException`/`UncheckedIOException`。
- 故障注入抽象：新增 package-private `ArtifactPublicationFileOps` 接口，仅覆盖发布动作的 I/O 点（共享/私有 `createLink`、`copyFile`、`createTempFile`（探针与私有临时）、`getFileStore`、`deleteIfExists`）。生产默认实现 `SystemFileOps` 对每个方法纯委托 `Files.*`，无任何附加逻辑/状态/锁，未注入时生产路径与改造前逐字节等价；`ArtifactPublisher` 新增 package-private 构造函数供测试注入故障 ops。注入抽象**不覆盖** `JarArtifactVerifier` 校验链（字节读取/长度/ZIP 检查）——校验失败本属 FORMAT/DIGEST 范畴，不属于发布环境故障，故不纳入注入边界。
- 边界保持：`UnsupportedOperationException`（硬链接/文件系统识别不支持）仍归 `AICL-ARTIFACT-SHARED-UNSUPPORTED`，不被细分为 I/O 故障；结构性失败（cause 为 `null`）与非 I/O 失败保留原 `PUBLISH_CODE`，不串味；权限/空间/未知 I/O 分类后仍以 `ArtifactPublicationException` 失败抛出，绝不静默降级为私有副本或伪装成不支持共享。PATH/OWNER/FORMAT/DIGEST/CONFLICT/SHARED_UNSUPPORTED 等非 I/O 分类与错误码完全不变。
- 专项：`ArtifactPublicationFaultInjectionTest` 13/13、`ArtifactPublicationFaultClassifierTest` 10/10，覆盖共享与私有发布两条路径的关键 I/O 点（对象/探针 `createLink`、`copyFile`、`createTempFile`、`getFileStore`）的权限/空间/未知注入，断言错误码、不降级、不留半成品对象，并以 message/fieldPath 验证故障命中预期 I/O 点；含 AUTO（共享优先、私有降级）模式下权限/空间故障直接失败、绝不降级出私有副本的关键用例，`UnsupportedOperationException` 仍归 `SHARED_UNSUPPORTED` 的防串味用例，以及未注入系统 ops 下共享/私有发布字节完整的生产等价佐证。所有注入均为纯软件模拟、平台无关，三平台可跑。
- 回归：`ArtifactPublisherTest` 22/22 零回归；engine 全量 49 个 JUnit XML 套件、891/891 项通过，失败、错误、跳过均为 0；`checkstyleMain`、`checkstyleTest` 和 `spotlessCheck` 通过。

边界与限制：本验收为**模拟故障注入**，验证的是分类逻辑与"不静默降级"行为，不是真实 chmod 权限拒绝或满盘故障；与规格"真实权限/空间故障注入仍不计为通过"的边界一致——真实权限/空间故障注入、Windows NTFS、macOS APFS 仍不计为通过。注入覆盖的 I/O 点以 `ArtifactPublicationFileOps` 接口方法为界：构件校验链、owner marker 与目录创建等归 OWNER/PATH 的路径不在注入范围。原始日志仅本地留存，复跑命令见根[维护指南](../../CONTRIBUTING.md#5-测试与质量)。

## 6. 风险 / 待定

- 私有发布当前使用同目录临时文件经复验后的不覆盖 create-if-absent 硬链接；若未来改用 `Files.move(ATOMIC_MOVE)`，仍不能把已存在目标时的实现行为当作 CAS。共享发布必须由真实 FileStore 探针与平台门禁证明。
- `Files.createLink`/硬链接不赋予只读属性；不可变性是协作进程协议，必须删除当前暂存别名并在清单提交前确认没有可写别名。
- 显式本地根的生命周期、清理权限和是否由未来 Gradle adapter 传入仍需在实现规格中锁定；本 FR 不提供默认共享根。
- 输入键不直接命中产物；若未来需要输入键索引，必须另开规格，定义同键异摘要、损坏/失效和与 Gradle Build Cache 的归属。
