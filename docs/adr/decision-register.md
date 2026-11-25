# Architecture Decision Register

Status values: Proposed, Accepted, Superseded.

## ADR-001: Product identity

Status: Accepted

- Product: AllinMC Loom.
- Plugin ID: `cn.allinmc.loom`.
- Root package: `cn.allinmc.loom`.
- Maven group: `cn.allinmc`.
- Artifact: `allinmc-loom`.
- Extension: `loom`.
- Implementation class: `cn.allinmc.loom.gradle.AllinMcLoomPlugin`.
- One public plugin ID handles remapped and non-remapped targets internally.

## ADR-002: Independent implementation

Status: Accepted

AllinMC Loom is not a fork of Fabric Loom, Architectury Loom, ForgeGradle, or Stonecutter. It owns its DSL, planner, overlay model, mapping policy, backend SPI, and execution integration. Reuse of libraries and formats is allowed after license and compatibility review.

## ADR-003: Native Gradle execution

Status: Accepted

Gradle task graph is the primary execution engine. Use TaskProvider, typed task properties, Worker API, toolchains, and build services only for appropriate shared services. No unmanaged executor may outlive its owning task/build. Do not create a second hidden task engine that Gradle cannot observe.

## ADR-004: Source overlays

Status: Accepted

Resolve source layers deterministically before compilation. Priority, collision handling, provenance, and resolved manifests are explicit. Never include all overlays simultaneously when duplicate classes may result.

## ADR-005: Automatic mapping

Status: Accepted

Automatic mapping is the default user experience. The selected mapping path is explicit, explainable, checksummed, and lockfile-backed. Auto must not mean silently selecting a moving latest version on every build.

## ADR-006: Gradle API discipline

Status: Accepted

Use public Gradle APIs only. No `org.gradle.internal.*`, `org.gradle.api.internal.*`, reflective access to Gradle internals, or mutation of daemon internals. Configuration Cache compatibility is mandatory. Isolated Projects compatibility is a first-class constraint and CI test target while the feature remains incubating.

## ADR-007: JVM separation

Status: Accepted

Distinguish Gradle host JVM, compiler toolchain, backend worker JVM, and Minecraft runtime JVM. A modern Gradle host may build old target artifacts when the selected compiler/backend supports the target. Historical compiler/runtime requirements must be represented in target metadata.

## ADR-008: Lock-free artifact correctness

Status: Accepted

No global build lock and no global artifact/JAR lock. Every invocation has a unique workspace and unique output path. Final artifacts are immutable. Shared cache objects are content-addressed and published using a verified no-overwrite/atomic strategy appropriate to the filesystem. Identical requests may execute more than once. Correctness must not depend on single-flight deduplication.

## ADR-009: Version database as source of truth

Status: Accepted

The version database defines actual supported Minecraft/Loader/Java/Mapping/Backend combinations and confidence status. The product goal 1.6–26.x is not a promise that every Cartesian combination exists.

## ADR-010: One public plugin ID

Status: Accepted

Use only `cn.allinmc.loom` for the core plugin. Do not expose separate remap, no-remap, Fabric, Forge, or NeoForge plugin IDs. A companion plugin may be considered later only for a separately justified multi-project use case.

## ADR-011: Phase 0 构建基线与模块边界

Status: Accepted

- 使用 Gradle 9.9.1 Wrapper 与 Java 17 工具链作为当前已验证基线；这不是最低版本或完整兼容范围承诺，后续必须由 TestKit 矩阵验证。
- Phase 0 只保留 `api-model`、`engine`、`gradle-plugin` 和 `integration-tests` 四个模块，依赖方向为 `gradle-plugin -> engine -> api-model`。
- 格式化使用 Spotless，Java 静态检查使用 Checkstyle；CI 将 `check`、`validatePlugins` 和 TestKit 集成测试作为门禁。
- 最小插件仅通过公开 Gradle API 注册 `loom` 扩展，不提前实现 Phase 1 DSL 或任何 Minecraft/Loader 后端。

## ADR-012: Isolated Projects 下的模块本地配置

Status: Accepted

- 根构建脚本不使用 `subprojects {}` 或 `allprojects {}` 配置其他项目；每个子项目在自己的构建脚本中声明 Java 17、Spotless、Checkstyle、版本和测试配置。
- 跨项目依赖仅通过显式项目依赖或任务路径表达；TestKit 元数据使用相对文件路径，避免在配置阶段读取其他项目的 Project 模型。
- 在无用户 `init.d` 脚本的隔离 Gradle 用户目录中，Gradle 9.9.1 的 `help --isolated-projects`、TestKit 集成测试和 `check validatePlugins` 均通过。

## ADR-013: Phase 1 Java 托管 DSL 与不可变快照边界

Status: Accepted

- 公共 DSL 使用 Java 抽象 Gradle 管理对象和 `ObjectFactory` 创建子模型，覆盖 `Property`、`ListProperty`、`MapProperty`，不引入 Kotlin 编译插件。
- Gradle 扩展只保存托管属性；`loomValidate` 在任务执行边界把声明值转换为不依赖 Gradle API 的不可变快照并执行稳定校验。
- 校验只覆盖本阶段的 Minecraft 版本、Loader 白名单、目标重复和执行并发值，不访问网络、不下载构件，也不实现后续阶段解析能力；映射选项快照按键排序以保持序列化确定性。

## ADR-014: Phase 2 JSON Schema 校验库

Status: Accepted

- 使用 `com.networknt:json-schema-validator:1.5.6`，许可证按 Apache-2.0 兼容性处理；JSON 解析使用其公开 Jackson 集成，不从头实现通用 JSON Schema 引擎。
- 版本固定在 Gradle 依赖声明中，Schema 校验仅发生在数据库任务/引擎执行阶段，不在配置阶段读取快照或联网。
- 既有 `schemas/target.schema.json` 继续作为目标记录契约；未知字段、非法状态、缺失 Java 角色和 provenance 由库校验与模型边界共同拒绝。

## ADR-015: 数据库更新任务的调用级唯一工作区

Status: Accepted

- `loomUpdateDatabase` 使用公开 `BuildService` 生成当前 Gradle 调用的唯一工作区 ID，仅用于输出路径，不承担锁、去重或跨项目状态。
- 输出路径为 `build/allinmc-loom/database/<workspace-id>/...`，任务不使用覆盖式复制；重复调用生成独立快照和摘要。
- 输出 Provider 通过 Gradle 托管属性声明，保持 Configuration Cache 与 Isolated Projects 兼容。

## ADR-016: Source Overlay 稳定选择与 manifest 边界

Status: Accepted

- Source Overlay 固定使用 `TARGET > LOADER > VERSION_FAMILY > SHARED` 优先级；同层重复、FQCN 冲突和已知元数据多候选显式失败，普通资源选择最高层。
- manifest 只记录逻辑路径、层、稳定根身份、文件类型和 SHA-256，不写入机器绝对路径或随机 workspace ID；任务输出目录由现有调用级 BuildService 提供唯一工作区。
- 源目录仅在 `loomResolveSources` 执行阶段读取，不修改用户源目录，不提前引入 Mapping、Planner、Worker 或后端实现。

## Phase 3 审计实现核对

- manifest 使用固定的 `TARGET > LOADER > VERSION_FAMILY > SHARED` 层顺序并纳入 canonical digest；FQCN 仅由规范化逻辑路径推导，候选冲突校验作为防御性边界保留。
- `loomResolveSources` 以公开 Gradle `@Input` 根声明承载所有候选路径，在任务执行阶段报告缺失根；另以可选 `@InputFiles` 文件集合完整追踪所有声明根内的文件内容和相对路径，避免源内容变化被错误判定为 up-to-date。仅纳入当前版本族、Loader 和目标匹配的 Map 条目，shared 根保持兼容。
- Gradle 9.9.1 对可选 `@InputFiles` 的缺失目录允许任务进入 `TaskAction`；匹配根由引擎返回 `AICL-OVERLAY-ROOT-MISSING`，不匹配根仍由任务上下文过滤，不触发错误。该边界通过 TestKit 覆盖，若未来 Gradle 改变缺失目录快照语义需重新验证。
- Isolated Projects 通过 Gradle 9.9.1 TestKit 执行验证；该能力仍为 incubating，测试只记录当前版本可验证边界，不宣称稳定兼容。

## ADR-017: 显式发布项目级映射锁文件

Status: Accepted

普通任务不更新用户锁。FR-16 钉住选中映射身份而非整个候选决策，仅显式更新时对同一项目配置文件执行受限原子替换；不引入全局构建或构件锁。见 [ADR-0005](0005-explicit-project-mapping-lock.md)。

## ADR-018: 在本项目配置结束时注册 fixture 配额

Status: Accepted

FR-22 仍由原生任务图和 Worker API 执行，Gradle 在节点任务完成前等待 Worker。离线试验证明 Gradle 9.9.1 在构建服务首次注册时采样用量容量，注册后改公开属性不改变调度。允许本项目 `afterEvaluate` 只定稿 DSL 配额、通过公开三参 `registerIfAbsent` 首次注册逻辑/进程服务，并给已有节点声明 `usesService`；不在回调中注册任务、接边、访问其他项目或调度，不引入全局锁。坏值仍由 fixture 守门拒绝；配置缓存复用不需要重跑回调。详见 [FR-22 规格](../specs/phase-6-worker-execution.md#33-并发预算)。

<a id="adr-019-fr-09b-engine-的共享对象发布与私有降级"></a>

## ADR-019: FR-24 engine 的共享对象发布与私有降级

Status: Accepted

FR-24 只在 `engine` 提供不依赖 Gradle 的内部发布协议。调用方显式提供对象根、调用 ID、目标 token、可选的已知 `ArtifactDigest`、JAR 限制和发布模式；协议在调用级目录创建 owner marker，并拒绝接管既有不匹配目录。暂存文件必须位于当前目标 `work/`，以 NOFOLLOW 路径检查、大小限制、可读 ZIP 中央目录、必需 manifest 和 SHA-256 完成验证。

共享发布只使用同 FileStore 的已验证普通暂存文件和不覆盖的硬链接 create-if-absent 竞争；终点已存在时必须复验完整内容，损坏对象、权限/空间/未知 I/O 不得伪装成共享不支持。只有明确不支持共享原语、跨 FileStore 或调用方选择 PRIVATE 时，才允许在当前目标 `outputs/` 写入独占副本并原子发布。AUTO 仅在共享不支持时降级；正确性不依赖锁、single-flight、输入键索引或实际去重。FR-24 不接入正式 `loomBuild`、manifest、远程缓存或真实工具链；Windows/macOS 和高并发压力证据另行补充。详见 [FR-24 规格](../specs/phase-7-artifact-publication.md)。

<a id="adr-020-fr-09c-两阶段原子清单与保守恢复"></a>

## ADR-020: FR-25 两阶段原子清单与保守恢复

Status: Accepted

FR-25 只在 `engine` 增加每调用/每目标的不可变 JSON 清单、显式 `finalize`/`abandon` 和只读恢复分类，不接入正式 Gradle 任务、公共报告、远程缓存或 GC。清单在最终路径同目录写入唯一临时文件，完整状态经过 owner marker、归属、路径、对象类型、长度、SHA-256 和 JAR 格式复验后，以不覆盖语义发布；已存在一致清单只允许幂等复用，冲突或损坏清单不得覆盖。

重启默认只读分类为 `COMMITTED`、`INCOMPLETE`、`CORRUPT`、`UNKNOWN`。协议不依据 PID、mtime、目录年龄或进程存活猜测调用已死亡，因此不自动接管、续跑、清理或 GC。`finalize` 只能处理请求明确绑定且重新验证通过的调用；`abandon` 只能删除当前调用明确绑定的临时路径，保留共享对象、已提交副本和其他调用，清理失败必须可观察。当前先验收 Linux 独立进程中断/恢复；Windows/macOS 和至少 32 个独立进程压力作为后续补验，不得把 Linux 证据外推为跨平台通过。详见 [FR-25 规格](../specs/phase-7-invocation-recovery.md)。

## ADR-021: 真实 remap 仅在 process-isolated Worker 执行

Status: Accepted

FR-27 G0 批准 tiny-remapper 0.15.0 与 mapping-io 0.7.1 官方构建组合；tiny-remapper 按 LGPL-3.0 责任处理，mapping-io 按 Apache-2.0 责任处理，实际 JAR/POM 摘要写入 Gradle dependency verification metadata。真实 remapper 不进入 `engine` implementation 或公共插件 API，只由 `gradle-plugin` 的 process-isolated Worker 在执行期 classpath 中加载；`noIsolation`/`classLoaderIsolation` 不得替代进程边界。

当前仅验收内部 `FabricRemapWorkAction` probe：结构化 WorkParameters、host/worker PID 分离、Tiny v2 official -> named class/resource remap、输入/映射/输出 SHA-256 和 `finish()` 生命周期。该 probe 不代表正式 TaskProvider、真实 compiler、完整 compile/remap/package pipeline、Minecraft smoke 或 Fabric 支持声明。

## ADR-022: Fabric 正式任务链先以 opt-in 固定链接线

Status: Accepted；任务注册与模式边界由 [ADR-024](#adr-024-fabric-正式来源使用独立-v2-映射锁) 取代。

为避免改变既有 `loomBuildFixture` 和未来通用 `loomBuild` 公共契约，FR-27 保持默认关闭的 `loom.fabricBuild { enabled = true }`。显式启用后固定注册 `loomFabricCompile → loomFabricRemap → loomFabricPackage → loomFabricPublish → loomBuildFabric` 链，`loomBuildFixture` 不变。任务使用托管输入/输出和直接依赖，compile 通过公共 `JavaToolchainService`/`JavaLauncher` 选择 launcher，在 process-isolated Worker 内以 `ToolProvider` javac 执行，默认 release 21；本机 Gradle Java Toolchains 已检测到 Eclipse Temurin JDK 21（`21.0.12.1+1`）；`FabricRealPipelineTest` 使用 `compilerRelease=21`，并断言 `compile.jar` 的 `AllinMC-Compiler-Release` 与 `AllinMC-Compiler-Worker-Java-Feature` 均为 21。remap 仅在 process-isolated Worker 使用 tiny-remapper 0.15.0 + mapping-io 0.7.1，package 确定性重建，publish 复用 FR-24、FR-25 workflow 并成功提交 `COMMITTED`。该链仍不接 Minecraft 进程、其他 Loader、通用 `loomBuild` 或公网支持声明。

## ADR-023: Fabric 编译器与本地验收版本边界

Status: Accepted

FR-27 的 compiler 任务只使用 Gradle 公共 `JavaToolchainService`/`JavaLauncher` 选择工具链，并在 `processIsolation()` Worker 内通过 `ToolProvider` 获取 javac；默认 `--release` 为 21。本机 Gradle Java Toolchains 已检测到 Eclipse Temurin JDK 21（`21.0.12.1+1`）；`FabricRealPipelineTest` 已切到 `compilerRelease=21`，并断言 `compile.jar` 的 `AllinMC-Compiler-Release` 与 `AllinMC-Compiler-Worker-Java-Feature` 均为 21。三项 Fabric 专项、全量 `test`、Checkstyle、Spotless、`validatePlugins` 以及外层/TestKit 内层 Isolated Projects + Configuration Cache 首次保存与二次复用均通过。一次 Isolated Projects 与 `--no-configuration-cache` 的无效组合已记录；外部用户 init script 使用 `allprojects` 导致环境阻塞，最终以无初始化脚本的独立 Gradle User Home 复用缓存完成验证。Java 21 编译器边界已验证，但正式 Fabric 支持仍需独立完成 Minecraft 进程、其他 Loader、通用 `loomBuild`、公网来源和 smoke 验收。

## ADR-024: Fabric 正式来源使用独立 v2 映射锁

Status: Accepted（第一正式来源切片已通过联网构件构建与离线专项）

- **背景**：ADR-017 的 fixture 锁 v1 只支持 `fixture://`；直接允许 HTTPS 会放宽 v1 的来源与重放契约。
- **决策**：采用独立 v2 `gradle/allinmc-loom.fabric-mapping.lock`，绑定精确 Fabric Meta 与 Intermediary `-v2.jar`/`.sha256` 来源、实际 SHA-256 和 `official → intermediary` 转换。只允许受控官方 HTTPS，不接受重定向、本地文件、任意主机或 `latest`。只有显式 `loomUpdateFabricMappingLock` 可更新 v2；普通 `loomBuildFabric` 只读在线重放，不修改任何锁。v1、既有 fixture 锁任务语义和 `loomBuildFixture` 保持不变，不自动迁移或回退。
- **后果**：对 ADR-022 的任务注册与模式边界作修正：固定注册可发现，启用控制执行；默认关闭，`local` 保留 preview，`real` 单独 opt-in。本批不复用离线缓存；失配或离线 fail closed，不发布成功清单。失败隔离、Configuration Cache、Isolated Projects 和公开 Worker 门禁见[切片规格](../specs/phase-8-fabric-target.md#814-fr-27-第一正式来源切片)。

<a id="fr-10b-source-overlay-接线核对延续-adr-004adr-016"></a>

## FR-27 Source Overlay 接线核对（延续 ADR-004/ADR-016）

本轮接线及编译/发布切片已验收，未发版；FR-27 总体仍为开发中。这不是新的解析规则、manifest Schema 或对既有 ADR 决策正文的修改。沿用既有 `loom.sources` 上下文、四层优先级和冲突策略，只把解析后的选中视图及 manifest 接入正式 Fabric 链。默认关闭；合法启用 real 目标且空直接 `sourceRoots` 才调度 Overlay，非空直接根明确优先，其他路径保持既有语义。

选中视图仅在调用级唯一工作区物化，冲突先于正式准备阻断；编译、打包、发布通过托管输入和逐级复验贯通 manifest 正文摘要、包/FR-25 Fabric sidecar 的 `overlay:sha256:` 身份及正式 plan/inputKey。不合并单份 `fabric.mod.json`，不新增运行时、其他 Loader、通用 `loomBuild`、Yarn 或离线缓存复用。

完整合同与本轮独立门禁见 [§8.15](../specs/phase-8-fabric-target.md#815-fr-27-source-overlay-正式链接线)。接线阶段的专项、全量回归、静态检查及联网 Overlay 构件验收保留为历史结果；配置缓存二次复用来自离线 TestKit 修改选中资源后的双跑，历史联网只验证 Isolated Projects 下首次保存与构件发布，SEC-001 修复本轮未联网复跑。原扫描发现的 `SEC-001` 中危可用性风险已通过解析动作预算与流式摘要修复，本轮窄测、专项、全量离线回归与同范围独立只读复扫已通过。预算细节仅以 [Phase 3 §3.3–§3.4](../specs/phase-3-source-overlay.md#33-解析算法) 为真源，不改已接受 ADR 正文；不承诺限制 Gradle 输入指纹，也不宣称整仓安全全绿。第一正式来源切片的历史通过结果不外推至本轮，当前结果也不构成正式 Fabric 支持或全生命周期验收。
