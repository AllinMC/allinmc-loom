# AllinMC Loom 演进与维护指南

> 本文规定文档、ADR、代码、测试、分支和发布如何协同演进。目标是让架构和实现长期不漂移。

## 1. 文档即代码

- 代码、测试和受影响的 PRD/架构/API/CHANGELOG 在同一次变更中同步。
- [PRD §4](docs/PRD.md#4-功能需求fr) 是 FR 编号、交付状态和主规格路径的唯一登记表；[规格](docs/specs/README.md) 记录范围、依赖、细化合同与验收证据；[架构](ARCHITECTURE.md) 管当前结构与机制；[API](docs/API.md) 管公共契约；[决策登记](docs/adr/decision-register.md) 保留开发包决策登记；[ADR](docs/adr/README.md) 记录重大决策的叙事原因。
- 仍有效的契约归入正式 SDD 文档；旧设计稿与代理提示仅归档，不再作为规范入口。引擎 Schema 源文件（`engine/src/main/resources/`）、目标记录 Schema 测试 fixture（`integration-tests/src/test/resources/fixtures/target.schema.json`）和候选构建逻辑（`build-logic/`）是构建与验证使用的契约和工具，不是过程稿。
- 本地过程稿、归档原件与原始证据保存在项目既定的忽略目录，不入库；正式规范与验收判据不依赖旧稿。正式文档只链接可跨检出访问的材料，不引用个人绝对路径或临时产物。

### 实现与证据定位

只含持久文档与治理材料的检出供阅读和文本核对，不能运行仓库构建、测试、候选或发行门禁。下文的仓库命令均须在含实现的完整检出中按各自前置条件运行。

源码、测试、Schema、Gradle 配置和 CI 工作流以不可点击的仓库根相对路径标注（如有行号一并保留），供含对应实现的检出核对。历史验收记录仅供追溯，不作为文档提交的构建、候选或发版证据。

## 2. 标准变更流程

1. **登记 FR**：动手前核对 PRD、架构、相关决策和项目规则。在 [PRD §4](docs/PRD.md#4-功能需求fr) 按单一纯数字序列追加登记每条顶层和子 FR 的编号、范围、状态与主规格链接。登记或排序不构成实施许可。
2. **细化规格**：在唯一的 [`docs/specs/`](docs/specs/README.md) 记录目标、非目标、设计、依赖和验收判据，反链 PRD。已有规格原地补充、保留细节与历史锚点。涉及架构大取舍时新增 ADR；变更已接受决策须以新 ADR 取代，不改旧正文。
3. **按授权实现**：明确授权范围与前置依赖后才进入实施，先写或更新测试，再实现并通过相应质量门。在同一次变更同步受影响的架构、API 和 CHANGELOG 未发布段；评审时说明未验证范围与风险。
4. **独立验收**：在主规格记录实际命令、环境、结果、未跑项及证据位置。离线、官方来源构件、实机、平台和安装证据各自判定。验收通过尚未发版仍为“开发中”，候选/快照也不算正式交付。
5. **正式发版**：根 [`VERSION`](VERSION) 是唯一版本号来源。正式发版另须授权，按 `sdd-release-version` 和 [FR-44 正式发行门禁](docs/specs/fr-13c-release-gates.md#5-验收标准)定稿 CHANGELOG、遵循既有 Git 标签规则；只有纳入实际发布版本且通过对应验收的 FR 才标记 `已交付@vX.Y.Z`。

### 中文技能路由

| 要做什么 | 使用技能 |
|---|---|
| 收敛需求、设计范围或发现 PRD 漂移 | `sdd-brainstorming` / `sdd-realign-prd`；先登记规格和验收，不自动实施 |
| 实施已授权功能、修复或重构 | `sdd-develop-feature` / `sdd-fix-bug` / `sdd-refactor-code`；只有独立且已授权的 FR 才走 `sdd-parallel-develop` |
| 验收与发布 | `sdd-accept-phase` 核对证据；`sdd-release-version` 正式发版；`sdd-publish-snapshot` 不标交付 |
| 只更新项目文档或对账上游治理模板 | `sdd-update-docs`；上游模板对账走 `sdd-sync-governance`，来源版本/提交无法核实时保留原来源戳 |
| 对账绕过流程的外部提交 | `sdd-reconcile-external-commits` 只用于可核实的提交范围；没有提交或上次对账基点时，不伪造引用，以工作树做文档核对 |

### 文档一致性手动检查

- 双向点检 [PRD §4](docs/PRD.md#4-功能需求fr)：全局 `FR-01` 起、至少两位（不足两位时前补零）、连续唯一，仅取最大编号加一追加，阶段表不另起编号。每条以同数字对应的小写主锚（如 `fr-44`）链接到不同的实际主规格，不改既有路径；规格的 `> 主需求：…` 反链指向新主锚，依赖指向已登记条目且无环。旧锚只用于兼容，证据链接不丢失。
- 逐项对照 [PRD §7 分期路线](docs/PRD.md#7-分期路线)和实际授权；标明“计划、获准实施、实际验收、正式发布”不同层级。核对任务名、版本/坐标、路径、ADR 导航和验收文字与事实相符；只登记的范围不写作可运行或已交付。
- 纯文档变更在本地做文本和链接检查，核对文档检出中能否打开相对链接所指的文件和章节；不运行构建或 CI，也不把该检查接入 CI。原有代码、实机与发行质量门禁不变。

### 评审与交接

**评审**按改动范围对照主规格、已接受 ADR 与[质量规则](.claude/rules/testing-and-quality.md)，不另设门禁。按影响排序报告发现，附文件位置、影响、修复建议与证据缺口；评审不等于获准修改。

- **并发、锁与所有权**：分别追踪同输入和不同输入并发的写路径和缓存写入，标出锁、同步块或 BuildService 造成的串行化点，说明是否必要；复核可写路径和清单是否调用独占、不可变对象是否禁止覆盖、恢复与清理是否验证调用所有权。压力证据沿用 [FR-25 本地 Linux 记录](#fr-25-c2c3-engine-本地离线门禁)（两组各 32 个独立 JVM），不外推 NTFS/APFS。
- **内容与身份**：按 [FR-23 分域字段](docs/specs/phase-7-cache-key.md#32-分域字段白名单)，反查异义输入误共键、等价输入误分键。核对规范相对路径、有序 classpath 的内容、选中源与资源、映射摘要及编译器和重映射器的实际身份；区分调用身份、输入键和实际归档字节摘要。
- **Source Overlay**：对照 [FR-05 主规格](docs/specs/phase-3-source-overlay.md)，复核优先级、同层重复、FQCN 冲突、符号链接与资源合并；核对编译只接收选中的源文件，用户源树不被改写，规范 manifest 可复现。
- **公开 Gradle API 与项目隔离**：排查内部 API／反射、配置期 I/O、Worker 捕获及跨项目可变状态；按实际任务取证，记录实测 Gradle 版本、Configuration Cache 首存／复用和 Isolated Projects 下的项目隔离。不以 `help` 或 `--dry-run` 代替实际任务证据，也不外推到未测版本。
- **精确目标与正式发布**：核对精确 Minecraft／Loader／映射、Java 与后端、实际构件及其来源，以及声明的运行类型。发行评审按 [FR-44](docs/specs/fr-13c-release-gates.md) 核对插件 marker、Maven 坐标、摘要和分发材料，列出缺证或阻断项；候选安装不证明精确目标稳定或已正式发布。

**交接**只给一个可验收的切片：附 [PRD FR](docs/PRD.md#4-功能需求fr)、唯一主规格和[适用规则](.claude/rules/README.md)（必要时附 ADR），写明目标、精确的范围内／范围外、验收判据和需跑验证。回报列实际改动、环境、实际命令、结果和证据位置，并标明失败、跳过与未验证项；未跑不计通过。

## 3. 当前阶段边界

当前交付状态见 [PRD §4](docs/PRD.md#4-功能需求fr)，实施边界以[实际授权](.claude/rules/scope-discipline.md)为准，而不是阶段编号或历史验收。Phase 5 的本地离线汇总仅覆盖目标解析、内存 DAG 与规范 JSON 计划。

Phase 6（FR-20、FR-21、FR-22）的[本地离线汇总验收](CHANGELOG.md#phase-6-本地离线汇总验收)是未发版的历史批次。其证据仅覆盖 [`loomPlan`](docs/API.md#loomplan) 和 [`loomBuildFixture`](docs/API.md#loombuildfixture) 的固定任务骨架与 fixture Worker，不包含真实后端或执行期动态任务图；[原汇总门禁](#phase-6-本地离线汇总门禁)保留供维护者复验，不代表后续阶段已获实施许可。

## 4. 分支与协作

采用 GitHub Flow：默认主分支保持可发布；功能、修复、重构和热修使用短生命周期分支。PR 使用 [`.github/PULL_REQUEST_TEMPLATE.md`](.github/PULL_REQUEST_TEMPLATE.md)，必须完成防漂移自检。不得未经用户明确授权创建 PR、推送、改写共享历史或执行破坏性操作。

## 5. 测试与质量

- 纯模型、解析器、规划器和序列化优先做单元测试。
- Gradle 插件使用 TestKit 覆盖插件标记、Kotlin/Groovy DSL、任务惰性、配置缓存、Isolated Projects 和 `validatePlugins`。
- 版本数据库、映射、源覆盖、构件发布和并发行为必须有边界、失败和并行测试。
- 目标标记为 stable 前必须有元数据、编译/打包、校验、Loader 元数据及声明的客户端/服务端证据。
- 测试标识符使用英文，测试描述、断言消息和注释使用简体中文；详见 `.claude/rules/test-conventions.md`。

<a id="fr-07c-本地离线门禁维护者"></a>

### FR-19 本地离线门禁（维护者）

1. 用空请求和部分排除的双目标两组独立样例核对正文字节、完整 JSON 字节及摘要，不用生产序列化器生成期望值。另测 Unicode/转义、摘要大小写混用；Schema 正反例只校验形状，不能替代摘要、拓扑引用或整图失败断言。用例见 [FR-19 规格](docs/specs/phase-5-build-plan-json.md)。
2. 先跑 `:engine:test --tests '*BuildPlan*'`，再强制重跑模块测试、全仓 `check validatePlugins` 和 TestKit（`--offline --no-build-cache --rerun-tasks`）。比较实际 `engine` JAR 内的 Schema 与仓库源文件 `engine/src/main/resources/build-plan.schema.json` 的字节。用同一份全新的项目缓存连续执行两次 `help --isolated-projects --configuration-cache`，确认首次保存、第二次复用。
3. 按实际 JUnit XML 与日志记录命令、计数与结果；区分套件数与用例分组。全仓计数已含 FR-17、FR-18、FR-19 专项和 TestKit，不再相加。本次汇总见[未发布变更日志](CHANGELOG.md#未发布版本)。

<a id="fr-08a-本地离线验收门禁维护者"></a>

### FR-20 本地离线验收门禁（维护者）

本批次已通过本地离线验收，结果见[未发布变更日志](CHANGELOG.md#未发布版本)。回归时按以下边界核对，不将本批次验收视为 Phase 6 整体验收或正式交付：

- 覆盖 fixture loader 的显式字段投影及随包 Schema 校验，验证 `loomPlan` 通过固定 `TaskProvider` 注册，执行时才读取 `loom.planner.input`。
- 核对完整计划在调用级唯一工作区同目录暂存并原子发布；输入或图失败不产出计划，无法原子发布时不降级，不把暂存文件当成计划。
- 在 Isolated Projects 下分别核对 `help` 与实际双子项目 `loomPlan` 的 Configuration Cache 首次保存及第二次复用。按 JUnit XML 与 Gradle 日志记录专项和全仓结果（不得重复相加），并核对静态检查、`validatePlugins` 及 JAR 内 Schema 与仓库源文件的字节一致性。

<a id="fr-08b-本地离线验收门禁维护者"></a>

### FR-21 本地离线验收门禁（维护者）

以下为 [FR-21 规格](docs/specs/phase-6-execution-skeleton.md)的历史验收基线，结果见[未发布变更日志](CHANGELOG.md#未发布版本)。当前回归按 [FR-22 门禁](#fr-22-本地离线维护门禁)，保留 FR-21 的固定骨架与默认失败覆盖，不沿用当时拒绝 `failFast=true` 的断言。

- 核对 Kotlin/Groovy 槽位声明、配置期静态直接边和聚合的全槽位输入。`help` 和 `--dry-run` 不应读取 fixture 或写执行输出；用实际任务依赖断言直接边，不以 dry-run 的任务顺序代替。
- 核对同一调用的计划检查及一次防御性重放，拒绝计划或槽位不符；确认 `loomPlan` 无槽位仍能单跑。比较实际直接边、未计划节点状态和默认失败传播：不加 `--continue` 时独立目标仍继续，最后聚合失败。FR-21 当时另验证检查任务明确拒绝 DSL `failFast=true`。
- 实际执行 `loomBuildFixture`，核对 Configuration Cache 首次保存、第二次复用；启用 Isolated Projects 后在双子项目重复验证，确认任务实际运行且不越过项目或调用工作区。
- 先跑计划校验、节点状态和 TestKit 专项，再用 `--offline --no-build-cache --rerun-tasks` 强制重跑全仓 `check validatePlugins`，核对 Checkstyle、Spotless 和插件验证。按实际 JUnit XML 与 Gradle 日志记录，不把已包含在全仓结果中的专项重复相加。

<a id="fr-08c-本地离线维护门禁"></a>

### FR-22 本地离线维护门禁

FR-22 已于 2026-11-19 在 Gradle 9.9.1 / Java 17 下通过本地离线门禁：配额专项、W1–W11、FR-21 回归、全仓测试以及 Checkstyle、Spotless 和 `validatePlugins` 均通过。启用 Isolated Projects 的双子项目由 TestKit 实际执行 `loomBuildFixture`，验证配置缓存首次保存和第二次复用；主仓隔离 `help` 的首存与复用仅作补充。详细结果见[未发布变更日志](CHANGELOG.md#未发布版本)。

后续回归以 [FR-22 规格的 W1–W11 与验收命令](docs/specs/phase-6-worker-execution.md#5-可重复的离线验收)为准：

- **W1–W3**：核对 `noIsolation` 基线、FR-21 静态图、计划和状态字节、实际直接依赖摘要；用真实 `loomBuildFixture` 验证三种隔离、单次提交及文件绑定和原子发布。`NOT_PLANNED` / `BLOCKED` 应无 Worker 记录。
- **W4–W6**：核对逻辑和额外进程预算、Gradle 自身上限、DSL 与 fixture 快照冲突时的真源和无效值守门。同项目并行用例按规格启用 `--configuration-cache --max-workers=6`，用真实 Worker 的 `entered` / `finished` 记录、放行信号及正对照取证；不以空闲 JVM 数、总耗时、`--dry-run` 或单独的 `TaskOutcome.SUCCESS` 代替。
- **W7–W9**：保留 `failFast=false` 回归；以 `true` 能通过计划检查、预期失败先写私有 `FAILED` 再使任务真失败的断言替换 FR-21 当时的拒绝断言。另验证 `--continue`、已开始的独立工作、意外异常和配额回收。
- **W10–W11**：实际执行三种模式，核对配置缓存首存与复用、项目独立配额和输出；并发启动两个独立 TestKit 调用验证相同目标互不等待插件配额、调用 ID 不同、失败不串扰。Isolated Projects 的验收范围限于本机基线。

使用本机已缓存的 Gradle 9.9.1 和 Java 17，依次运行专项与全仓门禁：

```bash
G="${GRADLE_9_9_1_BIN:?请指定本机已缓存的 Gradle 9.9.1 可执行文件}"
F=(--offline --no-daemon --no-build-cache --rerun-tasks --console=plain)
"$G" :engine:test --tests '*FixtureNodeStateTest' :engine:checkstyleMain :engine:checkstyleTest :engine:spotlessCheck "${F[@]}"
"$G" :integration-tests:test --tests '*FixtureWorker*Test' --tests '*LoomBuildFixture*Test' :gradle-plugin:validatePlugins :gradle-plugin:checkstyleMain :integration-tests:checkstyleTest :gradle-plugin:spotlessCheck :integration-tests:spotlessCheck "${F[@]}"
"$G" :api-model:test :engine:test :integration-tests:test check validatePlugins "${F[@]}"
```

按 W 项保留 JUnit XML、Gradle 日志及对应的内部状态和探针证据；未运行或跳过不计通过，专项与全仓结果不重复相加。此门禁只覆盖离线 fixture，不代表发版、实机或真实后端验收。

<a id="fr-09b-engine-本地离线门禁"></a>

### FR-24 engine 本地离线门禁

FR-24 原始批次的验收只覆盖 `engine`，该批不启动 FR-25，不接 Gradle 正式任务、真实工具链、远程缓存或 manifest。先运行发布专项，再运行 engine 全量回归；所有命令均使用本机缓存的 Gradle Wrapper、Java 17 和离线参数：

```bash
F=(--offline --no-daemon --no-build-cache --rerun-tasks --console=plain)
./gradlew "${F[@]}" :engine:test --tests 'cn.allinmc.loom.engine.ArtifactPublisherTest' :engine:checkstyleMain :engine:checkstyleTest :engine:spotlessCheck
./gradlew "${F[@]}" :engine:test :engine:checkstyleMain :engine:checkstyleTest :engine:spotlessCheck
```

2026 年 11 月 19 日 Linux 证据为专项 18/18、engine 回归 593/593，失败、错误、跳过均为 0。该批未运行 Windows NTFS、macOS APFS、至少 32 个独立进程压力、跨调用清理隔离和故障注入；不得据此宣称 Phase 7 或 FR-24 正式交付。过程日志仅本地留存、不入库，汇总见[本批次 engine 验收记录](docs/specs/phase-7-artifact-publication.md#6-本批次-engine-验收记录)。后续 Linux 的压力、隔离与故障注入见 [FR-25 C2/C3](#fr-25-c2c3-engine-本地离线门禁)，不回填到 FR-24 原批次；Windows/macOS 仍待补验。

<a id="fr-09c-c1-engine-本地离线门禁"></a>

### FR-25 C1 engine 本地离线门禁

C1 当前只验收不可变清单模型、规范 JSON 编解码和随包 Schema，不实现 C2 的文件发布/恢复，也不接正式 Gradle 任务。Linux、Java 17、Gradle 9.9.1 下执行：

```bash
F=(--offline --no-daemon --no-build-cache --rerun-tasks --console=plain)
./gradlew "${F[@]}" :engine:test --tests '*ArtifactManifest*' :engine:checkstyleMain :engine:checkstyleTest :engine:spotlessCheck
./gradlew "${F[@]}" :engine:test :engine:checkstyleMain :engine:checkstyleTest :engine:spotlessCheck
```

2026 年 11 月 19 日 C1 单独验收结果为专项 10/10、engine 全量 28 个 JUnit XML 套件 603/603，失败、错误、跳过均为 0。首次红测与最终回归的原始日志仅本地留存、不入库。C2/C3 当前结果见下方 C2/C3 门禁。

<a id="fr-09c-c2c3-engine-本地离线门禁"></a>

### FR-25 C2/C3 engine 本地离线门禁

C2/C3 当前验收 engine 清单发布、恢复分类、显式清理、Linux 进程中断/重启及同输入/不同输入各 32 个独立 JVM 压力，不接正式 Gradle 任务。执行：

```bash
F=(--offline --no-daemon --no-build-cache --rerun-tasks --console=plain)
./gradlew "${F[@]}" :engine:test --tests '*ArtifactManifestPublisherTest' --tests '*ArtifactManifest*' --tests '*ArtifactPublisherTest' :engine:checkstyleMain :engine:checkstyleTest :engine:spotlessCheck
./gradlew "${F[@]}" :engine:test :engine:checkstyleMain :engine:checkstyleTest :engine:spotlessCheck
```

2026 年 11 月 19 日专项 44/44，engine 全量 29 个 JUnit XML 套件、619/619，失败、错误、跳过均为 0。原始专项与回归日志仅本地留存、不入库，汇总见[清单 Linux 验收记录](docs/specs/phase-7-invocation-recovery.md#c1c2c3-linux-验收记录)。已覆盖同目录 pending/finalize、幂等/冲突、四类分类、abandon 隔离、双 JVM 竞争、真实半写/started 后清单中断、清理失败注入、无效动作非零退出，以及同输入/不同输入各 32 个独立 JVM 压力；Windows/macOS 仍待补验。

<a id="fr-09c-跨平台-ci-验收路径"></a>

### FR-25 跨平台 CI 验收路径

完整检出中的持续集成工作流 `.github/workflows/ci.yml` 已建立 `artifact-filesystem` 矩阵验收路径，覆盖 `ubuntu-latest`、`windows-latest` 和 `macos-latest`，统一使用 Java 17、Gradle Wrapper 和 engine 的 FR-24、FR-25 专项、Checkstyle 与 Spotless 检查。Windows 步骤通过 Git Bash 执行 `./gradlew`；矩阵失败不会被 `continue-on-error` 隐藏。

该 workflow 配置只是验收路径，不是平台证据。必须在对应平台实际成功运行后，才能把结果记录为 NTFS 或 APFS 证据；两个 32 JVM 压力方法的实跑证据是上文的本地 Linux C3，Ubuntu 矩阵配置为另行运行这两个方法。Windows/macOS 仍待补验，不把配置或未运行结果算作通过。

### Phase 6 本地离线汇总门禁

在仓库根目录用 Bash 逐条执行，使用已缓存的 Gradle 9.9.1、Java 17.0.9 和本地依赖。先跑专项，再强制重跑全仓；每次运行后先归档对应模块的 `build/test-results/test` 与 Gradle 日志，避免被后续运行覆盖。要保留 TestKit 临时工程的状态和探针文件，可在运行前通过 `JAVA_TOOL_OPTIONS` 设置 `-Djunit.jupiter.tempdir.cleanup.mode.default=NEVER`，并通过同一变量将 JVM 临时目录设置为已创建的本地证据目录。

```bash
G="${GRADLE_9_9_1_BIN:?请指定本机已缓存的 Gradle 9.9.1 可执行文件}"
F=(--offline --no-daemon --no-build-cache --rerun-tasks --console=plain)
"$G" "${F[@]}" :engine:test \
  --tests '*PlannerFixture*Test' --tests '*FixtureExecutionPlanTest' \
  --tests '*FixtureNodeStateTest' --tests '*BuildPlan*' \
  :engine:checkstyleMain :engine:checkstyleTest :engine:spotlessCheck
"$G" "${F[@]}" :integration-tests:test \
  --tests '*LoomPlanTaskTest' --tests '*LoomBuildFixture*Test' --tests '*FixtureWorker*Test' \
  :gradle-plugin:validatePlugins :gradle-plugin:checkstyleMain :gradle-plugin:checkstyleTest :gradle-plugin:spotlessCheck \
  :integration-tests:checkstyleMain :integration-tests:checkstyleTest :integration-tests:checkstyleTestFixtures :integration-tests:spotlessCheck
"$G" "${F[@]}" :api-model:test :engine:test :integration-tests:test check validatePlugins
```

- 用独立黄金正文样本 `integration-tests/src/test/resources/golden/loom-plan-fixture-v1.content.json` 比较计划正文字节和 SHA-256。核对实际 `engine` JAR 根目录的 `build-plan.schema.json`、`mapping-lock.schema.json`、`planner-input.schema.json` 各仅一份且与 `engine/src/main/resources/` 源文件逐字节一致；检查生成的插件标记 `META-INF/gradle-plugins/cn.allinmc.loom.properties` 指向已编译的 `cn.allinmc.loom.gradle.AllinMcLoomPlugin`，并确认 Checkstyle、Spotless、`validatePlugins` 通过。
- TestKit 须在 Isolated Projects 下实际执行双子项目的 `loomPlan` 与 `loomBuildFixture`，各自在同一临时工程目录用同一参数双跑，分别验证配置缓存首存、次用。按 [FR-22 门禁](#fr-22-本地离线维护门禁)保留实际 Worker 配额、同目录并发与故障隔离证据；`failFast=true` 按 FR-22 的现行行为核验，不沿用 FR-21 的历史拒绝断言。
- 按 JUnit XML 区分套件数与用例分组；FR-21 的当前回归已包含 FR-22 新增的状态单测，不计入 FR-22 专享用例。全仓包含专项，不相加；未运行或跳过不计通过。结果记入[未发布变更日志](CHANGELOG.md#phase-6-本地离线汇总验收)。

主仓 `help` 双跑仅作补充，不替代 TestKit 的实际任务和 Worker 证据。用同一个新的本地项目缓存目录运行两次，检查首次保存、第二次复用：

```bash
IP_CACHE="$(mktemp -d)"
IP=(--offline --no-daemon --no-build-cache --console=plain --isolated-projects --configuration-cache --project-cache-dir "$IP_CACHE")
"$G" "${IP[@]}" help
"$G" "${IP[@]}" help
```

<a id="fr-10b-正式构件按需回归门禁"></a>

### FR-27 正式构件按需回归门禁

变更正式 Fabric 来源准备、Source Overlay 的编译接线、编译/重映射归档或打包/发布身份时，先跑相关离线专项；需要验证真实来源时，再单独运行此门禁。普通本地测试和 CI 默认不设置 `AICL_FABRIC_ONLINE_TEST`，不自动联网。纯文档变更无需复跑。

在仓库根目录执行。前置条件：本机已缓存 Gradle Wrapper 分发及测试依赖，Gradle 可发现 JDK 21，且 TestKit 内层构建可访问所需的官方 HTTPS 来源。只为这条命令启用联网用例：

```bash
AICL_FABRIC_ONLINE_TEST=1 ./gradlew --offline --no-daemon --no-configuration-cache \
  --no-build-cache --rerun-tasks --console=plain --max-workers=4 \
  :integration-tests:test \
  --tests 'cn.allinmc.loom.gradle.FabricOfficialOnlineAcceptanceTest.officialInputsApplySourceOverlay'
```

外层 Gradle 离线；内层 TestKit 在临时项目显式更新一次 v2 映射锁，再实际联网构建两次，不读取或改写维护者项目的锁。通过判据以 `integration-tests/src/test/java/cn/allinmc/loom/gradle/FabricOfficialOnlineAcceptanceTest.java#L95-L159` 中的用例断言为准：

- JUnit 仅执行这一项，1 项通过，0 失败、错误或跳过；两轮正式准备至发布的任务实际成功，首跑保存、二跑复用 Configuration Cache，均启用 Isolated Projects。
- 两轮使用同一份锁、同一源树和相同的已验证准备事实；`compile.jar`、`remap.jar`、`package.jar` 的实际 SHA-256 相同。选中资源保留，两份独立 `COMMITTED` 清单分别绑定实际发布对象，首跑产物未被改写。

保留本次命令、Gradle 日志和原始 JUnit XML（含摘要）的副本，再登记结果；未跑、跳过、联网或输入校验失败均不计通过，不用历史通过或合成离线结果替代。已验证目标与历史结果见 [Phase 8 官方来源补验](docs/specs/phase-8-fabric-target.md#官方来源构件字节一致性补验)。此门禁只验构件，不启动 Minecraft，不证明正式输入可离线复用、跨平台可重复或目标已正式支持。

<a id="fr-10b-本地-maven-候选门禁"></a>

### FR-27 本地 Maven 候选门禁

从仓库根使用已安装的 Java 17、已预热且受严格校验的普通构建依赖、Gradle 9.9.1 二进制和已准备的普通 Maven 消费依赖文件镜像。使用无初始化脚本的专用 `GRADLE_USER_HOME`；不得复用失败的候选目录。镜像按固定的 13 个坐标、21 个文件清单（`build-logic/src/main/resources/cn/allinmc/loom/buildlogic/gate/maven-consumer-dependencies.txt`）及根依赖校验表（`gradle/verification-metadata.xml`）核验；缺件或摘要不符时停止，不更新校验表，不联网补齐。

```bash
G="${GRADLE_9_9_1_BIN:?请指定已安装 Gradle 9.9.1 的可执行文件绝对路径}"
R="${MAVEN_CONSUMER_REPOSITORY:?请指定 Maven 消费镜像绝对路径}"
I="${MAVEN_CANDIDATE_ID:?请指定从未认领的候选 ID}"
: "${JAVA_HOME:?请指定已安装的 Java 17 JDK}" "${GRADLE_USER_HOME:?请指定无初始化脚本的专用 Gradle 用户目录}"
export JAVA_HOME GRADLE_USER_HOME
common=(--offline --dependency-verification=strict --no-daemon --no-build-cache --rerun-tasks --no-scan --console=plain
  "-Dorg.gradle.java.home=$JAVA_HOME" "-Porg.gradle.java.installations.paths=$JAVA_HOME"
  -Porg.gradle.java.installations.auto-download=false -Porg.gradle.java.installations.auto-detect=false
  -Pkotlin.compiler.execution.strategy=in-process)
isolated=(--isolated-projects --configuration-cache --configuration-cache-problems=fail)

"$G" "${common[@]}" :checkMavenConsumerInventory
"$G" "${common[@]}" "${isolated[@]}" :verifyMavenCandidate \
  "-PloomMavenCandidateId=$I" "-PloomMavenConsumerRepository=$R"
```

若只有已准备的文件源、需先创建镜像，请在上述核验前使用 `"$G" "${common[@]}" :stageMavenConsumerRepository "-PloomConsumerSourceRepository=$S" "-PloomConsumerRepository=$R"`；`S` 为现有源的绝对路径，`R` 必须是尚不存在的绝对路径。不得在本机使用联网下载开关。

若修改候选接线或守卫，先在仓库根运行 `"$G" "${common[@]}" :build-logic:test :build-logic:validatePlugins`，再运行 `"$G" "${common[@]}" "${isolated[@]}" :verifyMavenCandidateGuards`。守卫需要导出的 `GRADLE_RO_DEP_CACHE`：给出独立私有只读目录，其下仅为同版本、同仓库身份、已经 strict 预热的 `modules-2`，含构件和模块解析元数据，不含锁或 `gc.properties`。先停止对种子来源的写入再复制；不能把父构建的可写缓存直接交给子构建。按守卫任务输出的“候选守卫证据”定位本轮 `result.json`；实跑及诊断留在该报告所在目录。

候选只写调用独占工作区的 `repository/` 文件仓，实际位置按候选发布接线 `build-logic/src/main/kotlin/cn/allinmc/loom/buildlogic/candidate/MavenCandidate.kt#L44-L96` 定位，不写 Maven Local。`-PloomMavenCandidateId` 是必填的受限单段新 ID；直接运行 `:publishMavenCandidate` 仅生产候选，不写验收完成标记。本轮证据从验收任务输出的证据目录内 `index.json` 查阅，通过时任务也会打印该索引位置；只有同次严格生产、制品核验、独立空仓负例、配置缓存双跑和输入复核全部成功后，才写本地 `COMPLETED`。标记绑定索引摘要，不是签名；失败诊断不是通过证据。具体验收见 [FR-35 主规格](docs/specs/fr-10b-2h-gradle-candidate-gate.md#验收与证据)。这些命令不构建 Fabric 模组，不准备正式输入，不启动 Minecraft，不等同于发版。

- **托管路径与来源**：手动 Linux 候选工作流 `.github/workflows/candidate.yml` 仅允许可信默认分支手动触发，权限为 `contents: read`，不保留检出凭据。私有 `git archive` 副本只预热普通构建依赖并生成该轮只读模块缓存；显式联网预备只核验锁定的普通消费文件。后续守卫与候选 `--offline` 严格执行；核验仍在真实检出，记录实际 `HEAD` 和源码摘要，不上传文件仓或结果，不发布。托管冷 CI 未运行；旧入口的本机结果与 Kotlin 入口验收分开记录。无可解析提交时，本机候选只绑定工作区快照；有正式 Git 身份的候选须绑定实际检出提交重新验收。
- **分发材料**：候选的归档检查核对本项目 MIT 许可原字节、归档范围和制品摘要；此检查和回环实机证据均不能替代 [FR-44 正式发行](docs/specs/fr-13c-release-gates.md) 所需的分发审批。审核时分别清点随包材料、外部运行依赖（NetworkNT 及其传递依赖）和仅构建或 Worker 使用的工具（如 `tiny-remapper`、`mapping-io`），核对各自版本、来源、实际摘要、适用许可／通知及尚缺材料。插件发行物不纳入 Minecraft、映射、EULA、世界存档或验收输出；第三方材料与正式分发审批仍待核验。

## 6. 提交规范

提交标题使用 Conventional Commits，例如 `feat(docs): 更新项目治理文档`。type/scope 使用英文小写，标题和正文使用简体中文，不添加 AI 签名或作者尾注。提交必须单一意图、可独立理解、可回滚、可构建，并通过验证门。完整规则见 `.claude/rules/git-commit.md`。

## 7. 安全与许可

不得提交凭据、密钥、隐私数据、未审查的大型二进制或真实构件。外部库、格式和代码必须进行许可与兼容性评审。项目采用 MIT License，详见根目录 `LICENSE`。
