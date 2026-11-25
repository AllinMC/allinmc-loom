<a id="fr-09a规范化输入键与内容身份"></a>

# FR-23：规范化输入键与内容身份

> 主需求：[FR-23](../PRD.md#fr-23)
>
> 状态：开发中。2026-11-19 已通过单项本地离线验收，未发版。P1 / Phase 7 · 上位规格：[FR-09 构件引擎](fr-09-artifact-engine.md)。依赖 Phase 6 已验收的计划/执行边界，但纯值协议不依赖 Gradle；下游由 [FR-24](phase-7-artifact-publication.md)、[FR-25](phase-7-invocation-recovery.md) 分别实现与验收。

## 1. 背景与目标

FR-09 需要把“影响输出的逻辑输入”与“已经生成的实际字节”分开标识：输入键用于确定性身份和 provenance，`ArtifactDigest` 用于验证内容和寻址不可变对象；二者都不能被调用 ID、临时路径或进程身份污染。FR-23 只锁定纯值模型和规范字节协议，不读文件、不访问网络、不依赖 Gradle、不接真实工具链。

本规格只覆盖 Phase 7 的键协议，不实现对象存储、清单发布、正式 `loomBuild`、真实编译/重映射或输入键到产物的持久索引。

## 2. 需求与范围

- 新增 engine 内部的不可变 `CanonicalInputKey` 和分域输入投影；不新增公共 Gradle DSL、任务、计划节点或 Phase 6 状态字段。
- 输入键由 `schemaVersion`、`kind` 和严格白名单 `inputs` 组成，经过规范 UTF-8 字节编码后计算小写 SHA-256。相同语义输入必须得到相同键；任一影响输出的输入变化必须改变对应键。
- 第一版锁定以下可由纯值 fixture 验证的分域：`MinecraftInputKey`、`LoaderInputKey`、`MappingInputKey`、`OverlayInputKey`、`CompileInputKey`、`RemapInputKey`。真实工具链身份的采集不属于本 FR；缺少完整影响输出的输入时不得生成可用键。
- `planSha256`、节点 ID、节点状态摘要和 `ArtifactDigest` 均不是输入键，不能互相替代。FR-23 不建立或持久化“输入键 → 产物”索引；后续对象发布按实际内容摘要验证与寻址。
- 不做：读取大型树、计算真实编译/重映射身份、下载、远程缓存、淘汰、索引服务、签名、密钥管理、跨平台文件系统发布和断电耐久性保证。

## 3. 设计

### 3.1 规范编码

- 顶层逻辑为 `{schemaVersion, kind, inputs}`；`schemaVersion` 为正整数，`kind` 为固定分域名。域名参与摘要，防止不同键类型发生同字节误用。
- 编码使用 UTF-8、无 BOM、无尾随换行、标准 JSON 转义、无缩进；不做 Unicode 归一化，不依赖默认 locale。对象键按 Java 字符串自然序排列。
- 无语义顺序的映射和集合按规范字节排序；有语义的列表保留输入顺序。classpath、processor 搜索顺序、编译参数和转换步骤都属于有序列表，不能按字典序重排。
- 拒绝重复字段、尾随 JSON 值、非法 Unicode、空值含义不明确的字段、绝对路径、`..` 逃逸、双重/歧义分隔和 `file:` 主机路径。逻辑路径只允许输入根内的规范相对路径，并统一使用 `/`。
- `CanonicalInputKey` 必须保存规范字节和摘要的不可变副本；访问字节时返回副本或只读视图。模型、编码器和摘要计算不得持有 Gradle 对象、文件句柄、线程或可变全局状态。

### 3.2 分域字段白名单

| 分域 | 进入键的字段 | 明确排除 |
|---|---|---|
| `minecraft` | 可信构件身份、构件类型、实际内容 SHA-256、影响选择的版本/元数据身份 | 来源注记、机器路径、调用信息 |
| `loader` | 坐标/版本、已验证内容 SHA-256、影响输出的元数据身份 | 展示名称、下载时间、机器路径 |
| `mapping` | provider、版本、source/target namespace、内容 SHA-256、转换步骤及其顺序、实际影响结果的选项 | 评分过程、未选候选、诊断、原始 provenance 全文 |
| `overlay` | 选中的逻辑路径、文件类型、内容 SHA-256、影响资源合并的策略和有序层规则 | 根绝对路径、未选/被覆盖项、仅解释用途的 `rootIdentity`/`fqcn` |
| `compile` | Overlay 键、有序 classpath/processor 内容摘要、完整工具身份、release、有效编译参数 | 计划中的 Java 角色、宿主 JVM/PID、未知或未投影的机器参数 |
| `remap` | 已编译内容摘要、Mapping 键、完整 remapper 身份/版本/内容身份、有效选项 | 未验证的 fixture 标签、宿主 JVM/PID、未知参数 |

字段白名单是输出语义契约：如果某个 provenance 或元数据字段实际上影响输出，必须把它转换为明确的类型化输入后纳入键；不能直接把整段解释性 JSON 散列，也不能删除未知字段来伪造可缓存性。

### 3.3 已实现与未实现边界

- FR-23 可以在没有真实工具链的情况下实现并验证上述纯值模型、编码和合成输入向量。
- `compile`/`remap` 只验证编码对完整合成身份的敏感性；真实 compiler、classpath、processor、remapper 的身份采集和后端适配留给 Phase 8。缺字段返回“不可生成键”的结构化结果，而不是填空字符串、fixture 名或计划 Java 角色。
- 现有 `planSha256`、Mapping decision canonical 字段和 Overlay manifest canonical 字段只能作为字段投影参考，不能整包复用为 FR-23 键；FR-23 必须对每个分域声明自己的白名单。

## 4. 任务拆分

- [x] 定义不可变分域输入和值对象，明确缺失输入与不可复用结果。
- [x] 实现规范 JSON 字节编码、域分离和 SHA-256 摘要；保持不依赖 Gradle、文件、网络和全局状态。
- [x] 为六个分域建立独立 golden 字节/摘要向量；期望值不能调用生产编码器生成。
- [x] 覆盖无序集合/映射、classpath/参数有序列表、路径和机器因素过滤、未知字段拒绝、输入变化敏感性。
- [x] 本批文档同步：登记 FR-23、FR-24、FR-25 的依赖与范围。当时父项仍为“计划”，FR-24、FR-25 须等待 FR-23 验收与独立审核；当前交付状态见 [PRD：FR-09](../PRD.md#fr-09)。

## 5. 验收标准

- engine 单元测试在不启动 Gradle、不读文件、不联网、不启动线程/进程的条件下通过；纯输入相同则规范字节和键相同。
- 仅改变调用 ID、工作区 UUID、时间、PID、用户名、机器名、临时根、locale 或解释性 provenance 时，键保持不变。
- 分别改变 `kind`、schema 版本、每个白名单字段、任一内容摘要、classpath/processor/参数/转换步骤顺序时，键按预期改变；不同域不得共享同一键身份。
- 无序映射/集合重排不改变键；classpath、processor 搜索顺序、编译参数、转换步骤重排必须改变键。
- 缺失完整输入、重复字段、尾随值、绝对路径、`..`、歧义路径和未知不透明参数不能生成可用键，并返回稳定的字段定位诊断。
- 独立测试证明 `planSha256` 与 `ArtifactDigest` 不能作为输入键直接接受；没有任何输入键到产物的持久索引或命中承诺。
- FR-23 专项测试、相关 engine 静态检查和既有 Phase 0–6 回归通过后，才可评审 FR-24；未通过不得声称 FR-09 或 Phase 7 完成。

## 6. 本地离线验收（2026-11-19）

- 验收基线为 Gradle 9.9.1、Java 17；`CanonicalInputKeyTest` 14/14 通过。
- `engine` 当前总计 575 项，全部通过，失败、错误和跳过均为 0；本次新增 FR-23 专项为 14/14。
- 全仓强制回归实际执行 42/42 个可执行任务；此前 Phase 6 全仓基线为 659/659（`engine` 561），本批在该基线上增加 FR-23 的 14 项专项。
- `validatePlugins` 输出为 `[[],[]]`；Checkstyle、Spotless 全仓通过。
- 本次仅验收 engine 纯值规范输入键、规范字节和摘要敏感性；不实现 FR-24、FR-25、对象存储、正式构建或真实 compiler/remapper/toolchain 身份采集，不代表 FR-09 或 Phase 7 完成，也不证明真实工具支持。

## 7. 风险与待定

- 缓存职责分层见 [FR-09](fr-09-artifact-engine.md#依赖与设计边界)；FR-23 只锁定 §3 的纯值协议，不据此判定任务输出可缓存。真实 compiler/remapper/toolchain 的身份采集须按后端逐项证明，已验证的正式 Fabric 范围见 [FR-32](fr-10b-2e-compile-remap-package.md)。
- Overlay 的 `rootIdentity`、`fqcn`、provenance 等字段可能在未来某个后端中影响输出；一旦语义改变，必须更新字段白名单和键版本，不能静默沿用旧键。
- 对象根、跨 FileStore 与私有副本策略见 [FR-24](phase-7-artifact-publication.md)；清单、进程恢复及平台证据分别见 [FR-25](phase-7-invocation-recovery.md)，均不在本 FR 范围内。
