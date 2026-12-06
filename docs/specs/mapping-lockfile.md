
# 功能规格：FR-16 离线映射锁文件与 `loomUpdateLock`
> 主需求：[FR-16](../PRD.md#4-功能需求fr)

## 1. 背景与目标

让项目维护者显式选择一次映射，并让后续构建验证**同一份实际映射内容及其来源**。新增高优先级候选不能让普通校验漂移；验证失败也不能触碰旧锁。锁是用户可纳入版本控制的配置，不是构件缓存，也不是构建互斥锁。

依据：[ADR-005 的自动映射原则](../adr/decision-register.md#adr-005-automatic-mapping)、[FR-15 的来源与摘要验证](mapping-resolver.md#35-来源与校验和验证)及[锁定模式](mapping-resolver.md#锁定模式)、[ADR-017 的显式发布决策](../adr/decision-register.md#adr-017-显式发布项目级映射锁文件)。同时遵守 [ADR-008 的构件隔离](../adr/decision-register.md#adr-008-lock-free-artifact-correctness)与 [ADR-009 的数据库真源](../adr/decision-register.md#adr-009-version-database-as-source-of-truth)。FR-16 实施前只有目标记录 Schema、版本数据库加载器和内存 fixture 解析器；没有锁 Schema、持久化候选输入或已注册的 `loomUpdateLock`。

依赖：已验收的 [FR-14](mapping-provider-spi.md)、[FR-15](mapping-resolver.md)。范围：Phase 4，不进入 Planner、Worker、真实映射源或网络。

## 2. 需求（要什么）

每个应用插件的项目只管理 **自己的** `gradle/allinmc-loom.lock`，不搜索父项目，不提供任意锁输出路径。只新增一个对外任务 `loomUpdateLock`；复用 `loomValidate` 作为当前只读入口。

| 操作与输入 | 结果 |
|---|---|
| `help`、列举任务、Gradle 配置阶段 | 只注册与接线，不读取目录内容，不解析、生成或修复锁。 |
| `loomValidate`，未声明 fixture 且无锁 | 保持旧 DSL 校验行为；不要求版本数据库文件、不生成锁。 |
| `loomValidate`，已声明 fixture 但无锁 | `AICL-LOCK-MISSING`，提示显式运行 `loomUpdateLock`；不能先用 AUTO 通过。 |
| `loomValidate`，有锁 | 必须有本地 fixture 和数据库输入；严格校验锁、目标及选中映射。通过或失败都不改变锁字节、修改时间。缺 fixture 时报告输入错误，不跳过。 |
| 显式 `loomUpdateLock`，无锁或已有可读 v1 锁 | 以当前 DSL、已校验数据库及实际 fixture 字节，用 FR-15 **AUTO** 重新选择全部请求目标。一个目标失败则整份不写。同字节不替换；合法旧锁与新输入有漂移时允许这条命令更新它。 |
| 旧锁损坏、摘要错误、版本未知或目标路径不安全 | 读与更新都失败并保留原文件；不自动迁移、降级或覆盖用户可能需恢复的配置。 |

普通任务不 `dependsOn`/`finalizedBy` 更新任务，也不通过更新任务的输出 Provider 隐式拉起它。若用户在同一次调用明确要求二者，项目内保证先更新再验证（仅排序约束）。目前无映射消费者的 `loomResolveSources`、数据库任务不增加读写锁的副作用。

## 3. 设计（怎么做）

### 3. 输入与目标绑定

- 新增一个显式托管输入 `loom.mappings.fixtureCatalog`（`RegularFileProperty`，无默认值）。它是小型离线测试目录表，不是可扩展的生产源系统。版本数据库沿用 `loom.database.snapshot`、`digest`、`schema` 和 `VersionDatabaseLoader` 的两层校验。只支持本批次的 `auto` 策略；已启用锁流程时不接受未定义的映射选项，报具体字段，不静默忽略；未启用时保持旧 DSL 行为。
- 目录表为一个 UTF-8 JSON 文件，避免将路径或 URI 当成可打开的内容地址。根字段 `schemaVersion: 1, targets`；每项目标为 `{recordId, sourceNamespace, targetNamespace, allowedProviderIds, requiredCapabilities, candidates}`。候选含 FR-14 的 `selection, sourceUri, provenance, capabilities, transformationPath, declaredPriority`，再加 `contentBase64` 作为 fixture 的实际字节。仅接受本地格式、拒绝未知字段和重复键；字节不是摘要字符串，按候选需要解码，不解引用 `sourceUri`，不将原始字节写入锁。缺少、非法或被改动的选中字节不能被当作通过。
- 请求目标来自 `LoomSnapshot.targets()`，不是 `loaders[0]`。按数据库 `recordId` 将目录表绑定到 `(minecraftVersion, loader)`；每个请求目标必须恰好对应一条记录且有一个候选集合。目标为空、记录缺失/重复/冲突或状态为 `unsupported` 均失败。可使用显式选择的 `unverified` fixture 演练锁契约，但不得提升其状态。未请求目标不参与本次锁，也不得改变选中结果。
- 实例：现有数据库 fixture 的记录 `test-unverified-fabric` 绑定 `test-minecraft/fabric`，`loaderVersion` 和 `backend` 都是 `null`，`toolchainProfile` 是 `test-fixture`。v1 原样保存，不生成看似真实的版本号。
- Kotlin DSL 声明示例：`loom { mappings { fixtureCatalog.set(layout.projectDirectory.file("fixtures/mapping-catalog.json")) } }`。候选目录表只用于离线 fixture；v1 的大小上限为 4 MiB（解码前 UTF-8 文件大小），超限在解码前给出 `AICL-LOCK-INPUT`。

### 4. 锁文件 v1 与只读重放

新增独立的、随引擎提供的本地 Schema（仓库源文件 `engine/src/main/resources/mapping-lock.schema.json`）；不能复用单条目标的 `target.schema.json` 验锁，也不要求消费项目下载 Schema。独立校验 fixture 锁 v1 须遵守[随包 Schema 注册契约](../API.md#随包-schema-的离线路径断言)；正式 v2 锁不在此变更范围。下表同时给出字段顺序：

| 层 | 必填字段（按写出顺序） |
|---|---|
| 根 | `schemaVersion`（整数 1）、`database`、`targets`、`lockSha256` |
| `database` | `schema`、`snapshotId`、`contentSha256`，取自已验证的 `VersionDatabaseSnapshot`；最后一项是 records 内容摘要，不是数据库 JSON 文件的 sidecar 摘要。 |
| `targets[]` | `recordId`、`minecraftVersion`、`loader`、`loaderVersion`、`backend`、`toolchainProfile`、`status`、`mapping`。仅 `loaderVersion` 和 `backend` 在元数据缺失时为显式 JSON `null`。不虚构独立 backend/toolchain 版本。 |
| `mapping` | `providerId`、`mappingVersion`、`sourceNamespace`、`targetNamespace`、`contentSha256`、`sourceUri`、`provenance`、`capabilities`、`transformationPath`。使用 FR-15 选中候选的稳定身份字段；不包含 priority、决策模式或未选候选列表。 |
| `provenance` / `transformationPath[]` | 来源按 `sourceName, sourceUri, upstreamRevision, contentSha256, parserVersion, schemaVersion, evidence`；步骤按 `stepId, fromNamespace, toNamespace, toolId, toolVersion`。前者是 fixture 来源证明，不是签名。 |

**规范字节：** 字段按上表、UTF-8 紧凑 JSON、无 BOM、文件末尾一个 LF；目标按 `(minecraftVersion, loader, recordId)` 的 Java 字符串自然序排列，重复目标拒绝。`capabilities` 和 `evidence` 稳定排序并保留重复；转换链不排序。SHA-256 写为 64 位小写十六进制。`lockSha256` 只覆盖去掉该字段后的规范根对象字节，**不含**末尾 LF；它能发现意外损坏，不是对来源的独立信任证明。锁不记录绝对路径、采集/运行时间、工作区 ID 或 `contentBase64`。读取允许无语义的空白/对象键顺序差异，但必须拒绝截断、尾随第二个 JSON 值、任意层的未知/重复/缺失字段、类型错误、重复目标及自摘要不符。只读校验不顺手格式化。

写入时只投影选中项。来源地址必须沿用 FR-15 的逻辑 `fixture://<provider>/<name>`；用于持久化的其他标识/证明字段若含本机路径或工作区标识，则拒绝该输入并指出字段，不能把任意自由文本直接复制进锁。

**重放顺序：** 先校验锁本身，再用已验证数据库核对快照身份、请求目标集合及各条记录的锁定字段。将 `mapping` 的五字段构成 `MappingRequest.lockedSelection` 交给原 `MappingResolver`，失败不回退；成功后再比较实际选中来源证明、能力和有序转换链。仅内容 SHA 相同而上游修订、来源或转换工具不同也应失败。**不**比较 AUTO 更新时与 LOCKED 重放时的 `MappingResolutionDecisionSerializer.canonicalSha256`：它含模式、评分、候选评估，不是选中内容身份。目录表新增高优先级的不同候选不应导致旧锁失效；只有显式更新才能改选。

### 5. 文件发布、诊断与 Gradle 接线

- 更新前记录旧锁的原始字节摘要（或“不存在”），在内存/本调用工作区完成所有目标的解析与序列化，并用同一 reader 验证拟发布字节。先临时写入同文件系统、同目录的唯一文件，再原子替换；不直接截断目标、不先删除旧锁，不支持安全原子替换则失败。仅清理本次的临时文件。拒绝输出文件和项目内 `gradle` 祖先中的符号链接、非普通文件以及越出所属项目的目标；拒绝固定锁路径与声明的输入文件重合。
- 对**同一项目、同一锁文件**的协作写入，在最终发布的极短区间用进程间文件级发布保护（项目本地 `.gradle/allinmc-loom/lock-publish.guard` 的 `FileChannel.tryLock`）。保护文件及其项目内目录同样检查链接/路径边界，且不按调用删除重建。拿不到则 `AICL-LOCK-CONFLICT`，不等待整个构建。拿到后重新比较：当前已等于期望字节则成功且不写；当前不同于操作起点且不是期望字节则报冲突；否则原子发布。不同项目、普通读取、候选解析、构件不共用此保护。不是全局构建/JAR 锁，不使用 BuildService 实现互斥。文件系统不支持此机制或原子移动则明确失败；不承诺抵御并发绕过协议的外部编辑器或断电持久性。
- `gradle-plugin` 仅对所属项目使用 `tasks.register`、托管属性和 Provider。使用固定本地路径的**独立**只读输入接线，采用有/无文件都能进入 TaskAction 的文件集合，避免旧 DSL 工程因 Gradle 的必填文件预校验而失败。锁、目录表、数据库及摘要/Schema 的有效输入必须受 Gradle 跟踪；不在配置期调用 `exists()` 决定模式，不在执行期取 `Project`。
- `loomUpdateLock` 是显式改变用户配置的不可缓存操作；采用公开的 untracked 任务契约，每次显式调用都要运行验证，不能只靠 `@DisableCachingByDefault`。用托管路径明确声明持久写入位置与本地输入，不把用户锁作为可被 build cache 恢复或 `clean` 删除的普通构建产物；临时输出与锁文件分开。禁用 up-to-date/build-cache 跳过**不等于**禁用 Configuration Cache。
- 锁编解码/发布错误提供稳定 `code + fieldPath`：`AICL-LOCK-MISSING`、`INPUT`、`VERSION`、`FORMAT`、`DIGEST`、`TARGET`、`DRIFT`、`UNSAFE-PATH`、`CONFLICT`、`PUBLISH`（后九项同样以 `AICL-LOCK-` 为前缀）。数据库或 FR-15 本身失败时保留其原错误码与字段，补充目标记录 ID，不把所有失败改报为“锁损坏”。

## 4. 任务拆分

实施顺序见 §5「实施顺序与验收」小节。

## 5. 验收标准

2026-11-18 本地离线验收通过（Linux 本机）。

**平台边界**：锁文件的原子替换、`FileChannel.tryLock` 发布保护、符号链接/越界拒绝等文件系统语义目前仅在 Linux 本机实证；`MappingLockPublisherTest` 未纳入 `artifact-filesystem` 跨平台 CI 矩阵（该矩阵仅覆盖 `ArtifactPublisherTest`/`ArtifactManifestPublisherTest` 及清单 codec/schema），Windows NTFS、macOS APFS 的映射锁跨平台语义仍属未实测平台，不得以 Linux 结果外推。

### 6. 实施顺序与验收

1. **批准后再动代码。** 先对齐仍滞留 Phase 2/3 的 CONTRIBUTING 与范围规则，只开放 FR-16；为固定用户配置文件的受限发布新增 ADR 并登记，不改已接受 ADR 正文。保持 `gradle-plugin → engine → api-model`，不改 FR-14、FR-15 的公共签名和规范字节。
2. **先红后绿：** 在 `api-model` / `engine` 实现锁值对象、严格 codec、fixture 目录表适配和只读重放。提交到测试资源的 v1 金样校验逐字节往返、换序、跨临时目录、摘要覆盖范围、空值、非法格式/版本/尾随值/重复键。覆盖“新增高优先级仍钉住旧选择”“同 SHA 改单一上游修订或路径失败”“实际内容被改不能通过”。
3. **实现文件发布与 Gradle 边界：** 用 `@TempDir` 覆盖损坏旧锁、第二个目标失败、输入/输出冲突、符号链接、不支持原子移动/发布失败、新旧锁并发读取和两个协作写者冲突。注入失败点时校验旧字节/修改时间未变，初次失败不留锁；通过真实本地文件系统成功发布，不以纯 mock 代替。
4. **TestKit：** Kotlin/Groovy 旧 DSL 不配 fixture 仍能 validate；显式更新首写、重复执行字节和修改时间不变且 outcome 不是 `UP_TO_DATE/FROM_CACHE`；只读操作、`help` 与 `clean` 不写锁；输入漂移失败不动旧锁，显式更新后重放成功。带两个 Loader 的 fixture 证实不丢第二个目标；两个子项目隔离验证只写目标项目。离线、`--configuration-cache` 首跑与复用、`--build-cache`、当前 Gradle 的 `--isolated-projects` 分别留证。
5. **门禁：** 先只跑锁 codec/resolver 和 lock TestKit，用缓存 Gradle 9.9.1 离线重跑 `:api-model:test :engine:test :integration-tests:test check validatePlugins --no-daemon --offline --rerun-tasks`。同步 API、架构、PRD 状态、CHANGELOG 和验收报告；单独列出未实测平台。通过后才提议 Phase 4 收口，不自动建提交、发版或进入 Phase 5。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
