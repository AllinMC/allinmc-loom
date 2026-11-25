# 功能规格：Phase 2 版本数据库
> 主需求：[FR-04](../PRD.md#fr-04)
> 状态：Phase 2 已通过本机阶段验收（2026-11-17）；未发版，交付状态仍为“开发中”。原验收工作区：master（未创建提交）。

## 1. 背景与目标

Phase 1 已提供托管 DSL、不可变目标模型和配置校验，但尚无权威的 Minecraft/Loader/Java/映射/后端兼容数据。Phase 2 建立离线优先的版本数据库边界：用既定 JSON Schema 校验快照，保存来源和校验和，加载为不可变内存快照，并为请求目标返回明确的可用记录或结构化跳过原因。

本阶段只处理本地快照、fixture、校验和、来源、过滤和显式更新任务；不访问真实远程元数据，不宣称任何真实 Loader/版本组合已支持，不实现源覆盖、映射解析、构建规划或后端。

## 2. 需求（要什么）

- 按目标记录 Schema（测试 fixture `integration-tests/src/test/resources/fixtures/target.schema.json`）校验目标记录：必填字段、类型、枚举、Java 角色下限和禁止未知字段。
- 提供不可变的版本数据库快照、目标记录、Java 角色要求、来源/出处、证据和结构化诊断模型。
- 从本地 JSON 快照加载记录，并通过 SHA-256 校验和或等价可信摘要验证内容未被替换。
- 要求每条外部数据具备来源名称/URI、抓取或生成时间、上游版本/修订、校验和、解析器/Schema 版本等 provenance 信息；fixture 必须标记 `unverified`，不得填入未经证实的 Loader 发行版本。
- 根据 Minecraft、Loader、状态或兼容性条件过滤目标，返回可用记录和每个跳过目标的稳定原因码、字段和人类可读解释；未找到记录不得静默回退或声称支持。
- 提供显式 `loomValidateDatabase` 与 `loomUpdateDatabase` Gradle 任务。普通配置和普通构建不自动联网、不自动更新快照；本阶段更新任务只处理声明的本地输入。
- 以本地 fixture 建立可重复测试矩阵，不要求真实远程元数据。

范围内：

- `api-model` 中的不可变版本记录、Java 角色、provenance、状态、查询结果和跳过原因模型。
- `engine` 中的 Schema 校验、JSON 快照解析、SHA-256 校验、本地加载、不可变快照和目标过滤。
- `gradle-plugin` 中的本地数据库路径托管属性、验证任务和显式更新任务。
- `integration-tests`/单元测试中的合法/非法 Schema、校验和、来源、fixture、过滤和配置缓存验证。
- `docs/PRD.md`、`ARCHITECTURE.md`、`docs/API.md`、`docs/adr/decision-register.md`、`CHANGELOG.md` 和本规格同步。

不做（范围外）：

- 不访问真实远程服务，不下载 Minecraft、Loader、映射或后端构件。
- 不把示例中的 Loader 版本、Java 版本或后端能力当作真实事实；fixture 只用于测试并标记 `unverified`。
- 不实现 Phase 3 源覆盖、Phase 4 映射解析、Phase 5 规划器、Phase 6 Worker 适配或任何真实 Loader 后端。
- 不把数据库过滤结果直接变成构建任务，不在配置阶段读大型目录或计算用户源树摘要。

## 3. 设计（怎么做）

### 3.1 快照与模型边界

- `VersionDatabaseSnapshot`、`VersionRecord`、`JavaRoleRequirements`、`ProvenanceRecord`、`TargetQuery`、`TargetSelection` 和 `TargetSkipReason` 放在 `api-model`，只使用 Java 不可变值对象、枚举和不可变集合，不依赖 Gradle API。
- `engine` 提供 `VersionDatabaseLoader`、`VersionSchemaValidator`、`VersionDatabaseFilter` 和 `ChecksumVerifier`；解析器输入为本地 `Path`/字节，输出为不可变快照或稳定异常。
- 快照顶层包含 Schema 版本、快照身份、记录列表、生成时间、解析器版本和内容 SHA-256；记录字段与测试 fixture `integration-tests/src/test/resources/fixtures/target.schema.json` 对齐，额外 provenance 字段必须通过显式模型承载。
- 版本数据库是目标验证状态真源，记录的证据只适用于对应的精确目标、平台与运行类型。状态枚举仍为 `experimental`、`preview`、`stable`、`deprecated`、`unsupported`、`unverified`。`unverified` 表示证据不足：fixture 始终使用该状态，未运行、跳过或未覆盖的范围保持未验证，不等于明确标记为 `unsupported`。`experimental` 仅为边界明确的试验；`preview` 有可复验的有限范围，不是稳定承诺。
- 只有锁定了相关映射、工具链与确切输入，并通过该范围的必需 CI 与所声明的每类实际运行检查，才可标 `stable`。对应证据须包括元数据解析、编译与打包、构件结构与摘要、Loader 元数据验证，以及声明客户端或服务端支持时各自的实机结果。仅解析元数据、编译成功、构件 `COMMITTED` 或候选安装通过均不够；也不外推至其他版本、Loader 或平台。目标状态与插件版本的正式交付状态分开。

### 3.2 JSON 与校验和

- 使用已有 JSON Schema 作为契约；实现可集成已有、许可证兼容的 JSON 解析/Schema 校验库，不从头实现通用 JSON Schema 引擎。依赖版本、许可证和适用 API 在实现时写入 ADR，并锁定在 Gradle 依赖声明中。
- 本地快照以 UTF-8 JSON 文件和同目录 SHA-256 校验文件（或等价明确摘要输入）加载；先验证字节摘要，再解析和 Schema 校验，失败必须给出稳定错误码与文件路径。
- 解析和模型构造不得修改输入文件；生成的快照用防御性复制和稳定排序保证不可变、可复现。Schema/模型校验完成后，记录按 `id` 排序、字段键按稳定顺序序列化，再计算 `contentSha256`；Map 按键排序。
- Schema 校验错误包含 JSON 路径、关键字和人类可读说明；禁止吞掉未知字段、非法枚举或缺失 Java 角色。

### 3.3 provenance 与 fixture

每条记录的来源至少表达：来源名称/URI、抓取或生成时间、上游修订、内容校验和、解析器版本、Schema 版本和证据链接/说明。测试 fixture 使用 `source = test-fixture`、`status = unverified`、空证据或明确的测试证据，不写入看似真实的 Loader 发行版本，不被 README 或支持矩阵宣称为可用目标。

### 3.4 过滤与跳过结果

- `TargetQuery` 可按 Minecraft、Loader、状态和必要的 Java 角色条件筛选。
- `TargetSelection` 同时返回匹配记录和跳过列表；跳过项包含稳定原因码、目标标识、字段路径和解释，例如目标不存在、状态不允许、Loader 不匹配、Java 要求不满足、记录为 `unverified`。
- 过滤只基于已加载快照，不自行猜测版本、Loader 或兼容性，不生成完整笛卡尔积支持声明。

### 3.5 Gradle 任务与配置边界

- `loomValidateDatabase` 使用托管 `RegularFileProperty` 指向本地快照和校验文件，在任务执行阶段完成校验和 Schema 验证。
- `loomUpdateDatabase` 仅在用户显式调用时从声明的本地输入生成新的构建输出/快照清单；本阶段不得启动网络或外部进程，输出路径通过公开 BuildService 生成调用级唯一工作区，不覆盖已有对象。
- 两个任务使用 `@InputFile`、`@OutputFile`、`@Optional` 等公开 Gradle API 声明输入输出，兼容 Configuration Cache 和 Isolated Projects；不在插件配置阶段读取快照内容。

## 4. 任务拆分

- [x] 定义版本记录、Java 角色、状态、provenance、查询、选择结果和跳过原因的不可变模型。
- [x] 集成许可证兼容的 JSON 解析/Schema 校验库，锁定版本并记录 ADR。
- [x] 实现 Schema 校验、错误路径、UTF-8 本地加载和 SHA-256 校验。
- [x] 实现快照防御性复制、稳定排序和 provenance 强制校验。
- [x] 添加仅标记 `unverified` 且不包含虚构发行版本的 fixture 和 SHA-256 文件。
- [x] 实现目标过滤、结构化跳过原因和 fixture 测试矩阵。
- [x] 注册 `loomValidateDatabase` 与 `loomUpdateDatabase`，验证任务输入输出和配置缓存。
- [x] 同步 PRD、ARCHITECTURE、API、DECISIONS、CHANGELOG、本规格和实施计划。
- [x] 运行单元测试、TestKit、`check`、`validatePlugins`、Configuration Cache 和无污染用户目录的 `help --isolated-projects`。

## 5. 验收标准

- 合法 fixture 能通过 Schema、provenance 和 SHA-256 校验并加载为不可变快照；修改输入字节、摘要、Schema、状态或必填字段时分别有失败测试和稳定诊断。
- fixture 中所有记录显式为 `unverified`，没有凭空声明的 Loader 发行版本、稳定支持或真实兼容性；测试和文档不会把 fixture 当作产品支持目标。
- 快照记录、provenance、证据、Java 四角色和 Map/List 均为不可变值；同一组记录以不同输入顺序加载后产生稳定排序和相同内容摘要语义。
- 目标过滤测试覆盖匹配、无记录、Loader 不匹配、状态不允许、Java 条件不满足和 `unverified` 跳过，每项都有稳定原因码、目标标识和字段路径/解释。
- `loomValidateDatabase` 和显式 `loomUpdateDatabase` 均声明完整输入输出；配置阶段不读取快照内容、不联网、不启动进程，TestKit 验证 Configuration Cache 首跑/复用。
- `check`、`validatePlugins`、版本数据库单元/TestKit 测试和适用的 `help --isolated-projects` 在无污染环境中通过。
- PRD、ARCHITECTURE、API、DECISIONS、CHANGELOG 和本规格同步；Phase 3 及后续能力未被提前实现。

## 6. 风险 / 待定

- JSON Schema 校验库的许可证、版本兼容性和错误树 API 需要在实现前确认，并通过 ADR 固定；若依赖不可接受，必须选用另一种兼容库，不得偷偷实现不完整的通用校验器。
- Schema 当前描述单条目标记录；快照顶层封装和 provenance 扩展需要保持向后兼容，必要时新增 Schema 版本而不是静默改变字段含义。
- **快照生命周期**：声明本地输入 → 校验原始字节摘要 → 解析及 Schema/模型校验 → 加载不可变快照；兼容性过滤基于该快照与显式条件。每次规划固定消费本次选定的一份快照。显式 [`loomUpdateDatabase`](../API.md#loomupdatedatabase) 只验证并复制本地数据，在本次调用的独占工作区写出快照和摘要供后续选择；不原地替换输入，不更换进行中构建使用的快照。
- SHA-256 只校验字节一致，不能代替来源取证或签名。快照签名与验签、公开的远程数据库更新、常驻服务均未实现；本地快照不是全部真实元数据或正式来源构件可离线复用的承诺。
