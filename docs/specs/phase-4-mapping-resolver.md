# 功能规格：Phase 4 Mapping Resolver
> 主需求：[FR-15](../PRD.md#fr-15)
> 状态：已通过本地离线验收（2026-11-18，未发版；decision canonical provenance evidence 已过滤机器绝对路径）　·　阶段：Phase 4　·　原验收工作区：master（未创建提交）。

## 1. 背景与目标

FR-14 已提供不依赖 Gradle API 的 Mapping Provider SPI、不可变候选模型、fixture provider 和稳定解析记录序列化。本规格在不改变 FR-14 Provider SPI 语义的前提下，增加纯 engine 层候选解析器：对受控 fixture 候选执行过滤、来源/内容校验、锁定选择或显式评分，并生成可解释、确定性的解析决策记录。

本阶段只接受本地 fixture 内容，不联网、不下载、不启动外部进程、不接入真实 provider；lockfile 和 `loomUpdateLock` 留给 FR-16。

## 2. 需求（要什么）

### 2.1 范围内

- 在 `engine` 中实现纯值输入的 `MappingResolver`，不依赖 Gradle `Project`、`Task`、Provider 或静态可变状态。
- 对候选执行确定性过滤：provider 允许列表、源/目标命名空间、required capabilities、锁定身份和候选结构。
- 在 fixture 内容源提供实际 `byte[]` 时验证映射内容 SHA-256；同时校验候选声明摘要、provenance 摘要和来源 URI 绑定关系。
- 锁定选择优先：provider、版本、源/目标命名空间和 content SHA-256 必须五字段精确匹配；失配不得回退到自动候选。
- 无锁定时使用版本化的显式评分策略 `declared-priority-v1`：只使用候选的 `declaredPriority`，高分优先；最高分并列且候选身份不同则稳定失败。
- 返回包含候选评估、淘汰原因、评分、校验结果和最终选择的不可变决策记录；提供独立 canonical bytes 和摘要方法。
- 保持既有 `MappingResolutionSerializer` 的字节契约不变；FR-15 的决策记录使用新序列化器。

### 2.2 不做（范围外）

- 不修改或扩展 `MappingProvider` 的 `supports/resolve` 公共方法语义；不调用 FR-14 provider 的 `resolve()` 对多个候选做评分。
- 不实现 `gradle/allinmc-loom.lock`、锁文件读取/写入或 `loomUpdateLock`。
- 不访问 `sourceUri` 指向的真实 URI，不联网，不下载，不读取用户工程外部文件；fixture 内容必须由测试/调用方以受控 `byte[]` 注入。
- 不接入 Official、Yarn、Intermediary、MCP、SRG、Tiny 或任何真实 provider。
- 不实现反编译、重映射、字节码转换、编译、Planner、Worker、Loader/Minecraft 后端或真实目标支持声明。
- 不把候选注册顺序、provider 注册顺序、版本字符串新旧、URI 字典序作为隐式决胜规则。

## 3. 设计（怎么做）

### 3.1 模块边界

| 模块 | 变更 | 约束 |
|---|---|---|
| `api-model` | FR-15 的错误码、评分和不可变决策记录模型 | 纯 Java 17；不依赖 Gradle、路径、网络或可变句柄 |
| `engine` | `MappingResolver`、候选验证、fixture 内容源适配、决策序列化和单元测试 | 纯函数式输入；不联网、不启动进程、不修改用户文件 |
| `gradle-plugin` | 不变更 | FR-15 不注册任务、不扩展 DSL |

FR-15 的 resolver 接受候选集合，而不是调用 `MappingProvider.resolve()`。这是为了保留 FR-14 对多候选 provider 的“交给上层解析器”边界；fixture 测试提供已关联 provider 身份的候选集合。候选的 Minecraft/Loader 兼容性由上游 provider/fixture 上下文证明，当前 resolver 不从 `MappingCandidate` 反推真实目标支持，也不宣称真实 Loader 支持。

### 3.2 输入与输出

engine 提供以下最小契约：

```java
MappingResolutionDecision resolve(
    MappingRequest request,
    List<MappingCandidate> candidates,
    MappingContentSource contentSource
)
```

- `MappingContentSource` 是 engine 内部的无状态函数式边界，接收候选并返回受控 fixture `byte[]`；不得访问网络、Gradle 对象或隐式全局状态。
- resolver 在读取 `byte[]` 后立即计算摘要，不把可变数组存入输出模型；内容源返回值不得改变解析结果。
- `candidates`、内容源和请求均视为只读输入；resolver 对候选先复制并按稳定身份生成评估顺序。
- 成功输出 `MappingResolutionDecision`；没有可用候选、锁失配、校验失败或最高分并列时抛出携带结构化字段路径的 `MappingException`。

### 3.3 新增不可变模型

新增模型位于 `api-model`，均使用 Java 17 record、紧凑构造器校验和防御性复制。

- `MappingSelectionMode`：`LOCKED`、`AUTO`。
- `MappingScore`：
  - `String policyId`
  - `int declaredPriority`
  - `policyId` 当前固定为 `declared-priority-v1`；不得通过输入顺序或版本号生成隐藏分量。
- `MappingCandidateEvaluation`：
  - `MappingCandidate candidate`
  - `boolean eligible`
  - `MappingScore score`
  - `MappingErrorCode rejectionCode`（可空）
  - `String fieldPath`（可空）
  - `String reason`
  - `boolean checksumVerified`
  - 评估必须说明候选为何保留或淘汰，不能只返回布尔值。
- `MappingResolutionDecision`：
  - `String resolverVersion`
  - `MappingSelectionMode selectionMode`
  - `String scorePolicyId`
  - `MappingResolution resolution`
  - `int selectedScore`
  - `List<MappingCandidateEvaluation> evaluations`
  - `resolution` 只在成功决策中非空；失败使用 `MappingException`，不生成半有效决策记录。

`MappingCandidate` 既有字段保持不变；`declaredPriority` 仅由 FR-15 的显式评分策略读取，不由 FR-14 fixture provider 消歧，也不作为 FR-14 resolution canonical bytes 的字段。

### 3.4 候选过滤顺序

resolver 对每个候选按固定顺序处理，并在评估记录中保留第一项确定的失败原因：

1. 候选结构和摘要格式校验。
2. source URI、provenance URI、source name 和摘要绑定校验。
3. provider 允许列表过滤；空列表表示不限制。
4. source/target namespace 精确匹配。
5. required capabilities 全量满足；重复能力不增加隐含分数。
6. transformation path 连续性校验：非空路径必须从请求源命名空间开始并以目标命名空间结束；源与目标相同才允许空路径。
7. 通过 `MappingContentSource` 取得 fixture bytes 并验证 SHA-256。

候选输入顺序、provider 注册顺序和内容源内部实现顺序均不得影响评估结果。目标/Loader 支持必须由 fixture/provider 上下文提供；resolver 不以字符串版本号推断兼容性。

### 3.5 来源与校验和验证

- selection 与 provenance 的 `contentSha256` 必须是 64 位十六进制；比较时大小写不敏感，决策 canonical 输出统一为小写。
- selection.contentSha256 与 provenance.contentSha256 不一致时返回 `AICL-MAPPING-PROVENANCE-INVALID`，优先于实际 bytes 比较。
- candidate.sourceUri 必须与 provenance.sourceUri 完全一致，并使用 `fixture://<provider>/<name>` 形式；禁止绝对路径、`file://`、workspace 标识和随机值。
- provenance.sourceName 必须与候选 provider 身份绑定；fixture 只允许稳定测试身份，不证明真实上游来源可信。
- 内容源缺少候选 bytes 时返回 `AICL-MAPPING-CHECKSUM-UNVERIFIED`，不得把声明摘要当成实际验证通过。
- 实际 bytes 摘要与 selection.contentSha256 不一致时返回 `AICL-MAPPING-CHECKSUM-MISMATCH`。
- 摘要格式、来源字段或转换路径结构非法时返回 `AICL-MAPPING-CANDIDATE-INVALID` 或 `AICL-MAPPING-PROVENANCE-INVALID`，错误字段路径稳定。
- 复用现有 `ChecksumVerifier.sha256(byte[])` 的无状态摘要能力；不得复用绑定版本数据库的异常作为映射错误。

### 3.6 锁定与自动评分

#### 锁定模式

当 `request.lockedSelection()` 非空时：

- 先过滤 provider、mappingVersion、sourceNamespace、targetNamespace、contentSha256 五字段全等的候选。
- 没有精确候选返回 `AICL-MAPPING-LOCK-MISMATCH`，不得回退自动选择。
- 同一锁定身份对应多个不同 source URI/provenance 的候选返回 `AICL-MAPPING-LOCK-DUPLICATE`。
- 精确候选仍必须通过来源、转换路径和实际 bytes 校验；校验失败返回对应校验错误。
- 成功决策的 `selectionMode` 为 `LOCKED`，`scorePolicyId` 固定为 `locked-exact-v1`，selectedScore 为 0。

#### 自动模式

当没有锁定选择时：

- 只对通过全部过滤和实际校验的候选评分。
- 使用唯一评分策略 `declared-priority-v1`，分数等于 `MappingCandidate.declaredPriority`；高分优先。
- 最高分候选只有一个时成功；最高分有多个不同候选身份时返回 `AICL-MAPPING-AMBIGUOUS`。
- 不使用版本号新旧、候选 URI 字典序、输入顺序、provider 注册顺序或 transformation path 长度作为隐藏 tie-breaker。
- `MappingResolutionDecision.evaluations` 必须包含每个候选的评分、是否入选、拒绝码、字段路径、原因和 checksumVerified。

### 3.7 错误码

在现有 `MappingErrorCode` 中新增 FR-15 错误：

- `AICL-MAPPING-CANDIDATE-INVALID`：候选结构、摘要格式或转换路径非法。
- `AICL-MAPPING-NO-PATH`：过滤和验证后没有可用候选。
- `AICL-MAPPING-LOCK-MISMATCH`：锁定身份没有精确匹配候选。
- `AICL-MAPPING-LOCK-DUPLICATE`：锁定身份对应多个不同来源候选。
- `AICL-MAPPING-CHECKSUM-INVALID`：声明摘要格式非法。
- `AICL-MAPPING-CHECKSUM-MISMATCH`：实际 fixture bytes 与声明摘要不一致。
- `AICL-MAPPING-CHECKSUM-UNVERIFIED`：没有可验证的实际 bytes。
- `AICL-MAPPING-PROVENANCE-INVALID`：来源 URI、来源名称或候选/来源摘要绑定非法。
- `AICL-MAPPING-AMBIGUOUS`：自动评分最高候选并列。

FR-14 的 `REQUEST_INVALID`、`NOT_SUPPORTED`、`NOT_FOUND` 保持原语义；FR-16 的 lockfile/schema 错误不在本规格新增。

### 3.8 决策记录序列化

新增 `MappingResolutionDecisionSerializer`，不修改既有 `MappingResolutionSerializer`：

- canonical bytes 使用 UTF-8 JSON，固定顶层顺序：`resolverVersion`、`selectionMode`、`scorePolicyId`、`selectedScore`、`resolution`、`evaluations`。
- `evaluations` 按候选稳定身份排序；排序只用于记录，不参与评分或选择。
- 候选身份至少包含 provider、版本、源/目标 namespace、content SHA-256、source URI、provenance content SHA-256 和 transformation path。
- 评分向量、错误码、字段路径和原因按固定字段输出；拒绝原因不能依赖异常堆栈或 JVM 本地化。
- canonical bytes 不包含 `generatedAt`、当前时间、机器绝对路径、随机 workspace ID、线程信息、注册顺序或自身 digest；来源 evidence 中可移植的 fixture 标识保留，机器路径元素在 canonical 投影中省略。
- 提供 `canonicalSha256(decision)` 作为解析记录摘要；它与映射内容 SHA-256 分离，不能替代实际 mapping bytes 校验。
- 相同请求、候选、fixture bytes 和规则版本在不同输入排列下必须生成相同的决策 canonical bytes、摘要和选择。

## 4. 任务拆分

- [x] 增加 FR-15 错误码、评分模式和决策记录不可变模型。
- [x] 增加 engine 的 `MappingContentSource`、候选验证器、纯 `MappingResolver` 和决策序列化器。
- [x] 先写失败测试，再覆盖过滤顺序、锁定命中/失配、自动评分、同分歧义、无路径、摘要格式/匹配/缺失、来源绑定和转换路径。
- [x] 验证候选输入顺序、provider 顺序和无关 fixture 顺序不影响选择、决策记录 bytes 或摘要。
- [x] 保持 FR-14 provider 行为和既有 `MappingResolutionSerializer` 字节契约不变。
- [x] 同步 `docs/API.md`、`ARCHITECTURE.md`、`CHANGELOG.md`；明确 FR-16、真实 provider、网络和重映射仍未实现。
- [x] 运行 `:api-model:test :engine:test check validatePlugins --no-daemon --offline`，记录精确结果。

## 5. 验收标准

- 锁定请求只接受五字段精确匹配的候选；锁定失配、锁定重复和锁定候选校验失败均有稳定错误码，且绝不回退自动选择。
- 自动模式只在通过结构、来源、能力、命名空间、转换路径和实际 bytes 校验的候选中按 `declared-priority-v1` 评分；同分不同身份返回 `AICL-MAPPING-AMBIGUOUS`。
- 候选 bytes 摘要匹配、摘要格式错误、摘要不匹配、无 bytes、source URI/provenance 不一致、非法来源和路径断裂均有对应测试与结构化字段路径。
- 每次成功或失败的候选评估都可解释；成功决策记录包含评分策略、selected score、候选淘汰原因和校验结果。
- 改变候选声明顺序、provider 顺序或无关 fixture 顺序，不改变选择、canonical bytes 或 `canonicalSha256`；不同转换路径顺序仍保持语义差异。
- canonical decision bytes 不包含绝对路径、随机 workspace ID、当前时间、线程信息或自身摘要；映射内容摘要与解析记录摘要分离。
- `api-model` 与 `engine` 不依赖 Gradle API、网络或外部进程；`gradle-plugin` 不增加任务或 DSL。
- `:api-model:test :engine:test check validatePlugins --no-daemon --offline` 通过；不声称真实 provider、网络、lockfile、`loomUpdateLock`、重映射或真实目标支持已完成。

## 6. 风险 / 待定

- `MappingCandidate` 当前不携带 Minecraft/Loader 目标；FR-15 只解析由 fixture/provider 上下文证明可用的候选，不自行宣称目标兼容。若未来需要 resolver 独立判断目标，必须新增模型和规格，不在本阶段偷偷扩展。
- `MappingProvider.resolve()` 仍只适合唯一候选；FR-15 直接接收候选集合，避免改变 FR-14 多候选边界。
- `declaredPriority` 只在 FR-15 的版本化评分策略中使用，不能复用 FR-14 的候选稳定排序 comparator 作为隐式选择规则。
- FR-16 需要另行决定 lockfile 的完整结构、写入边界和原子替换；本规格不生成或修改锁文件。
- 真实 provider 接入必须另行完成许可证、公开 API、来源、校验和与 provenance 审查；fixture 结果不构成真实支持证据。
