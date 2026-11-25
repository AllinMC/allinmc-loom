<a id="fr-10bfabric-12111-首个真实现代目标"></a>

# FR-27：Fabric 1.21.11 首个真实现代目标

> 主需求：[FR-27](../PRD.md#fr-27)
>
> 状态：开发中，未发版。正式构件、Linux 单目标实机服务端和本地 Maven 候选分别有证据；三者不互相替代，不构成正式 Fabric 支持。P2 / Phase 8 · 上位规格：[FR-10 后端与首个目标](fr-10-backends-first-target.md) · 前置：[FR-26](phase-8-backend-spi.md)、[FR-24](phase-7-artifact-publication.md)、[FR-25](phase-7-invocation-recovery.md)。

第二阶段独立规格：[FR-28 来源审查](fr-10b-2a-source-approval.md)、[FR-29 元数据](fr-10b-2b-metadata.md)、[FR-30 输入字节](fr-10b-2c-verified-artifacts.md)、[FR-31 正式映射](fr-10b-2d-official-mappings.md)、[FR-32 编译／重映射／打包](fr-10b-2e-compile-remap-package.md)、[FR-33 最终构件与清单](fr-10b-2f-artifact-commit.md)、[FR-34 Linux 服务端](fr-10b-2g-linux-server-smoke.md)、[FR-35 Maven 候选](fr-10b-2h-gradle-candidate-gate.md)。本篇保留详细历史、合同和各次验收。

独立待批准规格：[FR-36 锁定正式输入离线复用](fr-10b-3-locked-offline-reuse.md)（执行仍阻塞）、[FR-37 真实客户端 smoke](fr-10b-4-client-smoke.md)（未验证）；仅登记计划，不改变现行在线边界或启动后续实施。

## 1. 目标与边界

FR-27 将 FR-26 的纯值 backend 契约连接到一个真实、可验证的现代 Fabric 目标，正式构件与 Linux 服务端验收固定为：

- Minecraft `1.21.11`，官方 release；
- Fabric Loader `0.20.1`，Fabric Meta 标记 stable；
- Fabric Intermediary `1.21.11`，Fabric Meta 标记 stable；
- Minecraft 官方 runtime Java `21`；
- 正式构件仅 `official → intermediary`，由独立 v2 锁与实际映射字节确定。Yarn/named 只见于早期候选或受控测试，不属于正式编译视图。

本 FR 的完整目标仍必须同时证明“真实元数据和工具链可用”与“构件输出可复验”，但第一阶段只建立离线 fixture 边界，不因此声明其他 Minecraft 版本、Fabric Loader 版本、Forge/NeoForge 或历史目标受支持。

### 第一阶段已完成

- 建立官方 Minecraft 与 Fabric Meta 的离线 fixture 元数据模型和严格解析：校验未知字段、精确版本、release 类型、`releaseTime`、HTTP(S) artifact URL、大小、SHA-1、provenance digest、Loader stable 标记、Intermediary 坐标及 launcher 主类/库绑定。
- 锁定并验证 fixture 目标身份为 Minecraft `1.21.11`、Fabric Loader `0.20.1`、Intermediary `1.21.11`；拒绝 `latest`、版本漂移、占位 Intermediary 和不稳定 Loader。
- 验证 Java host/compiler/worker/runtime 四角色输入，编译、worker、runtime 不低于 Java 21；生成稳定的 typed steps、remap decision、映射 provider/checksum/版本/命名空间绑定及逻辑诊断。
- 以 `FIXTURE_ONLY` 表示 fixture 解析成功且保持 `UNVERIFIED`；成功结果不提交 `COMMITTED` 清单、不返回构件，失败结果为 `FAILED` 且同样不提交清单或构件。

<a id="2b2d-已完成的执行边界"></a>

### FR-29–FR-31 已完成的执行边界

以下保留早期受控 engine 路径；正式来源接线与独立 v2 锁见 [§8.14](#814-fr-27-第一正式来源切片)，不能用这些记录把 v1 扩展为网络锁。

- **FR-29 元数据**：`FabricExecutionMetadataLoader` 通过注入式 transport 获取 Mojang manifest、精确 version JSON 和 Fabric Meta，执行期严格校验版本、release、Java 21、Loader/Intermediary、artifact URL/长度/SHA-1、provenance digest 和字段边界；`JdkFabricExecutionTransport` 使用 HTTPS、禁止重定向并限制流式响应。
- **FR-30 构件**：`FabricInvocationWorkspace`、`FabricImmutableObjectStore`、`FabricArtifactDownloader`、`FabricArtifactVerifier` 和 `FabricArtifactExecution` 提供调用/目标唯一工作区与不可覆盖对象语义，校验长度、SHA-1/SHA-256、ZIP/JAR 和符号链接；`FabricProvenanceRecord`/verifier 绑定声明与实际来源证据。
- **FR-31 映射事实校验**：`FabricMappingProvider` 通过 Fabric Meta v2 选择 stable Intermediary/Yarn，构造受控 Maven URL，校验 `.sha256` sidecar、实际 Tiny/Tiny v2 namespace header，并输出 candidate、provenance 和 transformation path；`MappingResolver` 增加实际 header 校验。锁 Schema 仍保持 `fixture://`，锁重放协议不变。
- 这些是 engine 内部、注入式 transport 边界；真实 mapping-io/tiny-remapper 只在 Gradle process-isolated Worker 中执行，不进入 engine implementation 或公共 DSL。

### 已验证范围与剩余边界

- [§8.14](#814-fr-27-第一正式来源切片) 已验证单一目标的联网构件构建；Source Overlay 接线与独立联网构件复验见 [§8.15](#815-fr-27-source-overlay-正式链接线)。
- [§8.19](#819-linux-服务端实机验收) 已通过 Minecraft `1.21.11` + Fabric Loader `0.20.1` 的 Linux 服务端实机 smoke（G7）及单目标技术门禁（G8）。客户端、Windows/macOS 不外推；Yarn/named、离线复用、通用 `loomBuild`、其他目标和 Loader 不纳入本轮。尚未发版或变更正式支持声明，不因此启动 FR-11。

### 明确不做

- 不接 Forge、NeoForge、Legacy 或第二个 Fabric 版本；
- 不在 Gradle 配置阶段请求官方游戏或映射来源，或解压、反编译、重映射构件、启动 Minecraft；工具依赖解析边界见 §8.14；
- 不 fork Fabric Loom/ForgeGradle，不从相关项目复制未审查代码；
- 不实现自有 remapper/decompiler；兼容库必须经过许可证、公开 API 和 checksum 审查；
- 不把 fixture backend 成功、元数据下载成功或编译成功单独视为稳定目标交付；
- 不把客户端 smoke 的成功外推为专用服务器支持，二者必须分别声明。

## 2. 第二阶段真实执行期边界与后续规格

本节描述最初以受控输入验证的 FR-29–FR-31 engine 执行边界；联网接线与验收见 [§8.14](#814-fr-27-第一正式来源切片)。

### 2.1 Minecraft 官方元数据

执行边界读取官方 version manifest 和 `1.21.11` version JSON，验证：

- version ID、release 类型、发布时间和官方 version JSON 摘要；
- client/server 下载坐标、URL、大小和 SHA-1；
- `javaVersion.majorVersion = 21`；
- 主类、库列表、平台规则、JVM 参数和 natives 选择规则；
- 任何下载结果先写调用级唯一工作区，关闭后按声明摘要/长度复验，再交给 FR-24 发布；
- provenance 记录来源 URI、声明摘要、实际摘要、抓取/验证阶段和稳定逻辑字段，不把机器绝对路径或随机调用 ID 写入可复用身份。

官方元数据无法读取、摘要不匹配、版本 ID/Java 要求矛盾时，目标必须稳定失败，不回退到“latest”、本地任意文件或未验证版本。

### 2.2 Fabric Meta 元数据

执行边界读取 Fabric Meta 对 `1.21.11` 的 Loader 列表，必须精确绑定：

- `net.fabricmc:fabric-loader:0.20.1`；
- Loader stable 标记；
- `net.fabricmc:intermediary:1.21.11`；
- launcher metadata 中的 libraries、主类和 Java/平台信息；
- 每个声明 artifact 的来源、大小和 checksum；
- Fabric Meta 结果与请求的 Minecraft/Loader 目标完全匹配。

Meta 返回无稳定 Loader、Intermediary 为占位值、版本漂移或来源/摘要不可验证时，目标不可进入真实构建。

## 3. Backend 与工具链接线

### 3.1 Fabric backend

实现独立的 Fabric backend，不修改 FR-26 fixture resolver 的纯值语义。backend 显式提供：

- backend ID/profile version；
- 支持目标 `(minecraft=1.21.11, loader=fabric, loaderVersion=0.20.1)`；
- `CLIENT_RUN`、`SERVER_RUN`、`REMAP`、`SOURCE_NAMESPACE`、`METADATA_VALIDATION` 等能力的真实证据；
- Java 四角色：Gradle host、compiler、worker、runtime；runtime 必须满足官方 Java 21；
- remap decision：由实际 mappings/命名空间证据决定，不由版本字符串猜测；
- typed steps：metadata → game artifact → mappings → source/overlay → compile → remap（若 required）→ package → 清单/构件发布 → 可选 client/server smoke。

backend 不返回任意 shell 命令，不携带 Gradle Project/Task，不在配置阶段执行步骤。

### 3.2 Java 与进程边界

- Gradle host 继续使用项目当前验证基线；
- compiler/worker/runtime 按真实目标要求显式选择并记录；compiler 使用 Gradle 公共 `JavaToolchainService`/`JavaLauncher`，Worker 使用 `processIsolation()`，并在 Worker 内通过 `ToolProvider` 获取 javac；
- compiler 默认 release 为 21；本机 Gradle Java Toolchains 已检测到 Eclipse Temurin JDK 21，`FabricRealPipelineTest` 已使用 `compilerRelease=21` 并通过产物属性断言；Minecraft runtime 仍要求 Java 21，缺少 Java 21 时返回稳定 `AICL-BACKEND-TOOLCHAIN-MISSING`/目标诊断；
- 外部进程参数使用结构化参数模型和允许列表，不把用户输入拼成 shell 命令；
- 每个目标调用拥有独立工作区、日志和输出，禁止共享临时路径或全局锁。

## 4. 映射与编译/重映射

### 4.1 映射选择

- 复用现有 Mapping Provider/lock 契约，新增真实 Fabric-compatible provider 或兼容适配层；
- Provider 必须返回 source/target namespace、版本、来源 URI、实际文件摘要、转换路径和能力；
- 必须读取实际映射字节并验证 SHA-256；声明摘要不足以通过；
- 自动选择必须可解释并可写入项目锁；普通任务不得静默更新锁；
- 映射 provider/checksum/许可证/API 未完成审查前，FR-27 不进入真实实现。

### 4.2 编译与 remap

- 第一正式来源切片以显式 `sourceRoots` 为输入；后续 Source Overlay 接线按 §8.15 的独立合同与门禁推进，非空直接源根保持优先；
- 编译器身份、版本、Java release、classpath、processor、参数和映射身份进入输入键/清单；
- 只有 backend 能力和 mappings 明确要求时才执行 remap；不需要 remap 时必须有可验证证据并跳过该步；
- 编译、remap、package 的每一步使用独立工作区/typed step 输出，不覆盖既有对象；compiler 通过公共 Java Toolchains 选择 `JavaLauncher`，并在 process-isolated Worker 内执行 `ToolProvider` javac；
- package 成功后进入 FR-33 workflow，由 FR-24、FR-25 发布不可变 artifact 并提交 `COMMITTED` 清单；任何失败不得产生成功清单，已发布不可变对象不得被删除或覆盖。

## 5. 构件、清单与任务适配

FR-27 只在执行边界调用 FR-24、FR-25 engine API：

1. 任务执行阶段解析/校验官方元数据；
2. 生成或获取独立输入工作区内容；
3. 关闭并校验 JAR/映射/游戏 artifact；
4. 通过 `ArtifactPublisher` 共享优先/私有降级发布最终构件；
5. 通过 `ArtifactManifestPublisher` 发布 `VERIFIED` → `COMMITTED` 清单；
6. 记录 backend/toolchain/mapping/provenance 和结果摘要；
7. Gradle 输出只引用当前调用可追溯的稳定结果，不把共享对象路径伪装成普通 `@OutputFile`。

Gradle 接线使用 `TaskProvider`、托管属性、Worker API 和 Java Toolchains；任务配置阶段不访问真实元数据或构件。Fabric 固定任务可发现，`enabled` 控制执行而非注册，`loomBuildFixture` 保持不变。正式来源模式见 [§8.14](#814-fr-27-第一正式来源切片)。

## 6. Client/server smoke

至少选择一种真实运行验收，并明确声明范围：

- **Client smoke**：Java 21、Fabric Loader、官方 client artifact、运行入口、受控游戏目录和最小模组/启动探针；需要图形环境时必须使用真实 CI runner/受控 headless 方案并记录限制；
- **Server smoke**：Java 21、官方 server artifact、Fabric Loader server main class、受控端口/游戏目录和启动后健康信号；不把 client 通过当作 server 通过。

若只能完成其中一种，另一种必须标记未验证，不得更新为稳定支持。

## 7. 错误与报告

第一阶段已验证元数据、目标、Java 工具链、映射绑定、typed steps 和结果隔离的稳定逻辑诊断；完整真实执行仍需新增或复用以下诊断：

- 官方 Minecraft/Fabric 元数据缺失、来源或摘要失配；
- Loader/Intermediary 不匹配或不稳定；
- Java 21/toolchain 缺失；
- 映射 provider/版本/checksum/许可证/API 不可验证；
- remap 决策冲突；
- 编译、重映射、package、smoke 失败；
- 构件/清单发布失败或对象冲突。

诊断只输出稳定 code、逻辑 fieldPath、目标身份、来源身份和中文解释；不得写入绝对路径、PID、token、秘密或完整命令行。

## 8. 验收矩阵

### 8.1 纯/离线边界

- 第一阶段已通过 Fabric fixture 目标匹配、Java 四角色、remap、typed steps、映射绑定和 `FIXTURE_ONLY`/`FAILED` 隔离测试；
- 元数据 fixture 的严格字段、URL、`releaseTime`、provenance digest、Loader/Intermediary 绑定正反例通过；
- FR-29–FR-31 的实际字节、来源、Tiny/Tiny v2 namespace header 和锁 Schema 事实校验已在 engine 的注入式 transport/本地可控输入边界实现；这不是真实公网验收或完整映射转换；
- 已接入正式 Gradle/TestKit 任务并完成 Configuration Cache/Isolated Projects 执行期验收：外层与 TestKit 内层均通过首次保存、二次复用；一次无效命令组合 `Isolated Projects + --no-configuration-cache` 被 Gradle 正确拒绝。

### 8.2 真实 Linux 目标

- 运行真实官方元数据解析和 artifact checksum 验证；
- 使用 Java 21 runtime 完成真实 compile/package/remap decision；
- 最终 JAR 结构、摘要、Loader 元数据和 FR-25 `COMMITTED` 清单通过；
- 至少一个 client/server smoke 通过，并保留日志、退出码、版本、摘要和 provenance；
- 失败目标不产生成功清单，其他独立目标不被污染。

### 8.3 其他平台与目标

Windows/macOS、Forge/NeoForge、其他 Fabric/Minecraft 版本和另一种 smoke 类型没有真实证据前保持待补，不得声明支持。

## 8.4 第二阶段 FR 拆解与后续门禁

下列条目保留 FR-28–FR-35 的职责拆分；FR-29–FR-33 的原始受控验收与第一正式来源切片的联网构件验收分别记录，Minecraft 运行、其他 Loader、通用 `loomBuild` 和最终支持声明不在该切片内：

- **FR-28 来源、Provider 与许可证门禁**：锁定官方/Fabric Meta 来源、真实映射 provider、兼容库版本、许可证、公开 API、provenance 和实际 checksum 责任；未通过审查不得进入真实执行路径。
- **FR-29 执行期元数据获取与校验**：已在 engine 实现。`FabricExecutionMetadataLoader` 通过 `FabricExecutionTransport` 获取 Mojang manifest、精确 version JSON 和 Fabric Meta，严格验证版本、release、Java 21、Loader/Intermediary、artifact URL/长度/SHA-1、provenance digest 和字段边界；`JdkFabricExecutionTransport` 仅允许受控 HTTPS、禁止重定向并限制流式响应。该边界由 §8.14 的正式准备任务在执行期调用。
- **FR-30 调用级下载、缓存与实际字节验证**：早期 engine 边界验证调用／目标唯一工作区、实际字节与受控对象保存；正式准备仍使用调用私有输入，不启用官方输入共享缓存。此守卫不是 FR-33 的 FR-24 最终模组发布，也不是正式输入离线复用。详见 [FR-30](fr-10b-2c-verified-artifacts.md)与 [§8.14](#814-fr-27-第一正式来源切片)。
- **FR-31 真实映射解析、锁重放与 remap 决策**：早期 provider 事实校验不改 `fixture://` v1；现行正式 `official → intermediary` 独立使用 v2，不迁移、不回退。批准的 tiny-remapper 0.15.0 + mapping-io 0.7.1 只在 process-isolated Worker 中加载。详见 [FR-31](fr-10b-2d-official-mappings.md)与 [§8.14](#814-fr-27-第一正式来源切片)。
- **FR-32 编译、重映射与打包**：已接入 Java Toolchains、`JavaToolchainService`/`JavaLauncher`、Worker API 和结构化进程参数，分离 host/compiler/worker/runtime；Worker 内使用 `ToolProvider` javac，默认 release 21。本机已检测到 Eclipse Temurin JDK 21，`FabricRealPipelineTest` 使用 `compilerRelease=21` 并断言 `compile.jar` 的 `AllinMC-Compiler-Release` 与 `AllinMC-Compiler-Worker-Java-Feature` 均为 21。源覆盖和每一步输出均为显式输入/产物。
- **FR-33 不可变构件与调用清单发布**：已通过 FR-24、FR-25 原语执行 `VERIFIED -> COMMITTED`，记录目标、工具链、映射、provenance、输入和结果事实；稳定 Fabric 摘要以当前 invocation/target 下的 sidecar 保存。opt-in 正式任务链已复用该 workflow，失败不产生成功清单。
- **FR-34 真实 client/server smoke**：原门禁要求至少一种；现有 [FR-34](fr-10b-2g-linux-server-smoke.md)仅登记精确目标的 Linux server G7/G8 本地实测，[客户端](fr-10b-4-client-smoke.md) 另立计划，未验证。
- **FR-35 Gradle 接线与发布门禁**：用公共 Gradle API 验证固定任务、缓存与项目隔离；[常驻 Maven 候选](fr-10b-2h-gradle-candidate-gate.md) 已本机通过，托管只配置、未运行，不是正式发布。

### 8.5 第二阶段验收矩阵（草案）

| 门禁 | 必须证明 | 最小证据 | 未通过行为 |
|---|---|---|---|
| G0 来源与许可证 | Provider、工具库、来源、公开 API、许可证和 checksum 责任可审查 | 审查记录、版本/修订、许可证、来源 URI、API 证据 | 保持未授权，不进入真实实现 |
| G1 配置边界 | 配置阶段不请求官方游戏或映射来源、不启动进程、不读大型真实输入；Gradle 工具依赖解析边界见 §8.14 | TestKit 配置缓存首跑/复用、Isolated Projects 和受控网络/进程探针 | 配置任务失败，不发布执行产物 |
| G2 元数据 | 精确目标、release、Java 21、Loader/Intermediary、URL/长度/摘要和 provenance 正确 | 原始响应摘要、实际摘要、解析报告、正反例 | 稳定元数据诊断；不回退、不发布 |
| G3 构件字节 | 实际下载字节与声明长度、SHA-1/SHA-256、JAR 结构一致 | 调用工作区清单、摘要日志、损坏/截断/并发测试 | 构件校验诊断；无 COMMITTED |
| G4 映射锁 | Provider/version/namespace/实际 SHA-256/转换链可重放 | 锁文件、实际映射字节、漂移/缺锁/显式更新测试 | 映射诊断；普通任务不改锁 |
| G5 编译重映射 | 四角色工具链、源覆盖、结构化参数和 typed steps 正确 | 编译/JAR/映射输入输出摘要、失败注入 | 编译/重映射诊断；不发布 |
| G6 发布 | VERIFIED -> COMMITTED、不可覆盖、失败隔离、调用清单完整 | FR-24、FR-25 清单、对象摘要、同/异目标并发与恢复测试 | 发布诊断；保留失败状态 |
| G7 Smoke | 至少一种真实 client/server smoke 有独立健康证据 | Java/Loader/artifact 身份、退出码、日志、健康信号 | 未通过不得声明该类型支持 |
| G8 Gradle 与支持声明 | 正式任务、配置缓存、项目隔离、回归与 Linux 真实目标全部通过 | Gradle 输出、缓存复用、双项目/并发报告、全量回归 | 保持开发中，不进入发版 |

G0-G8 全部通过、至少一种 G7 smoke 有真实证据、失败隔离和并发门禁通过，并完成 PRD/API/架构/CHANGELOG 同步后，才可进入真实支持发布评审。未验证的另一种 smoke、Windows/macOS、其他 Minecraft/Loader 继续保持待补。

<a id="86-fr-10b-2a-来源审查结论截至-2026-11-20"></a>

### 8.6 FR-28 来源审查结论（截至 2026-11-20）

- **官方 Minecraft 来源**：执行期使用 Mojang `version_manifest_v2.json` 及其版本条目 `url` 指向的 version JSON；下载主机、URL、长度和 SHA-1 以响应字段为准，不硬编码单一主机，不从 `latest` 推导目标。
- **Fabric Meta**：使用官方 `fabric-meta` API 的版本、Intermediary、Yarn、Loader 和 launcher profile 查询端点；`1.21.11 + 0.20.1` 已获得候选组合证据，但执行期仍必须重新读取 stable 标记、launcherMeta、libraries 和实际摘要。
- **当前来源/解析链**：Intermediary 与 Yarn 作为官方命名空间数据源，mapping-io 作为 Apache-2.0 格式解析/转换与 namespace 校验候选；具体 Yarn build 和映射构件仍需执行期通过 Meta/Maven 与实际字节锁定。
- **真实 remap 候选与门禁结论**：已批准 tiny-remapper 0.15.0 + mapping-io 0.7.1 官方构建组合；tiny-remapper LGPL-3.0 的通知、源码/重新链接责任和执行期隔离边界已记录。真实依赖只进入 process-isolated Worker classpath，不进入 engine implementation 或公共插件 API；正式发布物、EULA/Usage Guidelines 和完整分发责任仍需后续门禁。
- **已锁定的门禁**：真实实现前必须记录来源 URI、版本/修订、许可证、公开 API、source/target namespace、转换链、实际 SHA-256 责任和合规边界；未通过门禁不得进入执行期下载。
- **FR-29–FR-31 已完成的受控验证**：已在注入式 transport/本地可控输入边界验证动态 URL、声明/实际摘要、Java 21、Fabric Meta stable 组合、Intermediary/Yarn 实际 Tiny 字节、namespace header 和旁车 checksum；这不等于真实公网验收，也不替代 provider 许可证/API 门禁。
- **后续发布门禁**：正式分发前仍需复核 EULA/Usage Guidelines 与分发责任。已选官方来源与 `official → intermediary` 的联网构建证据见 §8.14，不外推到其他 provider 或命名空间。

详细来源记录与候选表由维护者以 2026-11-20 审查记录在本地留存。该批来源审查是实施门禁，不单独证明重映射、运行或分发；后续真实执行证据按各切片分别登记。

<a id="87-fr-10b-2e-编译重映射与打包规格已接入受控真实-pipeline"></a>

## 8.7 FR-32 编译、重映射与打包规格（已接入受控真实 pipeline）

FR-32 已从纯值 contract 推进到 opt-in 的真实 compile/remap/package pipeline：任务通过 Gradle 公共 `JavaToolchainService`/`JavaLauncher` 选择 compiler launcher，使用 `processIsolation()` 提交 Worker，Worker 内通过 `ToolProvider` 获取 javac；默认 release 为 21。本机 Gradle Java Toolchains 已检测到 Eclipse Temurin JDK 21；`FabricRealPipelineTest` 已切到 `compilerRelease=21`，并断言 `compile.jar` 的 `AllinMC-Compiler-Release` 与 `AllinMC-Compiler-Worker-Java-Feature` 均为 21。FR-32 仍不启动 Minecraft 进程、不接其他 Loader 或通用 `loomBuild`。

- **A. 编译输入身份与工具链选择**：绑定 Overlay manifest digest、game/dependency artifact、mapping provider/version/source/target namespace/实际 SHA-256、compiler/worker/runtime Java、release、classpath、processor 和参数白名单；canonical identity 不写机器路径、PID、时间、调用 ID 或 Gradle 对象。
- **B. Worker 编译执行适配**：任务验证托管输入、派生调用/目标工作区并提交一次 WorkAction；Worker 只接收不可变请求、前置摘要和绑定路径，在 process-isolated JVM 内以 `ToolProvider` javac 编译并记录 Java identity。
- **C. Remap adapter 契约与许可证门禁**：使用批准的 tiny-remapper 0.15.0 + mapping-io 0.7.1；`IMappingProvider` 适配 official -> named Tiny v2、输入/输出摘要和 `finish()` 生命周期。真实库仅进入 process-isolated Worker classpath，`NOT_REQUIRED` 只能由实际 namespace facts 证明。
- **D. 确定性 JAR package**：输入来自 compile/remap 输出、Overlay/resource 结果和 loader metadata；entry 路径、排序、manifest、时间戳/压缩策略固定，关闭后验证 JAR 中央目录、manifest、长度和 SHA-256，拒绝 Zip Slip、重复 entry、符号链接和不可复验输出。
- **E. 失败隔离与 FR-33 发布**：编译、remap、package 失败只阻断实际依赖后继，独立目标继续；成功 package 产出 `VERIFIED` 候选并交给 FR-33 workflow，成功发布后提交 `COMMITTED` 清单。

<a id="871-2e-已实现的-contract-与正式任务边界"></a>

### 8.7.1 FR-32 已实现的 contract 与正式任务边界

- `api-model` 已提供 `FabricCompileRequest`、`FabricRemapRequest`、`FabricRemapResult` 等不可变纯值模型；canonical identity 只绑定 Overlay、游戏/依赖构件、mapping facts、四角色工具链、release、classpath、processor 和编译参数，不把机器路径、PID、时间、调用 ID 或 Gradle 对象纳入可复用身份。
- `FabricCompileWorkAction` 使用 Gradle 公共 `JavaToolchainService`/`JavaLauncher` 选择 compiler launcher，在 process-isolated Worker 内通过 `ToolProvider` javac 编译并输出确定性摘要；默认 release 21，`FabricRealPipelineTest` 已使用 `compilerRelease=21`，并断言 `compile.jar` 的 `AllinMC-Compiler-Release` 与 `AllinMC-Compiler-Worker-Java-Feature` 均为 21。
- `FabricRemapEngine` 根据 `FabricNamespaceFacts.sameNamespace()` 决定 `NOT_REQUIRED` 或 `REQUIRED`，拒绝声明决策与实际 namespace facts 冲突；`FabricRemapWorkAction` 仅在 process-isolated Worker 中使用 tiny-remapper 0.15.0 + mapping-io 0.7.1，记录输入/映射/输出摘要和 Java/工具身份。
- `FabricPackageRequest`、`FabricPackageContract`、`FabricPackageVerifier`、`FabricPackageResult`、`FabricPackageStatus`、`FabricPackageFailure` 和 `FabricPackageException` 提供确定性 JAR package 边界：entry 排序、固定 manifest、固定时间戳、DEFLATED 压缩、关闭后长度/结构/SHA-256 复验，以及重复 entry、路径非法和符号链接拒绝。
- package 成功结果固定为 `VERIFIED`，候选对象按内容摘要不覆盖发布；`FabricPublicationWorkflow` 复用 FR-24、FR-25，成功提交 `COMMITTED`，失败只清理当前 staging 并返回稳定 code/fieldPath。
- 既有固定链与启用边界见 [§8.12](#812-opt-in-fabric-taskprovider-本地任务链既有-preview)；`loomBuildFixture` 不变。

<a id="88-2e-红测计划与已完成项"></a>

### 8.8 FR-32 红测计划与已完成项

- **已完成的 engine 纯值红测**：compile input canonical identity、toolchain/Overlay/classpath/mapping facts 缺失、输入敏感性、remap `REQUIRED`/`NOT_REQUIRED`、fake adapter contract、输出摘要/namespace 失配、package entry/manifest/时间戳确定性、重复 entry、路径/符号链接拒绝、JAR 关闭后结构/长度/SHA-256 复验、失败暂存清理和独立目标失败隔离。
- **已完成的 FR-33 engine-only 红测**：`VERIFIED` package 发布、artifact/清单事实绑定、稳定 summary sidecar、严格摘要 JSON、重复发布幂等、摘要/owner/输入冲突闭锁和 invocation 隔离。
- **已完成的真实 remap probe 红测**：TestKit processIsolation、host/worker PID 分离、批准工具版本身份、Tiny v2 official -> named class remap、非 class resource 保留、输出 JAR 和结构化摘要。
- **已完成的正式 Gradle/TestKit 红测**：opt-in TaskProvider 固定链、配置缓存首跑/复用、Isolated Projects、Worker 参数不携带 Gradle 对象、并发/独立工作区、失败传播和后继 BLOCKED。
- **已完成的真实 compiler/完整 pipeline 红测**：使用公共 Java Toolchains 选择 launcher、process-isolated Worker 内 ToolProvider javac、compile -> remap -> package -> publish 绑定、JAR 关闭后结构/摘要/provenance；`FabricRealPipelineTest` 已使用 `compilerRelease=21`，并断言 `compile.jar` 的 `AllinMC-Compiler-Release` 与 `AllinMC-Compiler-Worker-Java-Feature` 均为 21。

<a id="89-2e-验收门禁"></a>

### 8.9 FR-32 验收门禁

| 门禁 | 必须证明 | 未通过行为 |
|---|---|---|
| E0 工具链与许可证 | tiny-remapper 0.15.0、mapping-io 0.7.1、LGPL/Apache 责任和 processIsolation probe 可审查 | 未锁定依赖、许可证或 Worker 边界时不进入真实执行 |
| E1 编译输入 | Overlay、classpath、mapping、toolchain、args 全进入 canonical identity | 编译输入诊断，不发布 |
| E2 Worker 隔离 | 公共 Worker API、结构化参数、独立工作区和失败传播 | Worker 诊断，不发布 |
| E3 Remap | namespace facts 驱动、tiny-remapper/mapping-io 工具证据、输出摘要和 namespace 正确 | remap 诊断，不发布；正式 pipeline 回归失败时保持未完成 |
| E4 Package | JAR 结构、entry 顺序、manifest、摘要和输入绑定可复验 | package 诊断，不发布 |
| E5 失败隔离 | 依赖阻断、独立目标继续、暂存清理、不可变对象不覆盖 | 保留失败状态，不写 `COMMITTED` |
| E6 发布准备 | FR-32 只输出可验证 `VERIFIED` 候选，交给 FR-33 engine-only 编排 | 不进入正式 Gradle/公共发布 |

E0–E6 保留本地 pipeline 的编译、重映射、打包和 FR-33 发布证据；正式来源模式的联网构件结果见 §8.14。二者均不证明 Minecraft 运行或完整 Fabric 支持。

<a id="810-fr-10b-2f-engine-only-发布编排已实现"></a>

## 8.10 FR-33 engine-only 发布编排（已实现）

FR-33 消费 FR-32 已验证的 `FabricPackageResult`，由 opt-in 任务链调用，不启动 Minecraft 进程，不依赖通用 `loomBuild`。`FabricPublicationRequest` 固定调用/目标、package 候选、target/toolchain/mapping/provenance/input identity、发布模式和校验限制；`FabricPublicationWorkflow` 先以 FR-24 `ArtifactPublisher` 发布不可变 artifact，再构造 `VERIFIED` invocation manifest，通过 FR-25 `ArtifactManifestPublisher` 以不覆盖语义完成 `COMMITTED`。

`FabricPublicationSummary` 与 `FabricPublicationSummaryCodec` 输出严格规范 JSON sidecar，记录 target、toolchain、mapping、provenance、compile/remap/Overlay identity、input/plan 摘要和最终 artifact 事实。sidecar 不修改通用 FR-25 manifest v1，不把 summary digest 冒充 input key、plan digest 或 artifact digest；最终清单仍是唯一成功状态来源。相同语义摘要字节稳定，未知字段、重复键、BOM、尾随 JSON、路径、PID、时间和随机 UUID 均拒绝。

发布失败只返回稳定 `AICL-FABRIC-PUBLICATION-*` 诊断，不生成新的 `COMMITTED` 清单；共享对象不自动删除，当前 pending/summary 现场保留给后续显式恢复。重复发布复用一致 artifact/清单/摘要，冲突内容 fail closed。`COMMITTED` 只证明构件发布；Minecraft smoke、正式分发门禁和最终支持声明留待后续。

## 8.11 真实 remap process-isolated Worker 内部 probe（已实现）

G0 门禁已批准 tiny-remapper 0.15.0 + mapping-io 0.7.1：前者 LGPL-3.0，后者 Apache-2.0；实际 JAR/POM 摘要写入 Gradle dependency verification metadata。`gradle-plugin` 仅以 compile-only API 编译，内部 probe 在目标项目执行期创建受控 `fabricToolchain` classpath，Worker 使用 `processIsolation()`，真实库不进入 `engine` implementation 或公共 DSL。

`FabricRemapWorkAction` 使用 tiny-remapper 的 `readInputs -> apply -> finish` 生命周期，`FabricTinyMappingProvider` 通过 mapping-io 读取 Tiny v2 official -> named 映射；输出先写测试调用的独立 JAR staging，保留非 class resource，再写入结构化结果摘要，记录 host/worker PID、namespace、工具版本和输入/映射/输出 SHA-256。TestKit 已验证 host/worker PID 分离、class remap、资源保留和批准版本身份。

该 probe 是内部验证边界，不是正式 TaskProvider、公共任务、真实 compiler、完整 compile -> remap -> package pipeline、Minecraft smoke 或 Fabric 支持声明。probe 的依赖文件 classpath 仅用于隔离测试；正式接线必须继续复用调用级工作区、真实输入摘要、确定性 package 和 FR-33 发布 workflow。

## 8.12 opt-in Fabric TaskProvider 本地任务链（既有 preview）

`LoomExtension` 提供默认关闭的 `fabricBuild` 托管块；`loomFabricCompile → loomFabricRemap → loomFabricPackage → loomFabricPublish → loomBuildFabric` 固定注册，显式启用才执行。该链独立于 `loomBuildFixture`，只接受 Minecraft 1.21.11/Fabric 目标输入；任务通过托管属性和 Provider 传递输入输出，不捕获 Project、TaskContainer 或 DSL 对象。

`loomFabricCompile` 使用 Gradle 公共 `JavaToolchainService`/`JavaLauncher` 与 `processIsolation()`，Worker 内通过 `ToolProvider` javac 编译，默认 release 21；本机已检测到 Eclipse Temurin JDK 21，`FabricRealPipelineTest` 使用 `compilerRelease=21` 并断言 `compile.jar` 的 `AllinMC-Compiler-Release` 与 `AllinMC-Compiler-Worker-Java-Feature` 均为 21。remap 使用批准的 tiny-remapper 0.15.0 + mapping-io 0.7.1，仅在 process-isolated Worker 中运行。package 进行确定性重建，publish 复用 FR-33 workflow，成功状态为 `COMMITTED`。既有本地 preview 的测试与配置缓存结果见 §8.13；`loomBuildFixture` 任务图和 DSL 未改变。

<a id="813-fr-10b-受控本地验收记录"></a>

### 8.13 FR-27 受控本地验收记录

- Gradle Java Toolchains 检测到 Eclipse Temurin JDK 21；`FabricRealPipelineTest` 切换到 `compilerRelease=21`，并断言 `compile.jar` 的 `AllinMC-Compiler-Release` 与 `AllinMC-Compiler-Worker-Java-Feature` 均为 21。
- 三项 Fabric 专项、全量 `test`、Checkstyle、Spotless 和 `validatePlugins` 均通过；外层与 TestKit 内层 Isolated Projects + Configuration Cache 均通过首次保存与二次复用。
- 一次无效命令组合为 Isolated Projects 与 `--no-configuration-cache` 同时使用；Gradle 正确拒绝该组合，不能将其记为失败回归。
- 外部用户 init script 使用 `allprojects` 改写环境，导致验收被环境阻塞；最终使用独立、无 init script 的 Gradle User Home，并验证配置缓存可复用。
- 本地 pipeline 证据不扩展为 Minecraft 进程、其他 Loader、通用 `loomBuild` 或正式公网 Fabric 支持；这些范围仍未完成。

<a id="814-fr-10b-第一正式来源切片"></a>

### 8.14 FR-27 第一正式来源切片

本节保留第一正式来源切片的历史范围与验收记录，不作为后续 §8.15 Source Overlay 接线的通过证据。

- **范围**：仅 Minecraft `1.21.11` + Fabric Loader `0.20.1`；`fabricBuild` 默认关闭，固定任务可发现但未启用不执行，`mode='local'` 保留原 preview。[正式 DSL](../API.md#fr-27-fabricbuild-与-fabric-任务) 显式选择 `enabled=true`、`mode='real'`、`compilerRelease=21`、`targetNamespace='intermediary'`。显式 `sourceRoots` 中的 Java 使用 `official`，产物为 `intermediary`；不接 Source Overlay 或 Yarn/named 编译视图。
- **锁与重放**：[ADR-024](../adr/decision-register.md#adr-024-fabric-正式来源使用独立-v2-映射锁) 批准独立远程 v2 协议，不放宽 v1。仅显式 `loomUpdateFabricMappingLock` 更新 `gradle/allinmc-loom.fabric-mapping.lock`，按精确 Fabric Meta 记录绑定官方 Intermediary `-v2.jar`。普通 `loomBuildFabric` 只读重放：复验官方 `.sha256` 旁车、实际 JAR 长度及 SHA-256、解出的 Tiny v2 摘要和 `official → intermediary` 命名空间，不回退或改写任何锁。保留 v1 fixture 锁、`loomUpdateLock`/`loomValidate` 的 fixture 语义和 `loomBuildFixture`。
- **构建输入**：执行期 `loomFabricPrepare` 获取精确 Mojang/Fabric 元数据，输出经校验的 Mojang client、Fabric Loader、编译依赖和来源 facts；server 只记录 descriptor，不下载。编译消费准备阶段的已校验 classpath；后续重映射、打包、发布复用固定链。`COMMITTED` 仅代表构件发布。本批不启动游戏、不接其他 Loader 或通用 `loomBuild`，不声明 Fabric 支持。

- **执行边界**：正式模式仅在线；非目标组合先报 `AICL-BACKEND-UNSUPPORTED`，`--offline` 报 `AICL-FABRIC-OFFLINE`，不复用离线缓存。缺锁、失配或准备失败阻断下游，不提交新 `COMMITTED`。配置期不请求官方游戏或映射 HTTP；默认关闭和 `help` 不解析 Fabric remap 工具或准备构件。有效锁下调度正式 remap 时，Gradle 可解析声明的工具依赖。编译与 remap 使用公共 Java Toolchains/Worker API；正式 `processIsolation()` remap Worker 最大堆 1 GiB，至多 4 线程。

#### 验收证据

- **联网 TestKit 1/1**：外层 Gradle 强制 `--offline`，仅重新运行目标测试；内层 TestKit 联网执行，启用 Isolated Projects 并首次保存 Configuration Cache。断言显式任务写入 v2 锁，普通构建不改锁字节或 mtime；官方 Mojang client、Fabric Loader 和编译依赖进入 classpath，Java 21 Worker 编译、`official → intermediary` 重映射及 FR-33 `COMMITTED` 发布均通过。原始日志与 JUnit XML 由维护者本地留存。
- **离线专项**：`FabricOfficialSourcesTest` 6/6（默认关闭、配置缓存复用、项目隔离、失败阻断与普通构建不调度更新）；`FabricWorkerInputsTest` 7/7（执行期 `Sync` 生成目录、配置缓存复用与输入漂移拒绝）；`FabricMappingLockTest` 6/6（独立锁写入和重放校验）。离线专项不是离线构建支持。
- **全量离线回归**：`:api-model:test` 10/10，`:engine:test` 744/744，`:integration-tests:test` 104 项通过、1 项仅联网用例按预期跳过（该用例已单独联网通过，无跳过）。Checkstyle Main/Test、Spotless、`validatePlugins` 均通过，原始回归日志由维护者本地留存。
- **安全复扫**：覆盖 38 个文件、46 个候选，0 个确认问题；原始 Markdown 与 HTML 报告由维护者本地留存。
- **历史红测**：本地留存的原始红测日志中，6 项失败有 5 项缺少 DSL `mode`，1 项默认关闭时仍解析 `fabricToolchain`；映射锁和准备阶段的初始红测因缺少新 API 止于测试编译，未执行用例。

<a id="815-fr-10b-source-overlay-正式链接线"></a>

### 8.15 FR-27 Source Overlay 正式链接线

> 状态：Source Overlay 接线及编译/发布切片已通过专项、全量回归、静态检查与独立联网构件验收，未发版；FR-27 总体仍为开发中。原扫描发现的 SEC-001 已由后续解析预算修复，窄测、专项、全量离线回归与同范围独立只读复扫通过；历史接线验收与本轮修复证据分段记录，不宣称整仓安全全绿。沿用 [Phase 3 规格](phase-3-source-overlay.md)及 [ADR-016](../adr/decision-register.md#adr-016-source-overlay-稳定选择与-manifest-边界)，不新增 DSL、公共任务、外部依赖或 manifest Schema。

#### 输入选择与执行边界

- `fabricBuild` 仍默认关闭。只有 `enabled=true`、`mode='real'`、合法的 Minecraft `1.21.11` + Fabric Loader `0.20.1` 目标且直接 `sourceRoots` 为空时，正式链才使用现有 `loom.sources` 并调度 `loomResolveSources`。合法 real 模式中非空的直接 `sourceRoots` 明确优先，不调度 Overlay；禁用、本地 preview 与其他不适用路径不因此调度 Overlay。
- 沿用现有 `versionFamily`、`targetId` 上下文和 `shared`、`versioned`、`loader`、`target` 声明；不另行推导版本族或目标。Java 和资源根均以相对于各自声明根的同一逻辑路径参与解析，不能保留 `java/`、`resources/` 源根前缀或按物理目录层级另做一次选择。
- 复用同一次 `SourceOverlayResolver` 解析与 canonical manifest：`TARGET > LOADER > VERSION_FAMILY > SHARED`，普通资源选择最高层，同层重复、FQCN 冲突和已知元数据多候选沿用既有规则失败。单份 `fabric.mod.json` 保持原逻辑路径与字节，不做合并；低层元数据候选也不能被静默覆盖。Overlay 冲突必须在 `loomFabricPrepare` 获取正式来源之前阻断，后续编译和发布不得执行。

#### 选中视图、复验与身份贯通

- `loomResolveSources` 只在该分支增加可选的托管 `selectedDirectory` 输出，位于当前调用唯一工作区；独立调用时的原 manifest 输出语义保持。物化绑定同一次解析的 `OverlayCandidate`/`rootIdentity`，只复制选中文件，不重选、不写用户源树。复制时核对文件摘要，拒绝路径/符号链接逃逸、JAR 保留条目及 `.class` 资源；失败不留下有效选中视图或 manifest。
- compile 以生产任务的托管 Provider 绑定可选 `overlaySources` 目录和 `overlayManifest` 文件，不在配置期解析或枚举目录；仍使用 Java 21 与 `processIsolation()`。Worker 通过 `OverlaySelectedSources.verify(directory, manifest)` 复验 canonical body digest、精确选中集合及逐文件 SHA-256，只编译选中的 Java units，并按原逻辑路径写入选中资源。
- `compile.jar` 写入 `AllinMC-Overlay-Manifest-Sha256=<contentSha256>`。package/publish 显式消费并复验同一 manifest，分别核对编译审计字段及最终包；包的 `AllinMC-Overlay-Identity` 和 FR-25 发布链的 Fabric summary sidecar `overlayIdentity` 均为 `overlay:sha256:<contentSha256>`。正式 `planSha256`/`inputKey` 同时绑定该 Overlay 身份，不能把 sidecar 摘要、包摘要和 manifest 正文摘要混为一谈。
- 未使用 Source Overlay 时，直接 `sourceRoots` 的既有输入、编译和身份投影保持，不得伪造 `overlay:sha256:`。现有 manifest Schema、v1 fixture/v2 正式锁协议与本地 preview 不变；不新增运行时、其他 Loader、通用 `loomBuild`、Yarn/named 编译视图或离线构件缓存复用，不声明正式 Fabric 支持。

#### 接线切片历史验收证据（SEC-001 修复前）

以下计数保留为接线完成时的历史基线，不作为后续 SEC-001 修复的复跑结果。

- **历史红测**：本地留存的原始红测日志记录 `FabricOverlayPipelineTest` 共 3 项，1 项通过、2 项失败；失败分别为未声明直接根时的 Overlay 编译/资源/身份贯通，以及多份 Fabric 元数据在准备前阻断。下述保留接线完成时的验收，§8.14 的历史计数不复用于该接线切片，也不作为后续 SEC-001 修复的复跑结果。
- **离线专项**：本地留存的原始专项日志记录 `OverlaySelectedSourcesTest` 6/6、`SourceOverlayResolverTest` 7/7，TestKit 11/11（Overlay 正式链 3、standalone 源解析 2、正式来源边界 6），`validatePlugins` 通过。受控合成准备输出下，目标层 Java 可编译（低层故意不可编译）、普通资源只保留最高层、单份 `fabric.mod.json` 原样进入包、元数据冲突在准备前阻断，以及非空直接根不调度 Overlay 均通过；选中视图/manifest 复验与摘要身份贯通纳入本轮专项。
- **配置缓存与项目隔离**：离线 Overlay TestKit 在 Isolated Projects 下实际双跑，验证 Configuration Cache 首次保存、第二次复用，并修改选中资源验证新内容进入构件。联网用例只证明 Isolated Projects 下的首次配置缓存保存，不据此宣称联网二次复用。
- **全量离线回归**：本地留存的原始回归日志与计数记录 `api-model` 10/10、`engine` 750/750、`integration-tests` 107 项通过，另有 2 项仅联网用例按预期跳过；失败、错误均为 0。Checkstyle、Spotless、`validatePlugins` 通过；专项已包含在全量中，不重复相加，跳过不计通过。该次日志中的 `:api-model:test` 为 `UP-TO-DATE`，不宣称所有模块测试均强制重跑。
- **正式联网 Overlay 验收 1/1**：外层 Gradle 使用 `--offline`，只启动 `officialInputsApplySourceOverlay` 单个 opt-in TestKit；内层隔离联网执行，启用 Isolated Projects 并首次保存 Configuration Cache，保留选中资源与单份 Fabric 元数据并发布 FR-25 `COMMITTED`。原始日志与 JUnit XML 由维护者本地留存（1 项，无失败、错误或跳过）；不是联网二次配置缓存复用或 Minecraft 运行证据。
- **历史安全发现**：原 L2 覆盖 14 个文件、35 处候选，发现 `SEC-001` 中危可用性风险 1 项，当时待修，无高危。`SourceOverlayResolver` 在物化限额之前整文件读入并累计候选，缺少解析阶段的条目/字节预算；第三方或意外大输入可能耗尽内存，使构建或 Gradle 宿主失败。后续物化限额不能替代解析阶段资源限制。原报告由维护者本地留存，内容保持不变；原扫描未修改源码，后续修复与已修复复扫结论见下节，不把原发现删除或改成零问题。
- 未启动 Minecraft、未发版或提交；离线专项使用固定合成准备产物，不构成正式模式离线缓存复用，也不代表完整目标生命周期或正式 Fabric 支持。

#### SEC-001 解析预算修复验收

- **修复边界**：仅修复解析动作的资源计量与整文件读取问题。预算、流式摘要、边界诊断和验收标准的唯一详细真源为 [Phase 3 §3.3–§3.4](phase-3-source-overlay.md#33-解析算法)。不改变 Gradle 输入建模、选层、canonical manifest 身份或解析器版本，不新增 DSL、协议字段、依赖或 ADR；直接源根、fixture、本地 preview 与正式编译发布接线保持。
- **窄测红/绿**：旧实现实际运行 `SourceOverlayResolverTest` 14 项，5 项限额政策断言失败、9 项通过，失败不是编译或环境错误；修复后同一窄测 14/14 通过，无失败、错误或跳过。合法输入的固定 canonical SHA-256 在红/绿阶段一直通过。红/绿两轮原始日志与 JUnit XML 由维护者分别在本地留存。
- **离线专项 31/31**：解析器 14、选中视图物化 6、TestKit 11（正式 Overlay 链 3、standalone 源解析 2、正式来源边界 6），全部通过；Configuration Cache 首次保存、第二次复用与 Isolated Projects 保持。原始日志与 JUnit XML 由维护者本地留存；`validatePlugins` 通过。
- **全量离线回归**：原始回归日志记录以 `--rerun-tasks` 运行，42 个可执行 Gradle 动作全部执行，`BUILD SUCCESSFUL`。本地留存的计数记录 `api-model` 10/10、`engine` 757/757、`integration-tests` 107 项通过，另有 2 项仅联网 opt-in 用例按预期跳过；总计 874 项通过、2 项跳过，失败、错误均为 0。专项已含在全量中，不重复相加；Checkstyle、Spotless、`validatePlugins` 均通过。
- **同范围独立只读复扫**：L2 使用与原报告相同的 14 个文件，修复后共 3229 行、35 处候选；`SEC-001` 保留为历史中危并标记已修复，本次范围未发现未修复的确认问题。原始 Markdown 与 HTML 报告由维护者本地留存；原报告继续保留，不将已修复历史问题计数抹去，也不外推为整仓安全验收。
- **未验证边界**：本轮不联网、不运行 Minecraft、不发版或提交。前节联网 1/1 只是修复前历史证据，本轮未重跑；离线测试不构成离线构件复用。预算仅约束解析动作，不覆盖 Gradle `@InputFiles` 指纹阶段，不承诺恶意同账户写入隔离、执行沙箱或完整目标生命周期。

#### 保留首跑产物的工作区隔离补验

- 在受控合成准备产物的 TestKit 中，启用 Isolated Projects，保留首跑输出，只修改选中资源。二跑实际复用 Configuration Cache，在独立调用工作区重建并提交另一份构件；首跑选中视图、清单、JAR 和发布对象的 SHA-256 及修改时间不变。
- 新用例单独 1/1 通过；随后 `FabricOverlayPipelineTest` 4/4、`SourceOverlayTaskTest` 2/2 通过，Checkstyle、Spotless 通过，`validatePlugins` 为 `UP-TO-DATE`。命令及原始证据由维护者本地留存。只验证顺序双跑，不是并发隔离、正式模式离线构件复用或联网复跑证据。

#### 同目标双调用并发发布补验

- 受控合成准备产物下，两个独立 Gradle 进程构建同一项目、同一目标，分开 TestKit 用户目录及项目缓存、共用发布根。两个调用都到达正式发布动作前的文件会合点后才放行；此时发布根没有对象或清单。两边使用不同工作区 ID，各自产生 Overlay 清单及 `COMMITTED` 清单，相同输入的 Overlay 和构件 SHA-256 一致。共享引用须指向同一内容寻址对象；若降级为私有副本则须归属各自调用。
- 上一轮离线专项 13/13（正式 Overlay 链 5、standalone 源解析 2、正式来源守门 6），无失败或跳过，Checkstyle、Spotless、`validatePlugins` 均执行通过。历史命令和原始证据由维护者本地留存。该次通过证明双调用在发布前重叠、成功后的隔离，不要求两次底层发布操作同时发生；后续发现构件摘要偶发漂移，不能将该通过外推为稳定的字节确定性。

#### 并发单侧发布前故障补验

- 新增离线 TestKit：两个调用在发布前会合，只放行故障侧，在真实发布动作前由测试夹具抛出普通异常。故障侧的发布任务失败、聚合任务不执行，不留下成功报告或发布清单；健康侧留在会合点且打包构件摘要及修改时间不变，随后独立提交 `COMMITTED`。新增用例窄测 1/1，完整专项也通过该用例。
- **历史专项未通过**：14 项中 13 项通过、1 项失败，无跳过。失败发生在既有双成功用例的相同输入、最终包 SHA-256 断言，并非新增单侧隔离用例。Spotless、`validatePlugins` 通过，Checkstyle 单独补跑通过。两个诊断窄测的偶然通过不替代专项失败。命令和补验原始结果由维护者本地留存。
- 对照留存构件：编译 JAR 及重映射条目内容一致，`remap.jar` 的 ZIP 条目时间和完整摘要随运行时刻改变，正式包清单的 `AllinMC-Remap-Identity` 绑定该实际摘要。两轮诊断重新生成了各自的合成准备事实，跨轮还存在已独立核对的 `AllinMC-Prepared-Sources-Sha256` 差异；同一轮的双调用共享同一准备事实。该诊断阶段保留原等值断言，未改生产代码；随后固定同一份准备输入的跨时刻复现和 remap 归档规范化修复见下节，原 13/14 失败记录继续保留，不用后续窄测覆盖历史结果。该阶段不代表发布中断恢复、并发压力、跨平台、联网或正式输入的离线复用验收。

#### 正式 remap 归档跨时刻确定性修复

- **缺陷与修复范围**：前述历史 13/14 专项暴露同输入归档摘要漂移。修复只在现有正式 `FabricRemapWorkAction` 分支执行：由既有 `expectedMappingSha256` 是否存在识别 real，不新增参数、任务、DSL、协议字段、依赖或 ADR；preview/probe 不经过该规范化，直接源根选择和身份语义不变。
- **归档合同**：tiny-remapper 先写当前调用独占 staging 中的 `raw.jar`；`FabricRemapArchive` 以原条目名排序，拒绝空名和重复条目，不从条目名解包到文件系统。重写独占 staged JAR，固定条目时间为 0、DEFLATED 压缩级别为 6，不复制 raw 的扩展元数据；manifest、类和资源的实际内容字节不变，目录只保留规范空条目。复用正式归档/条目/展开限额，以固定小缓冲有界读取并校验每项实际长度和 CRC，不信任声明长度，不累计整项内容。
- **实际身份与发布**：只在规范化归档关闭后计算该 staged JAR 的实际 SHA-256 和长度，既有 remap-result 字段继续绑定这些实际字节，不用逻辑摘要代替归档摘要。输出沿用不覆盖 move 与失败清理，不覆盖首跑归档或其他调用；下游 `AllinMC-Remap-Identity` 因而绑定规范后的实际归档身份。
- **同命令红转绿**：固定同一份合成准备 facts、classpath、映射和源树，保留首跑产物，两个顺序调用跨越 ZIP 的 2 秒时间粒度实际执行。旧实现运行 1 项测试失败，集中在 remap/package 两处 SHA-256 等值断言；修复后相同窄测 1/1 通过，无失败、错误或跳过。核对准备输入和 compile 字节不变，remap/package 字节一致、资源保留、两个独立工作区均提交 `COMMITTED`，并保持配置缓存复用。红/绿两轮原始日志与 JUnit XML 由维护者分别在本地留存。
- **离线专项 24/24**：正式 Overlay 链 7、standalone 源解析 2、正式来源守门 6（该 15 项包含原 14 项和新增跨时刻用例），正式输入 Worker 7、原 remap probe 1、local preview 1，失败、错误、跳过均为 0，`validatePlugins` 实际执行通过。原始日志与 JUnit XML 由维护者本地留存；本轮新结果单独登记，历史 13/14 不改写。
- **只读防御复核**：对新增规范化归档读写与实际身份计算的代码复核未发现阻断问题；这是限定变更的只读防御复核，不是新一轮整仓安全审计。沿用的 `Files.move` 不覆盖既有输出，但不据此承诺跨平台可移植原子发布。
- **全量离线门禁**：原始回归日志记录 `--rerun-tasks` 下 42/42 个 Gradle 动作实际执行，`BUILD SUCCESSFUL`；Checkstyle Main/Test、Spotless、`validatePlugins` 均通过。本地留存的计数记录 `api-model` 10/10、`engine` 757/757、`integration-tests` 111 项通过，另有 2 个原联网 opt-in 用例按预期跳过；合计 878 项通过、2 项跳过、0 失败或错误。专项 24 项已包含，不重复相加；历史各阶段计数仍单独保留。
- **证据与边界**：命令汇总及原始日志由维护者本地留存。以上仅验证本机同工具链和固定合成输入；顺序跨时刻用例不是并发压力、跨平台压缩器可重复或公网复跑。本轮不联网、不运行 Minecraft、不发版或提交，不构成正式输入离线复用或正式 Fabric 支持声明。

#### 官方来源构件字节一致性补验

后续改动的执行命令与通过判据统一见[维护者按需回归门禁](../../CONTRIBUTING.md#fr-27-正式构件按需回归门禁)；本节保留实测证据。

- 用既有 opt-in `officialInputsApplySourceOverlay` 对精确目标 Minecraft `1.21.11` + Fabric Loader `0.20.1` 做独立联网验收：在同一临时项目显式更新一次 v2 映射锁，随后两个顺序调用均实际执行官方准备、Overlay、Java 21 编译、正式重映射、打包和发布。外层 Gradle 使用 `--offline`，内层使用既有官方 HTTPS 传输并禁用构建缓存；第二次跨过 ZIP 时间粒度，首存后实际复用 Configuration Cache，两次均启用 Isolated Projects。
- 锁字节和修改时间、准备事实字节和规范 Overlay 身份一致；`compile.jar`、`remap.jar`、`package.jar` 的实际 SHA-256 一致，发布对象与本次打包字节匹配。两个调用具有独立工作区和 `COMMITTED` 清单，首跑文件未被改写；选中资源与单份 Fabric 元数据原样保留。
- 单条 opt-in 用例 **1/1 通过**，无失败、错误或跳过；原始 JUnit XML 含两次发布状态及实际摘要，由维护者本地留存；命令与边界说明单独归档。现行复跑命令与通过判据见根[维护指南](../../CONTRIBUTING.md#5-测试与质量)。离线编译与 Checkstyle、Spotless 通过，两个联网用例默认仍跳过；本轮该次 `validatePlugins` 为 `UP-TO-DATE`。该补验不重算前述离线全量或历史联网计数，仅证明同机、同工具链、同已验证输入的正式构件确定性，不是离线构件复用、Minecraft 运行、跨平台或正式支持证明。

#### 显式直接源根的构件身份补验

- 保留冲突的 Overlay 声明和非空 `sourceRoots`，确认不调度 `loomResolveSources`、不生成 Overlay 清单。正式包与 Fabric 发布摘要中的直接根身份必须完整等于 `source-roots:compiled-sha256:<实际 compile.jar 的 SHA-256>`，不能只验证前缀；已提交清单校验实际对象摘要，发布对象与打包 JAR 逐字节一致。最终 JAR 保留直接根类，不混入测试中的 Overlay 类、资源或元数据。
- 强化原有用例后，窄测 1/1、相关离线专项 15/15（正式 Overlay 链 7、standalone 源解析 2、正式来源守门 6）通过，无失败、错误或跳过，Checkstyle、Spotless 和 `validatePlugins` 均执行通过。命令和原始证据由维护者本地留存。本轮不改任务、身份算法或其他行为，只验证受控合成准备输入下的直接根兼容性，不覆盖真实来源复跑或正式输入离线复用。

<a id="816-fr-10b-2g-linux-服务端验证入口"></a>

### 8.16 FR-34 Linux 服务端验证入口

**范围（规格已审阅，开发中）**：仅 Linux、Minecraft `1.21.11`、Fabric Loader `0.20.1`、独立 Java 21 runtime，使用正式 `real`/`intermediary` 构件。增设显式 `loomFabricRunServer`，由 `loom.fabricBuild.serverSmokeEnabled`（默认关闭）及用户提供的 `serverEulaFile` 守门；不改变 `loomBuildFabric`、`loomBuildFixture`、锁或发布。未授权真实游戏启动时，只使用合成材料测试，不验客户端、Windows/macOS、其他 Loader 或离线构件复用。

**输入与进程**：执行期绑定本次 `COMMITTED` 的模组、官方 server bundler、精确 Fabric Meta 服务端入口、Loader 与 `common/server` 运行库及同一 v2 锁验证的 Tiny。拒绝漂移、缺失、损坏和越界输入，不以客户端编译路径代替。`--offline`、不支持的平台或目标、未声明条款文件不进入运行链；条款文件由用户准备，仅执行期有界验证并原样复制，不替用户接受。Minecraft 使用独立 Toolchain 独占目录、IPv4 回环端口、结构化参数、有限时长与控制台输出，不作为不可信模组的沙箱。

**证据合同**：同一子进程必须发出匹配的就绪行、回环端口可连、被运行模组的服务端初始化探针发出同调用 nonce。只有通过 stdin 请求 `stop` 后退出码为零且清理完成，才发布独立 `server-smoke.json`；结果绑定目标、调用、运行 Java、实际输入及来源、信号和日志摘要。失败仅记诊断，不写成功运行结果、不撤销已发布模组。配置缓存可以复用任务图，不能复用运行结果。

**验收门禁**：先通过独立输入验证、真实合成 Java 进程的正反例、TestKit 配置缓存复用/Isolated Projects/独立调用隔离，再跑当前变更的 Linux 全量离线和静态门禁。合成测试不满足 G7；服务端健康、模组初始化、正常退出必须来自同一次独立真实执行，最终证据见 [§8.19](#819-linux-服务端实机验收)。

**本机实现验收（非 G7 实机）**：引擎准备与监督 33 项、固定入口和合成 TestKit 10 项全部通过。合成 Java 21 在配置缓存首存、复用和双项目 Isolated Projects 下实际启动；独立并发调用验证了端口与失败隔离。全量离线 42/42 个 Gradle 动作实际执行，921 项通过、2 项既有联网用例按预期跳过、零失败或错误；Checkstyle、Spotless、`validatePlugins` 通过。命令及原始证据索引由维护者本地留存。未下载官方游戏字节或启动真实服务端；G7 仍未验证，G8/Phase 8 总体验收仍未完成。

### 8.17 Linux 独立消费工程对接

参考 WCPE Loom 的下游使用流程，不依赖或移植其插件。独立消费工程通过 Gradle `includeBuild` 加载本地 `cn.allinmc.loom`，使用实际 Mojang/Fabric 官方元数据、构件和 Gradle 模块依赖；没有替换工具依赖的 TestKit 文件注入。仍限定 Minecraft `1.21.11` + Fabric Loader `0.20.1`，目标 namespace 为 `intermediary`。

首次真实构建暴露 tiny-remapper 的 `external` 与 `shadowed` 变体选择冲突。离线双变体 TestKit 同样失败；`fabricToolchain` 增加公开 Gradle `Bundling.EXTERNAL` 消费属性后转绿。版本、来源校验和锁协议不变。

`loomUpdateFabricMappingLock` 成功生成官方 v2 锁；`loomBuildFabric` 使用同一锁连续构建两次，配置缓存首次保存并在第二次复用。两次均实际执行 Source Overlay、准备、Java 21 编译、进程隔离重映射、打包和本地发布；产生两个不同调用的 `COMMITTED` 清单。重映射与打包分别字节一致，打包与已发布对象的实际 SHA-256 一致，锁摘要和 mtime 不变。命令及原始证据索引由维护者本地留存。

修复后完整离线集成回归 122 项通过、2 项既有联网用例按预期跳过，`validatePlugins` 和涉及模块的 Checkstyle、Spotless 通过。独立消费双跑未开启 Isolated Projects；服务端只跑了任务图 `--dry-run`，不替代其他轮次的隔离或实机证据。未启动 Minecraft，G7 未验证，G8/Phase 8 总体验收不勾选；其他 Loader、跨平台和版本发版不纳入本次对接。

### 8.18 Linux 服务端启动前置复验（非 G7）

独立消费工程的同次已发布模组、官方 Mojang/Fabric 元数据、Loader 和 6 个公共运行库、锁定 Tiny 均已复验。用真实官方服务端输入发现 16 MiB 默认 HTTP 响应上限错误挡住 56,327,581 字节的服务端。修复后正式构建和运行使用单件上限 64 MiB 的同一传输，各请求仍可限定更小预算。已验证真实服务端的长度、官方 SHA-1、实际 SHA-256、Bundler 结构和内层 server JAR。相关专项 50 项通过；全量离线 42/42 个 Gradle 动作实际执行，923 项通过、2 项既有联网用例按预期跳过、零失败或错误，Checkstyle、Spotless 和 `validatePlugins` 通过。启动前复验的命令及原始证据由维护者本地留存。

在这次预检时尚未收到用户确认的 EULA 内容。WCPE Loom 测试夹具不作为同意来源；预检只验证归档，未执行 Bundler 或 Minecraft。之后由用户直接提供同意内容，唯一一次授权启动见 [§8.19](#819-linux-服务端实机验收)。

### 8.19 Linux 服务端实机验收

- **范围与命令**：2026-11-21 在独立消费工程用 Gradle 9.9.1 运行一次正式 `loomFabricRunServer`。测试仅限 Linux、Minecraft `1.21.11`、Fabric Loader `0.20.1`，使用独立 Eclipse Temurin Java `21.0.12.1+1-LTS`。用户在本次验收明确提供 EULA 同意及一次本机回环启动许可；守卫不变。前置下载失败的尝试均未启动游戏。正式 HTTPS GET 仅在 I/O 异常时对同一请求以 HTTP/1.1 重发一次；保留原 URI、TLS、上限、来源与摘要校验，其他校验异常不触发重发。
- **G7 通过**：调用 `cf5400c2-f7c0-47fd-8fdc-b7b93bd700f0`：同次已发布模组 `allinmc_consumer_probe` 初始化标记的 nonce 匹配，绑定 `127.0.0.1:30997`，回环连接通过，记录 `Done (2.655s)`，经 stdin `stop` 保存世界、正常退出 `0`，端口已关闭。固定路径只读复验了运行报告、日志及运行输入摘要；本次打包、发布对象与实际运行模组 SHA-256 一致，原映射锁未改，未启动第二次。
- **G8 通过（本机 Linux 单目标技术范围）**：同次真实运行完整执行正式构件链和服务端入口，Isolated Projects 下首次保存配置缓存。复用证据分别来自既有正式构件双跑和本轮合成 TestKit 的双项目及并发隔离，不宣称真实游戏二次运行或缓存替代运行。全量离线 42/42 个 Gradle 动作实际执行，926 项通过、2 项现有联网用例按预期跳过、零失败或错误；Checkstyle、Spotless、`validatePlugins` 通过。
- **证据及边界**：G0–G8 判定与实际命令、固定路径的实机证据复核记录由维护者本地留存。不外推到客户端、Windows/macOS、其他版本或 Loader，不宣称正式发行支持或分发合规已审批；FR-27 状态仍为开发中，未发版。

<a id="820-fr-10b-2h-常驻-maven-候选与独立安装门禁"></a>

### 8.20 FR-35 常驻 Maven 候选与独立安装门禁

这是维护者的候选生产和独立版本化安装门禁，不是正式发行或后端支持认证。[§8.19 Linux 实机](#819-linux-服务端实机验收)验证的是另一条源码接入路径，与 Maven 候选安装互不替代。生产及安装验收判据、现行 Gradle Kotlin 入口与本机复验见 [FR-35 主规格](fr-10b-2h-gradle-candidate-gate.md#验收与证据)。本节保留旧入口的本机实测。

**旧入口本机验收（2026-11-22 至 2026-11-23）**：同次严格生产 28 个动作实跑，无校验诊断；四坐标、六个 JAR、空仓负例和独立安装双跑通过。真实严格校验失败、排除校验、非法/重复 ID、符号链接、Maven Local 均按预期拒绝；同 ID 并发仅一个调用成功。全仓离线 44 个动作实跑，926 项通过、2 个既有联网 opt-in 跳过、零失败或错误。手动托管 CI 仅完成配置和静态核对，未实际调度。该候选基于工作区快照，不替代正式发行或曾经实跑的服务端证据。旧入口验收命令与原始证据索引由维护者本地留存。

## 9. 任务拆分与依赖

- [x] 审查并锁定真实 Fabric provider、映射、工具库许可证/API、LGPL/Apache 责任和 provenance；
- [x] 定义第一阶段 Fabric fixture 模型、目标锁定和严格元数据 Schema/解析边界；
- [x] 为官方 Minecraft/Fabric fixture 元数据字段、摘要、版本漂移和 provenance 校验完成红测；
- [x] 为 Java 21 四角色、typed steps、remap decision、映射绑定和 `FIXTURE_ONLY`/`FAILED` 隔离完成红测；
- [x] 接入执行期 metadata 获取、调用级下载、实际构件字节校验和 provenance 事实校验，禁止配置期网络；
- [x] 接入 Fabric mapping provider 的 Meta 选择、sidecar/实际 SHA-256、namespace header 和 lock 事实校验；
- [x] 起草 FR-32 编译、重映射与打包规格及 engine/Gradle/真实工具链红测计划；
- [x] 实现 FR-32 纯值 compile/remap contract、namespace remap decision、fake remap contract、确定性 package 与失败隔离；package contract 结果只到 `VERIFIED`；
- [x] 实现 FR-33 engine-only `VERIFIED -> COMMITTED` 发布编排、稳定 Fabric summary sidecar、清单事实复验和失败闭锁；
- [x] 接入 tiny-remapper 0.15.0 + mapping-io 0.7.1 的内部 process-isolated remap probe，并完成 Tiny v2 class/resource 红测；
- [x] 增加 opt-in `fabricBuild` 与 `loomBuildFabric` 固定 TaskProvider 骨架、配置缓存红测和 fail-closed 执行守门；
- [x] 接入 Gradle 公共 Java Toolchains、process-isolated Worker 内 ToolProvider javac，以及正式 compile -> remap -> package pipeline；`FabricRealPipelineTest` 已以 `compilerRelease=21` 运行，并断言编译产物的 Java 21 属性；
- [x] 接入 opt-in `fabricBuild` 固定 TaskProvider 链和 FR-24、FR-25 发布 workflow，成功提交 `COMMITTED`；
- [x] 实现独立 Linux 服务端验证入口，完成合成进程、TestKit 与离线门禁（§8.16，不等于实机验证）；
- [x] 完成 Linux 真实服务端 smoke 和 G7 证据复核（§8.19）；客户端仍未验证；
- [x] 完成 Linux 本地 preview 的 Configuration Cache/Isolated Projects 执行期验收，见 §8.13；
- [x] 完成 §8.14 的联网构件构建、离线专项、全量离线回归、静态检查和安全复扫；
- [x] 完成 §8.15 的 Source Overlay 正式链接线、专项/全量回归、静态检查及独立联网构件验收，不复用 §8.14 历史结果；
- [x] 完成 Phase 8 / FR-27 单目标 Linux 技术验收（G0–G8，§8.19）；
- [ ] 正式支持声明及分发审批留待发版评审；其他平台/目标仍未验证。

本地 preview 的通过记录不覆盖第一正式来源切片，FR-11 不因此启动。
