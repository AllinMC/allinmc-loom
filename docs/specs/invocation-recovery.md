
# FR-25：调用清单与故障恢复

> 主需求：[FR-25](../PRD.md#4-功能需求fr)

## 1. 背景与目标

FR-24 已建立调用级工作区、受控 JAR 验证、内容寻址共享对象和私有副本发布，但成功结果尚未形成每调用、每目标的不可变清单，也没有中断/重启后的可观察恢复语义。FR-25 为这些结果增加一个不依赖 Gradle 的内部协议：

- 每个调用/目标有一份可迁移、不可变、机器可读的最终清单；
- 清单只在完整内容经过验证后以不覆盖的原子/创建新语义发布；
- 中断后默认只读分类，不自动接管、续跑、清理或 GC；
- 显式 `finalize` 可以在重新验证所有归属和产物后完成清单；
- 显式 `abandon` 只能清理当前调用明确绑定的临时路径，不能影响其他调用或已发布对象。

FR-25 不接正式 `loomBuild`、Gradle DSL/任务、远程缓存、公共报告、签名、租约服务、后台线程、追加式事件日志或断电耐久性承诺。

P1 / Phase 7 · 上位规格：[FR-09 构件引擎](artifact-engine.md) · 前置：[FR-24](artifact-publication.md)。

## 2. 需求（要什么）

### 2.1 范围内

- `engine` 内部不可变 invocation/target manifest 模型和规范 JSON 编码/解码；
- manifest 临时文件、最终文件和不覆盖发布；
- 目标状态和恢复分类；
- `finalize`、`abandon` 和只读恢复扫描；
- Linux 独立进程中断、重启、清理隔离和残留证据测试；
- 稳定错误码、字段路径、退出码/诊断投影和文档契约。

### 2.2 明确不做

- 不新增公共 Gradle DSL、任务、BuildService 或正式 `loomBuild` 接线；
- 不自动接管可能仍在运行的调用，不根据 PID、时间或进程存活猜测所有权；
- 不自动删除未完成调用，不实现按年龄/状态扫描的 GC；
- 不使用全局构建/JAR/清单锁、single-flight、租约服务或外部协调服务；
- 不采用追加式事件日志、日志压缩、跨调用索引或远程 manifest；
- 不将绝对路径、PID、机器名、时间戳、随机 UUID 写入可复用身份或作为清单判等依据；
- 不把 Linux 本机两组 32 JVM 的结果外推到 Windows NTFS、macOS APFS、更高并发或持续负载。

## 3. 设计（怎么做）

### 3. 清单模型

#### 3.1 目录布局

沿用 FR-24 显式存储根和调用目录：

```text
invocations/<invocation-id>/targets/<target-token>/work/
invocations/<invocation-id>/targets/<target-token>/outputs/
manifests/<invocation-id>/<target-token>.json
objects/sha256/<prefix>/<artifact-digest>.jar
```

- 临时清单仍位于 `manifests/<invocation-id>/`，文件名依次拼接前导点、`<target-token>`、点、`<attempt>`、点、`json`、点和 `tmp`；这是原有点分隔命名规则的文字描述，不迁移目录或文件名布局。
- 清单最终路径和清单临时路径均由已校验的调用 ID、目标 token 和固定目录名派生；不接受自由路径。
- 一个调用/目标最终只允许一份成功清单；临时清单必须是当前调用/当前尝试的明确绑定路径。
- 临时文件与最终清单位于同一父目录，以便使用平台验证过的不覆盖发布语义。若平台不能提供要求的原语，操作失败，不降级为覆盖式移动。

#### 3.2 规范 JSON 字段

v1 清单的独立形状校验须遵守[随包 Schema 注册契约](../API.md#随包-schema-的离线路径断言)，不替代现有 Java reader 或恢复阶段的所有权与构件复验。清单顶层固定字段如下，未知字段、重复字段、缺失必需字段和额外顶层值均拒绝：

```json
{
  "schema": 1,
  "invocationId": "invocation-token",
  "target": "target-token",
  "status": "COMMITTED",
  "artifact": {
    "storageKind": "SHARED",
    "relativePath": "objects/sha256/ab/abcdef...jar",
    "sha256": "abcdef...",
    "size": 123456
  },
  "inputs": {
    "inputKey": "optional-canonical-input-key-sha256",
    "planSha256": "optional-plan-sha256",
    "targetIdentity": "stable-target-identity"
  },
  "diagnostic": null
}
```

字段约束：

- `schema` 固定为整数 `1`；
- `invocationId` 和 `target` 必须与请求和 owner marker 完全匹配，使用 FR-24 的单级安全 token 和长度上限；
- `status` 只能为 `PREPARED`、`VERIFIED`、`COMMITTED` 或 `FAILED`；最终公开清单只允许 `COMMITTED` 或受协议定义的完整 `FAILED`；临时清单可处于前两者或失败终态；
- `artifact` 在 `VERIFIED`、`COMMITTED` 中必需，在 `PREPARED` 可为空，在 `FAILED` 只允许与已验证但未提交的现场一致；
- `storageKind` 只能为 `SHARED` 或 `PRIVATE`；`relativePath` 必须是存储根内、非绝对、无 `..`、不含反斜杠歧义的相对路径；
- `sha256` 必须是 64 位小写 SHA-256；`size` 必须为正整数，并与重新读取的对象长度一致；
- `inputs` 只保存稳定、有限的输入身份摘要或逻辑目标身份，不保存机器路径、时间、PID、用户名、主机名、随机值或秘密；可选字段缺失和 `null` 的含义固定，不能由调用方自由扩展；
- `diagnostic` 只能包含稳定错误码、逻辑字段路径和不含机器路径的中文解释，不得写入原始异常消息或绝对路径。

#### 3.3 规范编码

- UTF-8、无 BOM、无缩进、无尾随换行；对象键按固定顺序或 Java 字符串自然序编码，数组顺序具有明确语义；
- 相同语义输入必须得到相同字节；返回字节和集合必须防御性复制；
- 清单正文摘要如实现需要，必须由不含临时路径、时间和调用运行时噪声的规范正文计算；它不是 artifact digest、input key 或签名；
- 解码先拒绝重复键、尾随 JSON 值、非法 Unicode、未知字段和不安全路径，再进行状态/归属/产物校验。

### 4. 状态机与提交语义

#### 4.1 目标状态

```text
PREPARED -> VERIFIED -> COMMITTED
PREPARED -> FAILED
VERIFIED -> FAILED
```

- `PREPARED`：调用身份和目标绑定已验证，产物可能仍在 work/outputs 中，尚未完成内容复验；
- `VERIFIED`：artifact 已由 FR-24 复验，清单记录了完整长度、摘要、存储范围和相对引用，但最终清单尚未发布；
- `COMMITTED`：最终清单已以不覆盖语义发布并再次复验；它是唯一可供后续消费者引用的成功状态；
- `FAILED`：本次尝试不可成功完成，必须保留稳定诊断和必要残留信息，不得伪装为 `COMMITTED`。

状态不可回退，不允许 `COMMITTED` 被替换为其他状态。已有最终清单：

- 内容一致时，重复 `finalize` 返回幂等成功；
- 内容不一致、损坏、类型异常或无法确认合法竞争时，失败闭锁并保留现场；
- 不得使用 mtime、文件名或“文件存在”代替内容复验。

#### 4.2 两阶段原子清单发布

1. 调用方在当前调用目录创建唯一临时清单；
2. 写入 `PREPARED` 或 `VERIFIED`，关闭写入句柄；
3. 重新校验 owner marker、调用/目标身份、artifact 路径、普通文件类型、长度、SHA-256 和受控 JAR 格式；
4. 通过不覆盖的 create-if-absent/平台验证原子发布原语尝试生成最终清单；禁止 `REPLACE_EXISTING`，不得先判断不存在再覆盖式移动；
5. 终点竞争已存在时读取并完整复验：相同清单可作为幂等成功，不同清单或损坏清单返回冲突/损坏错误；
6. 只有最终清单存在且复验成功后才返回 `COMMITTED`；临时清单删除失败不得改写成功结果，应暴露清理不确定状态。

清单发布不修改共享对象字节、不删除其他调用文件、不依赖全局锁。清单与对象发布顺序必须可恢复：对象已发布而清单未发布时，恢复只能分类为未完成/可 finalize，不能把对象删除当作回滚。

### 5. 恢复与显式操作

#### 5.1 只读恢复扫描

恢复扫描必须由调用方显式指定调用 ID/目标 token 或已绑定 manifest 路径，不得对整个存储根做无界目录扫描。扫描只读，不创建、删除、接管或修改文件，返回以下分类：

- `COMMITTED`：最终清单存在且完整，owner marker、对象路径、类型、长度、SHA-256 和格式均匹配；
- `INCOMPLETE`：无最终清单或只有合法临时清单/已验证对象，现场可能通过显式 `finalize` 完成；
- `CORRUPT`：清单、owner marker 或产物存在但格式、摘要、长度、路径或状态不一致；
- `UNKNOWN`：由于权限、未知 I/O、路径竞态或无法确认文件系统语义，不能安全分类。

扫描不得根据 PID、mtime、目录年龄或进程存活状态推断“已死亡”。正在运行的原调用和可能仍被其他进程使用的调用一律不自动接管。

#### 5.2 `finalize`

`finalize` 是显式、幂等、受边界约束的恢复操作：

1. 校验请求 token、owner marker 和目标绑定；
2. 读取并严格解码临时清单，拒绝未知字段、非法状态、路径越界和调用/目标不匹配；
3. 复验 artifact 的普通文件类型、长度、SHA-256、JAR 格式和 `storageKind`/路径边界；
4. 将状态投影为 `VERIFIED` 后，以不覆盖语义发布最终清单；
5. 复验最终清单，再尽力删除当前尝试的临时清单；
6. 返回 `COMMITTED` 或稳定错误；不接管其他 invocation、不覆盖既有清单、不删除共享对象。

若最终清单已存在，`finalize` 只能对其完整复验并按一致性返回幂等结果；不能用临时清单覆盖已有清单。

#### 5.3 `abandon`

`abandon` 是显式、受限的当前调用清理操作：

- 仅接受由本次恢复请求携带且经路径边界验证的临时清单、work 暂存和未提交私有临时副本；不按目录遍历扩大删除范围；
- 必须先确认最终清单不存在或已是 `COMMITTED`；已提交调用不得被 abandon 删除；
- 保留共享对象、已发布私有最终副本、其他调用目录和 owner marker；FR-25 不做对象 GC；
- 删除任一路径失败时返回稳定 `PUBLISH`/`RECOVERY` 诊断和 `cleanupUncertain=true` 等价的可观察结果，不伪装成完全成功；
- 不自动释放或重写 owner marker，不允许借 abandon 接管其他 invocation。

### 6. 错误与退出语义

沿用 FR-24 稳定错误码，并新增清单/恢复专用前缀。C1 当前使用 `FORMAT`、`VERSION`、`PATH`、`SEMANTICS` 四类稳定清单错误码；C2/C3 再补充冲突、损坏和恢复分类错误：

- `AICL-ARTIFACT-MANIFEST-FORMAT`：JSON、Schema、重复键、未知字段或状态格式错误；
- `AICL-ARTIFACT-MANIFEST-VERSION`：清单 Schema 版本不支持；
- `AICL-ARTIFACT-MANIFEST-PATH`：调用/目标 token 或 artifact 相对路径不安全；
- `AICL-ARTIFACT-MANIFEST-SEMANTICS`：状态字段、摘要、长度、存储范围或目标身份语义不一致；
- `AICL-ARTIFACT-MANIFEST-CONFLICT`：最终清单竞争且内容不一致；
- `AICL-ARTIFACT-MANIFEST-CORRUPT`：清单或关联对象已损坏；
- `AICL-ARTIFACT-RECOVERY-OWNER`：owner marker、调用身份或目标身份不匹配；
- `AICL-ARTIFACT-RECOVERY-INCOMPLETE`：现场可分类但尚未完成，不代表可自动接管；
- `AICL-ARTIFACT-RECOVERY-UNKNOWN`：权限、未知 I/O 或文件系统语义无法确认；
- `AICL-ARTIFACT-RECOVERY-CLEANUP`：显式 abandon/finalize 的清理结果不确定。

错误必须包含稳定 `code`、`fieldPath` 和不泄露机器路径的中文消息；原始异常只作为受控 cause，不直接进入清单或跨进程输出。独立进程测试记录退出码、结果文件、残留路径和对象复验结果；进程被 kill 的结果只说明该测试场景的中断现场，不宣称断电耐久性。

## 4. 任务拆分

- [x] C1：定义 engine 清单不可变模型、状态枚举、规范 JSON 编解码和稳定错误码。
- [x] C1 测试：先写纯值/编码红测，保存首次编译或断言失败证据。
- [x] C2：实现临时清单、最终不覆盖发布、恢复只读分类、`finalize` 和 `abandon`。
- [x] C2 测试：补齐竞争、损坏、路径、owner、对象复验和清理隔离用例。
- [x] C3：实现受控独立进程中断/重启测试与 Linux 证据收集。
- [x] C3 Linux 补验：清理失败注入、半写/started 后中断、无效动作非零退出码。
- [x] C3 Linux 压力：同输入和不同输入各 32 个独立 JVM，验证唯一工作区、清单完整性、摘要一致性和无半成品残留。
- [x] 建立 Ubuntu/Windows/macOS 跨平台 CI 验收路径，并自提交 `b4225cd`（PR#1）起在三平台实跑核心恢复语义专项（finalize/幂等/冲突/classify/abandon/清理失败/双 JVM 竞争/穿系统符号链接根）通过；登记摘要见[跨平台矩阵证据摘要](../evidence/cross-platform-artifact-filesystem.md)。
- [ ] 后续补验：Windows/macOS 的 C3 中断恢复与 32 JVM 压力（当前仅 Linux 实证），以及 Windows 上受门卫跳过的符号链接/POSIX UNKNOWN 用例的有效证据（见[跳过清单](../evidence/windows-macos-skip-inventory.md)）；未补齐前不标记 FR-25 跨平台通过。
- [x] 本批文档同步：更新 PRD、ARCHITECTURE、API、DECISIONS、CHANGELOG 和维护门禁；后续 FR-10 不计入本批。

依赖顺序固定为 `C1 -> C2 -> C3`，每项先红测，再实现，再运行最窄测试和 engine 回归。上述两组 Linux 32 JVM 压力为已完成证据（仅 Linux）；跨平台 CI 矩阵（`.github/workflows/ci.yml`）中的核心恢复语义专项已自提交 `b4225cd`（PR#1）起在 ubuntu/windows/macos 实跑通过，但压力方法仅对 Ubuntu 注册运行，Windows/macOS 的中断恢复与并发压力专项仍须实跑留证，不以配置、跳过或 Linux 结果计通过。

## 5. 验收标准

C1/C2 engine 实现与 Linux C3 进程验收已完成，同输入和不同输入各运行了 32 个独立 JVM（仅 Linux）。跨平台 CI 矩阵（`.github/workflows/ci.yml`）自提交 `b4225cd`（PR#1）起已在 ubuntu/windows/macos 实跑核心恢复语义专项并通过，覆盖 finalize/幂等/冲突/classify 四分类/abandon/清理失败/双 JVM 竞争/穿系统符号链接根；但 C3 中断恢复与 32 JVM 压力仍仅 Linux 实证，Windows NTFS、macOS APFS 的对应语义仍待实际运行补验，逐平台跳过缺口见[跳过清单](../evidence/windows-macos-skip-inventory.md)。

### 7.1 C1 清单模型与规范编码

- 相同语义输入产生相同 UTF-8 清单字节；字段/集合防御性复制；编码结果不含绝对路径、PID、机器名、时间或随机 UUID；
- 重复字段、未知字段、尾随值、非法 UTF-8/Unicode、非法状态、错误摘要、非正长度、绝对/`..` 路径和调用/目标不匹配均稳定拒绝；
- `PREPARED`、`VERIFIED`、`COMMITTED`、`FAILED` 的允许字段和状态迁移有独立单测；`COMMITTED` 不可回退或覆盖。

### C1/C2/C3 Linux 验收记录

2026 年 11 月 19 日在 Linux、Java 17、Gradle 9.9.1 下完成当前 engine 验收：`ArtifactManifestCodecTest` 8/8、`ArtifactManifestSchemaTest` 2/2、`ArtifactManifestPublisherTest` 16/16、`ArtifactPublisherTest` 18/18；engine 全量 29 个 JUnit XML 套件、619/619，失败、错误、跳过均为 0。`checkstyleMain`、`checkstyleTest` 和 `spotlessCheck` 通过。

C2 已验证 pending/finalize、同内容幂等、冲突闭锁、只读四分类、显式 abandon、owner/路径/构件复验和双 JVM 竞争；C3 已验证 Linux 半写/started 后清单中断、重启后 classify、清理失败注入、无效动作非零退出、显式 finalize/abandon、双 JVM 竞争及同输入/不同输入各 32 个独立 JVM 压力。过程证据由维护者本地留存，复跑命令见根[维护指南](../../CONTRIBUTING.md#5-测试与质量)。

其后，跨平台 CI 自提交 `b4225cd`（PR#1）起在 ubuntu/windows/macos 实跑上述 C2 核心恢复语义专项并通过（finalize/幂等/冲突/classify/abandon/清理失败/双 JVM 竞争/穿系统符号链接根），索引见[跨平台矩阵证据摘要](../evidence/cross-platform-artifact-filesystem.md)；C3 中断恢复与 32 JVM 压力仍仅 Linux 实证，Windows NTFS、macOS APFS 的中断恢复/并发压力语义仍未验收，符号链接与 POSIX UNKNOWN 用例在 Windows 的跳过缺口见[跳过清单](../evidence/windows-macos-skip-inventory.md)。

### 7.2 C2 提交与恢复协议

- 临时清单不完整或截断时不能成为最终清单；完整清单通过同目录不覆盖发布；已有一致清单可幂等复用，冲突清单不覆盖原字节/mtime；
- `finalize` 复验 owner marker、调用/目标、对象类型、大小、摘要和 JAR 格式；对象损坏、清单损坏、符号链接、未知 I/O 均 fail closed；
- `abandon` 只清理当前调用绑定临时路径，保留共享对象、已提交私有副本、其他调用和最终清单；清理失败可观察且不报告完全成功；
- 恢复扫描只读返回 `COMMITTED/INCOMPLETE/CORRUPT/UNKNOWN`，不自动接管、续跑、删除或 GC；
- 两个进程竞争同一最终清单时最多一个成功发布，竞争方只在完整内容一致时幂等成功。

### 7.3 C3 Linux 先行进程验收

在 Linux 本地文件系统、Java 17 和 Gradle 9.9.1 下，至少覆盖：

1. 写入临时清单期间进程中断；
2. artifact 已验证但最终清单发布前进程中断；
3. 清单已发布后临时别名清理失败/残留分类；
4. 重启只读扫描四类结果；
5. 显式 `finalize` 发布并复验完整清单；
6. 显式 `abandon` 清理当前调用且不影响其他调用/对象；
7. owner marker、清单、对象和路径竞态的错误退出码与残留判定；
8. 至少两个独立进程竞争同一清单终点的无覆盖结果。

Linux 的同输入、不同输入两组各 32 个独立 JVM 压力已通过；核心恢复语义专项已跨平台实跑，但中断恢复与并发压力在 Windows NTFS、macOS APFS 仍作为后续补验，补齐前不得宣称 FR-25 跨平台通过。

## 6. 风险 / 待定

- Java 不同文件系统对原子移动、create-new 和硬链接语义仍需真实运行器验证；不能以 Linux 结果外推 Windows/macOS。
- 只读恢复无法证明原调用已经死亡，因此本协议选择不自动接管；未来若要自动续跑，必须另立规格定义租约/所有权证明。
- `abandon` 删除失败会留下不确定残留；清单必须记录可诊断结果，但不应把清理失败伪装为业务成功。
- 最终清单与对象之间存在“对象已发布、清单未发布”的可恢复窗口；协议通过幂等 finalize 保证不删除对象、不覆盖已提交清单，而不提供断电事务。
- 清单中的 `inputs` 字段必须保持最小且稳定；若未来需要输入键到产物索引，必须另立 FR，不能把索引偷偷加入 FR-25。
