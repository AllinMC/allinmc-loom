# 变更日志

本项目所有重要变更记录于此。

格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## 未发布版本

### 新增

- [FR-45](docs/specs/wcpe-client-cache.md)：新增默认关闭的 `-PloomWcpeCacheReuse=true` 开关。正式 Fabric 准备可只读复用 WCPE 布局下经官方声明核验的原始 client JAR，仅省一次 client 下载。既有任务、默认下载路径、离线拒绝与构件身份不变；运维条件见[迁移说明](docs/OPERATIONS.md#从-wcpe-loom-迁移检查原始-client-缓存)。
- 初始化 SDD 项目治理文档、规则、ADR 导航、版本与 MIT 许可。
- 建立 AllinMC Loom 的 PRD、架构、API、运维和安全文档入口。
- 建立四模块 Gradle 骨架、`cn.allinmc.loom` 插件标记、最小插件入口与 `loom` 扩展注册 TestKit 测试。
- 增加 Java 托管 DSL、不可变快照、稳定校验错误、`loomValidate` 任务，以及 Kotlin/Groovy DSL 和配置缓存 TestKit 测试。
- 补充映射选项稳定排序和三个执行并发字段的独立失败测试。
- 增加离线版本数据库模型、Schema/摘要/provenance 校验、unverified fixture、目标过滤和显式数据库任务。
- 补强 canonical records 摘要、Schema keyword 诊断和数据库更新任务的调用级唯一工作区输出。
- 增加四层 Source Overlay 解析、路径/符号链接安全、资源选择策略、稳定 manifest 和 `loomResolveSources` 任务。
- 增加 FR-14 映射模型、`MappingProvider` SPI、离线 fixture provider 和稳定解析记录序列化。
- 增加 FR-15 候选过滤、来源绑定、实际 fixture 字节 SHA-256 验证、锁定精确匹配、`declared-priority-v1` 自动评分、歧义失败和独立决策 canonical 摘要。
- 增加 FR-16 离线映射锁并通过本地验收：通过 `loom.mappings.fixtureCatalog` 声明本地输入，`loomValidate` 只读重放，显式 `loomUpdateLock` 才原子更新项目锁；失败保留原锁。不接入真实映射源或 Loader。
- Phase 4 汇总补验发现并修复 FR-14、FR-15 的 canonical provenance evidence 可输出绝对路径缺陷；canonical 输出现保留合法 fixture 证据并过滤机器路径，Phase 4 汇总验收通过。
- 增加 FR-17 Planner 不可变输入/输出模型与纯目标解析器，覆盖目标绑定、状态/unverified、Java 四角色、映射、Overlay、backend 能力和稳定跳过诊断。该批次仅验收目标解析，不含 DAG、计划 JSON 或任务接线。
- FR-18 确定性内存 DAG 已通过本地离线验收，未发版。声明错误只排除对应目标；结构错误只返回诊断，不返回部分图。未接入 Gradle 任务或真实 backend。
  - 专项 3 个套件、54 项测试（构图 25、身份 5、校验 24）；全仓共 25 个套件、188 项测试，已包含专项，失败、错误、跳过均为 0。
  - 离线 `check`、`validatePlugins` 通过，42 个任务全部执行；TestKit 通过。启用 Isolated Projects 时，`help` 首次保存配置缓存，第二次成功复用。
- Phase 5（FR-17、FR-18、FR-19）已通过本地离线汇总验收，未发版。FR-19 的[离线 JSON 计划](docs/API.md#fr-19-规范-json-计划)只对规范正文计算摘要，不含调用 ID；整图失败只返回诊断。该次验收不含 Phase 6 的任务或 Worker 接线。
  - A 15/15、B 54/54、C 234/234。C 共 5 个 JUnit XML 套件，按用例分为投影 36、Schema 172、规范字节 26。全仓 30 个套件，422/422 项通过（含上述专项和 28 项 TestKit），失败、错误、跳过均为 0。
  - Gradle 9.9.1 离线全仓验证实际执行 42/42 个任务，Checkstyle、Spotless 和 `validatePlugins` 通过。Isolated Projects 下 `help` 首次保存配置缓存、第二次复用；`engine` JAR 内的 Schema 与源文件逐字节一致。
- FR-20 [`loomPlan` 离线 fixture 计划适配](docs/API.md#loomplan)已于 2026-11-19 通过本地离线验收，未发版。配置阶段注册固定 `TaskProvider`，执行阶段读取 `loom.planner.input`、显式投影字段并检查随包 Schema；完整计划同目录暂存后原子发布至调用级唯一工作区，不支持原子发布时失败。FR-20 不接入 Worker、执行期动态任务图或真实 backend。
  - 专项 106/106（fixture loader 26、输入 Schema 71、`loomPlan` TestKit 9）；全仓 33 个 JUnit XML 套件，528/528 项通过（含上述专项和全仓 37 项 TestKit），失败、错误、跳过均为 0。
  - Gradle 9.9.1 离线验证强制执行 42/42 个任务，Checkstyle、Spotless 和 `validatePlugins` 通过。Isolated Projects 下，`help` 与双子项目 `loomPlan` 均首次保存、第二次复用 Configuration Cache。`engine` JAR 中的 `mapping-lock.schema.json`、`build-plan.schema.json` 与 `planner-input.schema.json` 分别与仓库源文件逐字节一致。
- FR-21 新增 [`loomBuildFixture` 固定任务骨架](docs/API.md#loombuildfixture)，已于 2026-11-19 通过本地离线验收，未发版。同一调用的计划通过防御性重放后才执行 fixture 节点；默认隔离预期节点失败，独立目标无需 `--continue` 即可继续，最终由聚合任务报告失败。该批尚未接入 Worker；FR-22 另行验收。
  - 专项 4 个 JUnit XML 套件、95/95 项通过（计划校验 43、节点状态 32、TestKit 20）；全仓 37 个 JUnit XML 套件、623/623 项通过（已含专项，全仓 TestKit 57 项），失败、错误、跳过均为 0。
  - Gradle 9.9.1 离线全仓门禁实际执行 42/42 个任务，Checkstyle、Spotless 和 `validatePlugins` 通过。实际运行 `loomBuildFixture` 时，Configuration Cache 首次保存、第二次复用；启用 Isolated Projects 的双子项目也实际运行该入口，验证了配置缓存首存、次用及项目输出隔离。
- FR-22 [fixture Worker 隔离与资源预算](docs/specs/worker-execution.md)已于 2026-11-19 通过单项本地离线验收，未发版。真实验证 `noIsolation`、`classLoaderIsolation`、`processIsolation`、项目/调用级双槽、失败后用量释放及 `failFast` 的 Gradle 原生行为。[ADR-018](docs/adr/decision-register.md#adr-018-在本项目配置结束时注册-fixture-配额)只允许项目配置结束后注册配额服务并为既有节点声明用量，不改变固定任务图。
  - 配额专项 12/12，完整 fixture TestKit 51/51（新增 Worker 用例 31、既有骨架回归 20）；全仓 41 个 JUnit 套件、659/659（`api-model` 10、`engine` 561、TestKit 88，已含专项），失败、错误、跳过均为 0。
  - Gradle 9.9.1 离线强制执行全仓 42/42 个任务，Checkstyle、Spotless、`validatePlugins` 通过。实际双子项目首次保存、次跑复用配置缓存并保持各自配额；双调用同目录可重叠且故障不越界。仅限 `unverified` fixture，不代表 Phase 6 汇总验收或真实后端支持。
- FR-23 [规范化输入键与内容身份](docs/specs/cache-key.md) 已于 2026-11-19 通过单项本地离线验收，未发版。仅实现 `engine` 纯值规范输入键；不实现 FR-24、FR-25、对象存储、正式构建或真实工具链支持。
  - 基线为 Gradle 9.9.1、Java 17；`CanonicalInputKeyTest` 14/14；`engine` 当前总计 575 项，全部通过，无失败、错误或跳过。
  - 全仓强制回归实际执行 42/42 个可执行任务；此前 Phase 6 全仓基线为 659/659（`engine` 561），本批新增 FR-23 专项 14/14。
  - `validatePlugins` 输出为 `[[],[]]`；Checkstyle、Spotless 全仓通过。
- FR-24 [工作区、校验与不可变对象发布](docs/specs/artifact-publication.md)已获批准并完成 `engine` 范围实现，未发版。调用方显式提供对象根；调用目录使用 owner marker 排他认领；暂存 JAR 校验普通文件、长度、中央目录、manifest、条目限制和 SHA-256；共享对象使用不覆盖的 create-if-absent 硬链接竞争，明确不支持共享时才降级到目标级私有副本。未接正式 `loomBuild`、Gradle、真实工具链、远程缓存、manifest 或 FR-25。
  - 2026-11-19 Linux 本地离线专项 18/18，含双 JVM 竞争、标识长度边界和私有终点不覆盖测试；engine 全量回归 26 个 JUnit XML 套件、593/593，失败、错误、跳过均为 0。`checkstyleMain`、`checkstyleTest` 和 `spotlessCheck` 均通过，验收汇总见[本批次 engine 验收记录](docs/specs/artifact-publication.md#本批次-engine-验收记录)，原始日志仅本地留存。
  - Windows NTFS、macOS APFS、至少 32 个独立进程压力、真实权限/空间故障注入和 FR-25 清单/恢复尚未验收；FR-24 仍为开发中，不能视为正式交付。
  - 2026-12-06 增补发布期"权限/空间/未知 I/O"错误在 `AICL-ARTIFACT-PUBLISH` 内的细分：`ArtifactPublicationException` 新增 `AICL-ARTIFACT-PUBLISH-PERMISSION`/`AICL-ARTIFACT-PUBLISH-SPACE`/`AICL-ARTIFACT-PUBLISH-UNKNOWN` 三个子错误码，由纯值分类器按 cause 链归一（权限优先于空间；`UnsupportedOperationException` 仍归 `SHARED_UNSUPPORTED` 不串味，非 I/O 分类完全不变）。新增 package-private `ArtifactPublicationFileOps` 抽象仅覆盖发布动作 I/O 点，生产实现纯委托 `Files.*` 零行为变化，供测试注入模拟故障；不覆盖构件校验链。模拟注入专项 `ArtifactPublicationFaultInjectionTest` 13/13（含 AUTO 模式权限/空间故障直接失败、绝不降级出私有副本用例）、分类器 `ArtifactPublicationFaultClassifierTest` 10/10，`ArtifactPublisherTest` 22/22 零回归，engine 全量 49 个套件、891/891 通过，`checkstyleMain`/`checkstyleTest`/`spotlessCheck` 通过。此为模拟注入验证分类逻辑与不降级行为，非真实权限/满盘故障；真实权限/空间故障注入、Windows NTFS、macOS APFS 仍不计为通过，FR-24 仍为开发中。详见[权限/空间/未知 I/O 错误分类的模拟注入验收记录](docs/specs/artifact-publication.md#权限空间未知-io-错误分类的模拟注入验收记录)。
- FR-25 [调用清单与故障恢复](docs/specs/invocation-recovery.md)已确认范围并完成 C1/C2 engine 实现及 Linux 初步 C3 验收，未发版。提供不可变清单模型、严格编解码、Schema、pending/finalize、同内容幂等、只读恢复分类、显式 abandon、owner/路径/构件复验和 Linux 半写中断/重启证据。
  - 2026-11-19 专项为 `ArtifactManifestCodecTest` 8/8、`ArtifactManifestSchemaTest` 2/2、`ArtifactManifestPublisherTest` 16/16、`ArtifactPublisherTest` 18/18；engine 全量 29 个 JUnit XML 套件、619/619，失败、错误、跳过均为 0。`checkstyleMain`、`checkstyleTest` 和 `spotlessCheck` 均通过，验收汇总见[清单 Linux 验收记录](docs/specs/invocation-recovery.md#c1c2c3-linux-验收记录)，原始专项与回归日志仅本地留存。
  - Linux 同输入/不同输入各 32 个独立 JVM 压力通过；Windows NTFS 和 macOS APFS 仍待补验，不接正式 `loomBuild`、Gradle DSL、远程缓存或公共报告。
  - 建立覆盖 Ubuntu、Windows 和 macOS 的 `artifact-filesystem` CI 矩阵验收路径；Linux 压力方法仅在 Ubuntu 运行，Windows/macOS 必须实际成功运行后才能补记 NTFS/APFS 证据，本次不更新为 FR-25 通过。
- FR-26 [后端 SPI 与能力/工具链模型](docs/specs/backend-spi.md)已完成 `api-model` 纯值模型与 `engine` fixture registry/resolver，未发版。覆盖能力白名单、四角色工具链最低要求、remap 决策、typed step 拓扑和稳定 `AICL-BACKEND-*` 诊断；不接 Gradle、网络、外部进程或真实 Minecraft/Loader。
  - 2026-11-20 `BackendResolverTest` 29/29；engine 全量 30 个 JUnit XML 套件、632/632，失败、错误、跳过均为 0；Checkstyle、Spotless 通过。FR-27 Fabric 1.21.11 真实目标尚未启动。
- FR-27 第一阶段 [Fabric 1.21.11 fixture-only 目标](docs/specs/fabric-target.md)已完成并通过本地离线验收，未发版。严格解析官方/Fabric Meta fixture，锁定 Loader 0.20.1、Intermediary 1.21.11、Java 21，覆盖 artifact URL/大小/SHA-1、`releaseTime`、provenance digest、typed steps、映射绑定和 `FIXTURE_ONLY`/`FAILED` 隔离；fixture 成功保持 `UNVERIFIED`，不提交 `COMMITTED` 清单或构件。
  - 2026-11-20 `FabricTargetRedTest` 28/28；engine 全量 31 个 JUnit XML 套件、665/665，失败、错误、跳过均为 0；api-model/engine 的 Checkstyle、Spotless 通过。第一阶段未执行真实网络、下载/缓存、实际构件字节校验、真实映射 provider/锁重放、compile/package/remap、正式 Gradle 任务或 client/server smoke，不构成真实 Fabric 支持。
- FR-27 的 FR-29–FR-31 engine 执行边界已完成：`FabricExecutionMetadataLoader` 通过 Mojang manifest、精确 version JSON 和 Fabric Meta 严格解析元数据；`JdkFabricExecutionTransport` 使用 HTTPS、禁止重定向并限制流式响应；下载器/校验器覆盖长度、SHA-1/SHA-256、ZIP/JAR 和符号链接安全；调用级工作区、不可变对象存储、artifact execution、provenance 校验和纯值 `FabricExecutionPlan` 已落地。`FabricMappingProvider` 通过 Fabric Meta 选择 stable Intermediary/Yarn，校验 `.sha256`、实际 Tiny/Tiny v2 namespace header，并输出 candidate/provenance/transformation path；现有锁 Schema 仍保持 `fixture://`，锁重放协议未变。该批次不含 tiny-remapper、真实 remap、compile/package、Minecraft 进程、正式 `loomBuild`、FR-24、FR-25 真实接线或真实公网验收。
  - api-model 10/10；engine 37 个套件、695/695；integration-tests 14 个套件、88/88。Checkstyle、Spotless、`validatePlugins`、`:engine:check` 和 TestKit 通过；安全扫描覆盖 23 个 Java 文件/2617 行，0 个 confirmed findings，原始 Markdown 与 HTML 扫描报告仅本地留存。
- FR-32 已完成并接入真实 compile/remap/package pipeline：`api-model` 提供编译/重映射请求与结果模型，Gradle 公共 Java Toolchains 选择 launcher，process-isolated Worker 内以 ToolProvider javac 编译，tiny-remapper 0.15.0 + mapping-io 0.7.1 仅在该 Worker 中执行真实 remap，package 结果经确定性重建后为 `VERIFIED`。默认 release 21；本机 Gradle Java Toolchains 已检测到 Eclipse Temurin JDK 21；`FabricRealPipelineTest` 使用 `compilerRelease=21`，并断言 `compile.jar` 的 `AllinMC-Compiler-Release` 与 `AllinMC-Compiler-Worker-Java-Feature` 均为 21。
  - api-model 10/10；engine 39 个套件、713/713；integration-tests 14 个套件、88/88；Checkstyle、Spotless、`validatePlugins` 和 TestKit 通过。FR-32 安全复扫覆盖 26 个 Java 文件/1565 行，0 个 confirmed findings，原始 Markdown 与 HTML 扫描报告仅本地留存。
- FR-33 发布编排已接入 opt-in Fabric 任务链：`FabricPublicationWorkflow` 消费 `VERIFIED` package，复用 FR-24、FR-25 engine 原语发布不可变 artifact、写入稳定 Fabric summary sidecar 并以不覆盖语义提交 `COMMITTED` 清单；严格摘要编解码、artifact/清单事实绑定、重复发布幂等、摘要/owner/输入冲突闭锁和 invocation 隔离均已覆盖。
  - FR-33 与真实 pipeline 的专项测试、全量 `test`、Checkstyle、Spotless、`validatePlugins` 和 TestKit 通过；配置缓存二次运行通过。全仓安全复扫零确认漏洞，原始 Markdown 与 HTML 扫描报告仅本地留存。
- FR-27 G0 与真实 remap 边界已完成：批准 tiny-remapper 0.15.0 + mapping-io 0.7.1，加入 Fabric Maven 受限仓库和 SHA-256 dependency verification；process-isolated Worker 已通过真实 Tiny v2 official -> named remap、非 class resource 保留、host/worker PID 分离、输入/映射/输出摘要和 `finish()` 生命周期测试。
  - 真实 remap 专项 1/1；engine 全量 40 个套件、722/722；integration-tests 全量 15 个套件、89/89；`validatePlugins`、Checkstyle、Spotless 和 TestKit 通过。安全扫描覆盖 11 个 Java 文件/2440 行，10 个候选均未确认，0 个 confirmed findings；原始 Markdown 与 HTML 扫描报告仅本地留存。
- FR-27 Fabric TaskProvider 固定任务链可发现，`fabricBuild` 默认关闭；显式启用控制执行而非注册，不改变 `loomBuildFixture`。
- FR-27 本地 preview 的 compile→remap→package→publish 链已完成受控验收，见[本地验收记录](docs/specs/fabric-target.md#813-fr-27-受控本地验收记录)。`COMMITTED` 仅证明构件发布；上述结果不覆盖正式来源模式或 Minecraft 运行。

- FR-27 [第一正式来源切片](docs/specs/fabric-target.md#814-fr-27-第一正式来源切片)已通过联网构件构建、离线回归、静态检查和安全复扫，未发版。显式 `real` 模式只读重放独立远程映射锁 v2，保留 `local` preview 和 v1 fixture 语义；未验证游戏运行，不更新 Fabric 支持声明。
- FR-27 [Source Overlay 正式链接线](docs/specs/fabric-target.md#815-fr-27-source-overlay-正式链接线)切片已通过专项、全量回归、静态检查和独立联网构件验收，未发版：合法启用 real 目标的空直接根复用 `loom.sources`；非空直接根优先且不调度 Overlay，默认关闭及既有直接根/preview 语义保持。复用解析规则和 manifest Schema，调用级物化选中视图，冲突在准备前阻断，单份 `fabric.mod.json` 不合并；贯通 compile digest header、包/FR-25 Fabric sidecar 的 `overlay:sha256:` 身份及正式 plan/inputKey。
  - 离线专项：`OverlaySelectedSourcesTest` 6/6、`SourceOverlayResolverTest` 7/7、TestKit 11/11（Overlay 3、standalone 2、正式来源边界 6），`validatePlugins` 通过，见[本切片历史验收记录](docs/specs/fabric-target.md#815-fr-27-source-overlay-正式链接线)，原始专项日志仅本地留存。历史红测 3 项（1 通过、2 失败）保留，不冒充最终结果。
  - 全量离线回归：`api-model` 10/10、`engine` 750/750、integration 107 项通过，另有 2 项仅联网用例按预期跳过，失败、错误均为 0；Checkstyle、Spotless、`validatePlugins` 通过。原始日志与计数仅本地留存；专项不重复相加，`api-model:test` 为 `UP-TO-DATE`，不宣称所有测试强制重跑。
  - 联网 `officialInputsApplySourceOverlay` 1/1：外层 `--offline` 只启动单个 opt-in TestKit，内层隔离联网、Isolated Projects 下首次保存 Configuration Cache，保留资源及单份元数据并发布 `COMMITTED`，原始日志与 JUnit XML 仅本地留存。配置缓存二次复用来自修改选中资源的离线 TestKit 双跑，不是联网二次运行。
  - §8.14 与上述 §8.15 接线计数均保留为历史阶段。原 L2 安全扫描覆盖 14 文件、35 候选，发现 `SEC-001` 中危可用性风险 1 项，当时待修，无高危，原始 Markdown 扫描报告在本机留存且保留不变。解析阶段在物化限额前整文件读取且无候选预算，大输入可能使构建/宿主失败；原扫描未修改源码，后续已修复结果见本日志“修复”段及 §8.15 的独立修复验收。不扩展运行时、其他 Loader、通用 `loomBuild`、Yarn、离线缓存复用、全生命周期验收或正式支持声明。

- 增加 FR-34 [Linux 服务端运行验证入口](docs/specs/fabric-target.md#816-fr-34-linux-服务端验证入口)：`loomFabricRunServer` 默认关闭，独立使用 Java 21，通过同次已发布模组、锁定映射、IPv4 回环就绪、模组初始化和受控退出生成运行报告。不改变 `loomBuildFabric`，不把合成验证当作真实 G7/G8 证据。
- FR-27 [Linux 服务端单目标实机验收](docs/specs/fabric-target.md#819-linux-服务端实机验收)通过：Minecraft `1.21.11` + Fabric Loader `0.20.1` 的同次真实运行验证就绪、回环连接、探针模组初始化及受控退出 `0`。G7 服务端、G8 单目标 Linux 技术门禁通过；尚未发版，不外推平台、客户端或其他目标。

- 增加 FR-35 [本地 Maven 候选门禁](docs/specs/fabric-target.md#820-fr-35-常驻-maven-候选与独立安装门禁)：同次严格 `validatePlugins` 保护四个发布坐标，六个 JAR 保留 MIT 许可；独立工程验证版本化 marker 安装和配置缓存复用。提供只读手动 Linux CI 路径，不视为托管 CI 已运行或正式发版。
- 增加 FR-34 [实机留档运行证据模板](docs/evidence/linux-server-smoke-template.md)（纯文档）：列清真实 G7 复跑需记录项（nonce、回环、stdin `stop` 退出码、模组 SHA-256 与发布对象一致性、运行时长、环境、EULA 授权确认、可复核产物落点），供授权实跑后填充；真实 G7 须用户本人 EULA 授权，CI 合成服务端只验证机制、不替代真实 G7。不新增运行证据，2026-11-21 那次实机原始证据仍由维护者本地留存。

### 变更

- 规格与登记结构语义化：45 份主规格重命名为纯能力名（如 `verified-artifacts.md`、`fabric-target.md`），去除 `fr-NN-*`、`phase-N-*` 与旧子编号前缀，FR 编号与文件的对应只由 [PRD §4](docs/PRD.md#4-功能需求fr) 主规格列维护；§4 保持一行一条的索引级表格、不设行级锚点，全文档不再手工埋设 `<a id>` 锚点（ADR-0006/0007 索引短锚点为例外保留）；规格反链与仓内 PRD 引用统一指向登记表一节（`#4-功能需求fr`），节引用使用标题 slug。纯文档变更，编号、交付状态、验收证据与规格正文不变。
- 统一文档物理格式与规格章节结构：新增 `.gitattributes` 行尾归一化，全部治理/规则/索引文档由 CRLF 转为 LF 并补齐结尾换行；45 份主规格的 `##` 章节归一为[规格模板六段](docs/specs/_template.md)，历史小节降级保留原文与标题；规格不再重复登记交付状态（真源仍为 [PRD §4](docs/PRD.md#4-功能需求fr)）；PRD §6 增加阶段验收索引、§7 承接阶段范围说明；ADR-0002–0005 增加格式说明注记，已接受决策正文不变。纯文档变更，不改变实现、验收结论或交付状态。
- 完成并通过验收 Phase 3 Source Overlay；Phase 4 映射、Minecraft/Loader 后端及后续构建能力仍未交付。
- 对齐文档治理：以 [PRD §4](docs/PRD.md#4-功能需求fr) 登记 FR 和交付状态，为每条 FR 对应唯一[主规格](docs/specs/README.md)，串联[阶段路线](docs/PRD.md#7-分期路线)与验收证据，并增加[本地文档一致性核对](CONTRIBUTING.md#文档一致性手动检查)。登记不构成实施授权，本次不改变实现或发布状态。
- 归档旧设计稿与代理提示，仍有效的契约保留在正式 SDD 文档，评审、交接和候选维护边界归入贡献指南，并补齐历史 ADR 导航；不改变实现、Schema、验证脚本、已接受决策或交付状态。
- FR-35 候选门禁改用 [Gradle Kotlin 组合构建](docs/adr/README.md#adr-0006)，统一同次严格发布、制品核验和独立安装；清理启用的脚本入口，将 Schema 和决策登记迁至正式位置。插件 API、坐标和版本不变；本地离线复验通过，托管 CI 未运行。
- FR-35 候选门禁完成本机干净环境冷启动实跑：在 committed 提交的 `git archive` 干净副本上按 `.github/workflows/candidate.yml` 四步序列验证预热、消费依赖预备、清单核对与五项发布守卫、离线候选生产与独立安装，候选仓产出 13 件版本化制品。此跑暴露并修复 junit-bom 校验缺口（见“修复”段）。环境为本机 Linux + GraalVM Java 17（非 CI 的 Temurin），真实 GitHub Actions 托管冷启动仍待首次运行，不作为发版证据。详见 [FR-35 规格](docs/specs/gradle-candidate-gate.md#5-验收标准)。

- 按 [ADR-0007](docs/adr/README.md#adr-0007)区分宿主路径、URI 与协议字面校验，为四份[随包 Schema](docs/API.md#随包-schema-的离线路径断言)离线注册必需路径词汇，并按职责整理内部实现包。Gradle 模块、公共 DSL／任务、公开 Java 类型及 v1/v2 wire 契约不变；注册探针通过，本轮端到端验收尚未完成。
- 跨平台证据回填与证据归档机制（纯文档）：`artifact-filesystem` 跨平台 CI 自提交 `b4225cd`（PR#1）起已在 ubuntu/windows/macos 实跑核心专项（对象发布、清单 codec/schema、finalize/幂等/冲突、classify 四分类、abandon 隔离、清理失败、双 JVM 竞争、穿系统符号链接根）并通过；同步更正 artifact-publication/invocation-recovery/artifact-engine 中滞后的"NTFS/APFS 待实测"表述。中断恢复（C3）与 32 JVM 压力仍仅 Linux 实证、映射锁跨平台语义未纳入矩阵，未据此标记 FR-24/FR-25/Phase 7 跨平台通过。新建 [docs/evidence](docs/evidence/README.md) 归档索引，登记[跨平台矩阵证据摘要](docs/evidence/cross-platform-artifact-filesystem.md)、[fabric-real-build 联网构建摘要](docs/evidence/fabric-real-build-online.md)（run 47555520908）与 [Windows/macOS 跳过清单](docs/evidence/windows-macos-skip-inventory.md)；原始 CI 日志导出属联网待办。纯文档变更，不新增运行证据或交付状态。
- FR-45 发行范围标注（纯文档）：FR-45 因证据等级最低（隔离替代证据、标准门禁与真实 WCPE 原件命中均未验，真实命中需联网）**不纳入 0.1.0 发行范围，推至 0.1.0 之后**；在补齐待验并按 [release-gates](docs/specs/release-gates.md) 取得实测与审批证据前不登记已交付。仅明确发行排期边界，状态仍为"开发中、未发版"，不改变实现、验收结论或其他 FR 范围。

#### Phase 6 本地离线汇总验收

- 2026-11-19 使用 Gradle 9.9.1、Java 17.0.9，以当时的仓库实现复跑 FR-20、FR-21、FR-22，汇总验收通过，未发版。以上单项结果保留为历史记录；FR-08 正式状态仍为“开发中”。
- 专项 16 个 JUnit 套件、471/471（`engine` 411、TestKit 60）。按用例分组：A 106、B 当前回归 100（含 C 新增的 5 项节点状态单测）、C 专享 31、Phase 5 计划黄金与回归 234。全仓 41 个 JUnit 套件、659/659（`api-model` 10、`engine` 561、TestKit 88），已包含专项，不再相加。专项和全仓均无失败、错误或跳过。
- 全仓 42/42 个可执行任务均实际执行，Checkstyle、Spotless、`validatePlugins` 通过。独立黄金计划正文字节与摘要校验通过；`engine` JAR 中三份 Schema 与源文件逐字节一致，实测插件标记 `cn.allinmc.loom` 指向已编译的 `cn.allinmc.loom.gradle.AllinMcLoomPlugin`。
- TestKit 在 Isolated Projects 下实际执行双子项目的 `loomBuildFixture`，验证了配置缓存首存、次用及各项目独立的 Worker 配额；同目录的两个独立调用实证可并发，故障互不串扰。主仓 `help` 的首存、次用仅作补充，不替代实际任务证据。
- 验收限于本地离线 `unverified` fixture，不证明真实 Minecraft/Loader 后端或工具链受支持，不验收真实构件或公共执行报告，也不授权启动 Phase 7。复跑见[维护门禁](CONTRIBUTING.md#phase-6-本地离线汇总门禁)。

### 修复

- 修复根 `gradle/verification-metadata.xml` 中 `org.junit:junit-bom:5.14.2` 漏登 `.module` 摘要（仅登 `.pom`）的依赖校验缺口。该依赖由 `kotlin-dsl` 预编译脚本 classpath 传递引入，仅干净机器首次构建才走此下载路径，本地缓存齐全时不触发；任何新机器或 CI 首次 strict 构建本必失败。已按 Maven Central 官方字节补登，由候选门禁本机冷启动实跑暴露并验证。
- 为正式官方 HTTPS 传输增加单次同地址 I/O 重发及受控诊断，解决 Linux 实机前置构件传输失败；不放宽来源、TLS、预算或校验，不输出完整请求路径。
- 修复 FR-34 正式服务端下载误用 16 MiB 默认 HTTP 上限的问题；与正式构建共用有界传输并在 Linux 上复验真实 Mojang 服务端归档，不绕过 EULA 守卫、不宣称实机运行通过。
- 修复 FR-27 使用未替换依赖的真实 Gradle 消费项目时 tiny-remapper 外置依赖变体与 shaded 变体选择冲突；`fabricToolchain` 使用 Gradle 公共属性选择外置依赖变体，不改变版本、任务边界或锁协议。

- 修复正式 remap 归档的跨时刻摘要漂移：在调用独占 raw/staged JAR 中按原名排序、固定零时间戳和 DEFLATED 级别重写，保留 manifest/类/资源内容，有界校验长度与 CRC；只对关闭后的实际归档计算 SHA-256/长度。不改 preview/probe、直接源根选择、任务、DSL、协议或 ADR。细化合同见 [Phase 8 §8.15](docs/specs/fabric-target.md#815-fr-27-source-overlay-正式链接线)。
  - 同命令固定合成准备字节、顺序跨 ZIP 时间粒度，旧实现 1 项测试在 remap/package 两处摘要断言失败，修复后 1/1 通过，无跳过，两个工作区均 `COMMITTED` 且配置缓存复用。证据见[归档确定性修复验收记录](docs/specs/fabric-target.md#正式-remap-归档跨时刻确定性修复)，原始红绿日志与对应 XML 仅本地留存；历史 13/14 专项失败继续保留，不拿新窄测替代。
  - 离线专项 24/24（正式 Overlay 7、standalone 2、正式来源守门 6、正式输入 Worker 7、原 remap probe 1、local preview 1），无失败、错误或跳过，`validatePlugins` 实际执行通过；原始专项日志与 JUnit XML 仅本地留存。限定变更的只读防御复核无阻断，不是整仓审计，也不将原 move 宣称为可移植原子发布。
  - 全量离线 `--rerun-tasks` 执行 42/42 个 Gradle 动作，`BUILD SUCCESSFUL`：878 项通过（`api-model` 10、`engine` 757、integration 111），2 项原联网 opt-in 按预期跳过，无失败或错误；专项 24 项已包含，不重复相加。Checkstyle Main/Test、Spotless、`validatePlugins` 均通过。原始日志、计数与命令汇总仅本地留存。
  - 本轮不联网、不运行 Minecraft、不发版或提交；本机同工具链的合成输入证据不外推为跨平台压缩器可重复、公网复跑、离线构件复用或正式 Fabric 支持。

- 修复 `SEC-001` 源覆盖解析可用性风险：在物化之前为解析动作增加跨根资源预算及固定缓冲流式 SHA-256，保留路径/普通文件校验、选中项与 shadowed 摘要及 canonical manifest 身份；不新增 DSL、协议字段或 ADR。预算详细真源见 [Phase 3 §3.3–§3.4](docs/specs/source-overlay.md#33-解析算法)，集中证据见 [Phase 8 §8.15](docs/specs/fabric-target.md#815-fr-27-source-overlay-正式链接线)。
  - 窄测旧实现 14 项中 5 项政策断言红，修复后 14/14 通过，无跳过，合法输入固定 canonical SHA-256 始终通过；专项 31/31（解析 14、物化 6、TestKit 11），项目隔离和配置缓存首存/复用保持。
  - 全量离线 `--rerun-tasks` 执行 42/42 个 Gradle 动作：874 项通过（`api-model` 10、`engine` 757、integration 107）、2 项仅联网 opt-in 按预期跳过，无失败或错误；专项已包含，不重复相加。Checkstyle、Spotless、`validatePlugins` 通过。原始日志与计数仅本地留存。
  - 同范围 L2 独立只读复扫：14 文件、3229 行、35 候选，历史中危 `SEC-001` 已修复，本次范围没有未修复的确认问题；原始 Markdown 与 HTML 扫描报告仅本地留存，不宣称整仓安全全绿。
  - 本轮未联网、未运行 Minecraft、未发版或提交；先前联网 1/1 不算本轮复跑。预算只约束解析动作，不覆盖 Gradle `@InputFiles` 指纹，不构成离线构件复用或执行沙箱承诺。

- 修复 FR-17 在后端可选且未提供时构造目标身份或解析结果抛异常的问题；显式要求后端或其能力时仍跳过目标并报告原诊断码。

- 修复 Phase 3 FQCN 路径推导、结构化 Overlay 异常、固定层顺序、资源策略、声明过滤和缺失源根执行期诊断。

### 移除

- 无。

> 发版时把“未发布版本”段切成 `## [X.Y.Z] - YYYY-MM-DD`，再新建空的“未发布版本”段。
