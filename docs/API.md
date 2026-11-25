# 接口契约：AllinMC Loom

> 本文区分当前公共 Gradle 插件、DSL、任务与 SPI 契约，以及尚未注册的计划接口；交付状态见 [PRD §4](PRD.md#4-功能需求fr)。离线数据库、Source Overlay 与项目级 fixture 映射锁有各自的[任务入口](#4-生命周期任务)。[`loomPlan`](#loomplan) 仅为 `unverified` 本地 fixture 生成[规范 JSON 计划](#fr-19-规范-json-计划)，[`loomBuildFixture`](#loombuildfixture) 在固定骨架内[执行 Worker](specs/phase-6-worker-execution.md)；历史验收见 [Phase 6 本地离线汇总](../CHANGELOG.md#phase-6-本地离线汇总验收)。[`fabricBuild` 与 Fabric 任务](#fr-27-fabricbuild-与-fabric-任务)另分默认关闭、本地 preview 和单目标正式来源模式；Linux 服务端验证是独立显式入口，不是通用构建或报告任务。细化设计见 [FR-03 托管 DSL 与不可变模型](specs/phase-1-dsl-and-immutable-model.md)、[FR-05 Source Overlay](specs/phase-3-source-overlay.md)、[FR-14 Mapping Provider SPI](specs/phase-4-mapping-provider-spi.md)和 [FR-26 后端 SPI](specs/phase-8-backend-spi.md)。

## 1. 通用约定

- 插件 ID：`cn.allinmc.loom`。
- Maven 坐标：`cn.allinmc:allinmc-loom:` 加根目录 `VERSION` 文件中的版本。
- 根包：`cn.allinmc.loom`。
- 插件入口：`cn.allinmc.loom.gradle.AllinMcLoomPlugin`。
- 扩展名：`loom`。
- DSL 同时支持 Kotlin DSL 与 Groovy DSL；实现使用 Gradle 托管 `Property`、`ListProperty`、`MapProperty` 和 `ObjectFactory`，避免公开可变字段。
- 插件不在配置阶段请求官方游戏或映射来源、下载/解压/反编译构件或计算大型源树哈希。Gradle 对已声明的 Fabric remap 工具依赖的解析边界见[架构](../ARCHITECTURE.md#fr-27-正式来源构建)。
- 所有可复用解析结果必须绑定数据库快照、锁文件、来源和校验和。

本文标注的实现路径和仓库测试输入供[含实现的完整检出](../CONTRIBUTING.md#实现与证据定位)核对；消费项目中的示例仍在已应用插件的项目中执行。

### 随包 Schema 的离线路径断言

按 [ADR-0007](adr/README.md#adr-0007)，以下四份 `engine` 随包 Schema 使用 Draft 2020-12 路径方言，仓库源文件位置如下：

- `engine/src/main/resources/mapping-lock.schema.json`：fixture 映射锁 v1。
- `engine/src/main/resources/build-plan.schema.json`：规范计划 v1。
- `engine/src/main/resources/planner-input.schema.json`：Planner 输入 v1。
- `engine/src/main/resources/artifact-manifest.schema.json`：构件清单 v1。

随包元 Schema（`engine/src/main/resources/allinmc-path.schema.json`）将路径词汇 `urn:allinmc:loom:vocab:path:v1` 声明为必需。仓内校验用固定的 NetworkNT `1.5.6` 在本地显式注册该方言与 `allinmcPath` 断言，不远程解析。未注册该必需词汇的通用校验器不能直接用这四份 Schema 校验实例；不支持时应拒绝处理，不得忽略路径断言后放行。Schema 只校验文档形状；已有 Java reader 仍承担更严格的语义校验。

这项变更不改变四份 Schema 的资源名或 `$id`、既有 Java reader 入口或公开类型 FQCN，也不改变现有 v1/v2 的 wire 字段、版本或既有合法文档的规范字节。独立正式 Fabric v2 映射锁仍使用标准 Schema（`engine/src/main/resources/fabric-mapping-lock.schema.json`）；版本数据库也仍使用其标准 Schema，仓库的目标记录测试 fixture（`integration-tests/src/test/resources/fixtures/target.schema.json`）不是随包资源。NetworkNT `1.5.6` 已复验离线注册和未注册时明确拒绝；随包资源的实测见 [FR-35 路径处理与分包复验](specs/fr-10b-2h-gradle-candidate-gate.md#路径处理与分包复验2026-11-23)。

## 2. 错误约定

规划器、DSL 校验和执行适配器使用稳定诊断码，并同时提供人类可读解释和结构化字段。Source Overlay 异常还携带 `layer`、`rootIdentity`、`logicalPath`、`fieldPath`（无关字段可为空）以及可读消息，便于 CI 稳定定位根目录和候选。已有诊断码示例：

- `AICL-TARGET-UNAVAILABLE`：请求目标不存在或未被数据库声明支持。
- `AICL-LOADER-NO-RELEASE`：没有可验证的 Loader 发布版本。
- `AICL-JAVA-TOOLCHAIN-MISSING`：缺少所需 Java 角色工具链。
- `AICL-MAPPING-NO-PATH`：没有满足要求的映射路径。
- `AICL-OVERLAY-DUPLICATE`：源覆盖层出现同层重复。
- `AICL-BACKEND-CAPABILITY-MISSING`：后端缺少声明的能力。
- `AICL-CACHE-INPUT-UNDECLARED`：任务使用了未声明的输入。
- `AICL-MINECRAFT-VERSION-MISSING`：缺少 `loom.minecraft.version`。
- `AICL-LOADER-ID-INVALID`：Loader 不在 `fabric`、`forge`、`neoforge` 白名单内。
- `AICL-TARGET-DUPLICATE`：同一 Minecraft/Loader 目标重复声明。
- `AICL-EXECUTION-CONCURRENCY-INVALID`：`loomValidate` 校验的执行并发值不是正整数；fixture 执行策略的诊断见 [`loomBuildFixture`](#loombuildfixture)。
- `AICL-OVERLAY-ROOT-MISSING`：声明的源根不存在或不是目录。
- `AICL-OVERLAY-PATH-ESCAPE`：相对路径、绝对路径或符号链接解析越出源根。
- `AICL-OVERLAY-DUPLICATE`：同层重复逻辑路径。
- `AICL-OVERLAY-FQCN-COLLISION`：不同逻辑路径产生相同 FQCN。
- `AICL-OVERLAY-METADATA-COLLISION`：已知元数据文件出现多个候选。
- `AICL-OVERLAY-READ-FAILURE`：源读取失败；SEC-001 本轮预算合同沿用该码及 `limits.entries`、`limits.depth`、`limits.fileBytes`、`limits.totalBytes` 形式的既有 `fieldPath`，详细限额与诊断见 [Phase 3 §3.3–§3.4](specs/phase-3-source-overlay.md#33-解析算法)，不新增协议字段；SEC-001 已完成窄测、专项及独立只读复核，证据见 [Phase 8 §8.15](specs/phase-8-fabric-target.md#815-fr-27-source-overlay-正式链接线)。
- FR-15 映射错误码：`AICL-MAPPING-CANDIDATE-INVALID`、`AICL-MAPPING-NO-PATH`、`AICL-MAPPING-LOCK-MISMATCH`、`AICL-MAPPING-LOCK-DUPLICATE`、`AICL-MAPPING-CHECKSUM-INVALID`、`AICL-MAPPING-CHECKSUM-MISMATCH`、`AICL-MAPPING-CHECKSUM-UNVERIFIED`、`AICL-MAPPING-PROVENANCE-INVALID`、`AICL-MAPPING-AMBIGUOUS`。
- FR-17 Planner 诊断码：`AICL-TARGET-STATUS-NOT-ALLOWED`、`AICL-TARGET-UNVERIFIED`、`AICL-LOADER-NO-RELEASE`、`AICL-JAVA-TOOLCHAIN-MISSING`、`AICL-MAPPING-NO-PATH`、`AICL-OVERLAY-MISSING`、`AICL-BACKEND-CAPABILITY-MISSING`、`AICL-TARGET-INPUT-DUPLICATE`。

新增或改变错误码需同步 PRD、架构/接口文档和 ADR（如属于重大架构决策）。

<a id="fr-07a-planner-模型与解析边界"></a>

### FR-17 Planner 模型与解析边界

`api-model` 提供不可变 `PlannerRequest`、`PlannerTargetInput`、`PlannerTargetIdentity`、`PlannerMappingIdentity`、`JavaAvailability`、`BackendCapabilitySnapshot`、`PlannerPolicy`、`PlannerResolution`、`ResolvedTarget`、`SkippedTarget`、`PlannerDiagnostic` 和 `PlannerDiagnosticCode`。集合在构造时防御性复制并稳定排序；目标身份包含 Minecraft、Loader、Loader version、backend profile 和映射五字段锁定身份。

`engine` 的 `PlannerTargetResolver` 只消费内存快照与显式 fixture capability，不访问 Gradle API、文件、网络或外部进程。它逐目标检查数据库绑定、状态和 `unverified` 策略、Loader 发行版本、Java host/compiler/runtime/worker、映射决策、Overlay 身份和 backend 能力；单个目标失败只生成 `SkippedTarget`，不会阻断其他目标。默认缺 backend 时返回 `AICL-BACKEND-CAPABILITY-MISSING`。仅当 `requireBackend=false` 且 `requiredBackendCapabilities` 为空时，未提供 backend 的目标才可以通过其余检查进入 resolved；此时 `ResolvedTarget.backend()` 与 `identity.backendProfile()` 均为 `null`，不从数据库名称推断能力，不表示目标可执行。

<a id="fr-07b-内存-dag已通过本地离线验收未发版"></a>

### FR-18 内存 DAG（已通过本地离线验收，未发版）

`engine` 有两个返回 `BuildDagResult` 的静态入口。两者都不读文件、不探测 JDK、不联网、不启动进程，也不调用 Gradle。

- `BuildDagBuilder.build(PlannerRequest request)`：用同一请求解析一次，只展开 `resolvedTargets()`，原解析诊断只传一次。可选节点取自 `backend.plannedNodeTypes`，不从 `capabilities` 推断。未知类型、缺必需前置或需要却未声明 `REMAP` 时，只排除该目标的全部节点和边。没有可展开目标时仍可成功返回空图及已有诊断。
- `BuildDagValidator.validate(BuildDagContext context, List<BuildNode> rawNodes, List<BuildEdge> rawEdges)`：按显式上下文校验原始列表，不从节点反推期望结构。`Success` 携带只读 `BuildDag`（节点、直接边、确定性拓扑序、诊断）；重复节点、非法端点、跨目标边、环等结构错误返回 `Failure`，只携带诊断，无图、无拓扑前缀。

| 身份 | 来源与用途 |
|---|---|
| 节点 ID | `v1:` 加完整目标元组与节点类型按[规格 §2](specs/phase-5-build-dag.md)编码后的 SHA-256。元组包括记录 ID、Minecraft 版本、Loader ID/版本、后端 ID/profile 版本及选中映射五字段；显示用 `targetId` 不用于判等。 |
| 节点输入 | 在目标元组之外，从同一 `request.database()` 取 `schema / snapshotId / contentSha256`，并记录解析所得 Overlay 内容摘要。Java 要求来自版本记录，可用值来自调用方，分四栏：host（`hostMin / hostJava`）、compiler（`compiler / compilerJavas`）、worker（`worker / workerJavas`）、runtime（`runtime / runtimeJavas`）。可用值不代表已选 JDK；单改这些输入不改变节点 ID。 |
| 整体计划身份 | 节点 ID 不是缓存键。FR-18 不序列化或散列整个计划；`planSha256` 由 FR-19 定义。 |

<a id="fr-07c-规范-json-计划"></a>

### FR-19 规范 JSON 计划

`engine` 的静态 Java 入口 `BuildPlanBuilder.build(PlannerRequest request, String planId)` 返回 `api-model` 的 `BuildPlanResult`。调用方提供匹配 `[A-Za-z0-9][A-Za-z0-9._-]{0,127}` 的 `planId`；非法 ID 抛出 `IllegalArgumentException`，不返回图诊断，引擎也不代为生成 ID。

- **成功**：通过 `BuildPlanResult.Success` 的 `plan()` 取得只读 `BuildPlan`，再调用 `planId()`、`planSha256()`、`contentBytes()` 或 `jsonBytes()`。修改返回的字节不影响计划。空请求、全部跳过或全部排除只要形成合法空图，仍可成功，并保留请求的数据库身份。
- **整图失败**：`BuildPlanResult.Failure` 的 `diagnostics()` 只返回非空、有序的结构化诊断；没有计划、JSON 字节、摘要或拓扑前缀。

`jsonBytes()` 返回完整 JSON，顶层仅有 `content`、`planId`、`planSha256`。`contentBytes()` 是 `content` 对象从 `{` 到 `}` 的确切规范 UTF-8 字节，包含值为 `1` 的 `schemaVersion`，不含 `planId` 或 `planSha256`。`planSha256()` 是这些字节的 SHA-256，以 64 个小写十六进制字符表示。只换合法 `planId` 会改变完整 JSON，不改变正文或摘要。该摘要不同于节点 ID、映射文件内容摘要和映射决策摘要，也不是构件缓存键或签名。

对象键按 Java 字符串自然序排列，使用标准 JSON 转义，无 BOM、缩进或末尾换行；不做 Unicode 归一化，不受默认 locale 影响。正文绑定请求的数据库身份、解析目标的映射决策摘要、Overlay 摘要、Java 四角色的要求与可用值，以及校验后的图。

数据库、Overlay 和选中映射的内容 SHA-256 在 JSON 中统一为小写。只改数据库或 Overlay 摘要的大小写不改变正文；若选中映射摘要的原始拼写已改变 FR-18 图的节点 ID，FR-19 保留该 ID，不根据小写后的 JSON 重算，也不保证两个计划摘要相同。

`requestedTargets` 保留重复声明；`resolvedTargets` 包含其后被 FR-18 排除的目标，`skippedTargets` 和 `excludedTargets` 分别记录 FR-17 的跳过和 FR-18 的排除。节点按完整目标元组关联，`topologicalOrder` 保留 FR-18 的完整顺序；顶层 `diagnostics` 不重复追加分组诊断。全部字段与数组顺序见 [v1 投影表](specs/phase-5-build-plan-json.md#v1-java-与字节契约)。

## 3. 公共插件与 DSL

### Gradle 插件

- **方法 / ID**：`Plugin<Project>` / `cn.allinmc.loom`
- **行为**：注册 `loom` 扩展、`loomValidate`、`loomValidateDatabase`、`loomUpdateDatabase`、`loomResolveSources`、`loomPlan`、`loomBuildFixture`、`loomUpdateLock` 及固定可发现的 Fabric 任务；`loom.fabricBuild.enabled` 默认关闭，控制 Fabric 执行而非任务注册。`loomPlan` 和 `loomBuildFixture` 保持 fixture 语义；Fabric 链不是通用 `loomBuild`。
- **实现类**：`cn.allinmc.loom.gradle.AllinMcLoomPlugin`
- **错误**：插件配置违反约束时，在任务执行或声明值校验边界报告结构化诊断；不在配置阶段执行下载或大型 IO。

### `loom {}` 扩展

- **请求**：`minecraft`、`loaders`、`mappings`、`sources`、`execution`、`cache`、`database`、`planner` 和 [`fabricBuild`](#fr-27-fabricbuild-与-fabric-任务)。`minecraft.version` 声明单个版本；[`planner` 槽位](#fr-21-fixture-槽位)的多目标演练不是多版本构建 DSL。
- **最小示例**（只验证声明形态，不表示该组合受支持）：

```kotlin
loom {
    minecraft { version = "1.21.1" }
    loaders { fabric() }
}
```

- **响应**：扩展值在 `loomValidate` 任务边界转换为不携带 Gradle 对象的不可变快照；具体目标由后续锁定版本数据库解析。
- **默认值**：`execution.parallel=true`、`maxWorkers=8`、`maxProcesses=3`、`maxLegacyProcesses=1`、`failFast=false`、`mappings.policy=auto`、`cache.enabled=true`。
- **错误**：缺少 Minecraft 版本、重复目标、非法 Loader ID、非法并发值必须给出稳定错误码和字段路径。

<a id="loomplannerinputfr-08a"></a>

### `loom.planner.input`（FR-20）

- **类型**：Gradle 托管 `RegularFileProperty`，通过 `loom { planner { input.set(...) } }`（或等价 Groovy DSL）声明，作为 [`loomPlan`](#loomplan) 的必需 `@InputFile`。
- **默认路径**：项目目录下的 `fixtures/allinmc-loom.planner.json`；配置阶段不读取文件内容。
- **格式边界**：只接受 `schemaVersion: 1` 的本地 UTF-8 JSON fixture。任务执行时，`PlannerFixtureLoader` 显式投影字段，并用 `engine` JAR 随包的 JSON Schema（仓库源文件 `engine/src/main/resources/planner-input.schema.json`）离线检查形状，最终返回不携带 Gradle 对象的不可变 `PlannerRequest`。禁止未知字段、时间、随机 ID、工作区 ID 和机器绝对路径。
- **验证边界**：fixture 数据库记录只允许 `unverified`。映射摘要是 fixture 声明；校验其格式，但不读取映射文件或核验实际映射字节，不构成真实 Minecraft/Loader/backend 支持证据。

<a id="fr-08b-fixture-槽位"></a>

### FR-21 fixture 槽位

`loom.planner.target(String minecraftVersion, String loaderId)` 声明一个供 [`loomBuildFixture`](#loombuildfixture) 使用的槽位。槽位键是 `(minecraftVersion, loaderId)`，不从 `loom.minecraft.version`、`loom.loaders.ids` 或 fixture 自动推导，也不是正式多版本 DSL。版本须匹配 `[A-Za-z0-9][A-Za-z0-9._-]{0,63}`，Loader ID 仅接受 `fabric`、`forge`、`neoforge`；非法或重复声明在配置时报 `AICL-EXECUTION-SLOT-INVALID`（`loom.planner.target`）。

在已应用插件的项目中，将仓库的双目标测试 fixture `integration-tests/src/test/resources/fixtures/planner-input-valid.json` 复制为 `fixtures/allinmc-loom.planner.json`，在 Kotlin 或 Groovy 构建脚本中声明两个槽位，再运行 `loomBuildFixture`。也可通过 FR-20 的 `loom.planner.input` 覆盖输入路径。示例版本是未验证的演练记录，不代表实际 Fabric 支持。

```kotlin
loom {
    planner {
        target("1.20.1", "fabric")
        target("1.21.1", "fabric")
    }
}
```

<a id="离线-fixturecatalog-示例fr-06c"></a>

### 离线 `fixtureCatalog` 示例（FR-16）

在已应用 `cn.allinmc.loom` 的项目中，把仓库测试输入目录 `integration-tests/src/test/resources/fixtures/` 中的 `mapping-catalog.json`、`version-database.json`、`version-database.json.sha256` 和 `target.schema.json` 原样放入项目的 `fixtures/` 目录，任选一种写法。`test-minecraft/fabric` 对应数据库中的 `test-unverified-fabric`，只是演练记录，不代表 Fabric 支持。此示例演示 FR-16 映射锁，不调用 FR-18 构图入口，也不执行任何 DAG 节点。

```kotlin
// build.gradle.kts
val inputsDir = layout.projectDirectory.dir("fixtures")
loom {
    minecraft { version.set("test-minecraft") }
    loaders { fabric() }
    database {
        snapshot.set(inputsDir.file("version-database.json"))
        digest.set(inputsDir.file("version-database.json.sha256"))
        schema.set(inputsDir.file("target.schema.json"))
    }
    mappings { fixtureCatalog.set(inputsDir.file("mapping-catalog.json")) }
}
```

```groovy
// build.gradle
def inputsDir = layout.projectDirectory.dir('fixtures')
loom {
    minecraft { version.set('test-minecraft') }
    loaders { fabric() }
    database {
        snapshot.set(inputsDir.file('version-database.json'))
        digest.set(inputsDir.file('version-database.json.sha256'))
        schema.set(inputsDir.file('target.schema.json'))
    }
    mappings { fixtureCatalog.set(inputsDir.file('mapping-catalog.json')) }
}
```

`fixtureCatalog` 是无默认值的 `RegularFileProperty`。v1 目录表是最多 4 MiB 的本地 UTF-8 JSON；映射字节取自候选的 `contentBase64`，不访问 `sourceUri`。本批次只接受 `auto` 更新策略。首次生成及故障处置见[运维手册](OPERATIONS.md#离线映射锁首次启用与故障处置)。

## 4. 生命周期任务

### `loomValidate`

- **方法 / 任务**：Gradle task
- **请求**：当前项目的托管 `loom` 声明。
- **响应**：无锁且未声明 fixture 时只校验 DSL。声明 fixture 但缺锁时报 `AICL-LOCK-MISSING`；有锁时要求本地 fixture 和数据库输入，按 LOCKED 重放全部请求目标，核对选中内容、来源证明、能力和有序转换链。失败不回退到 AUTO；成功或失败均不改锁字节或修改时间。
- **错误**：返回稳定错误码和字段路径，例如 `AICL-MINECRAFT-VERSION-MISSING` / `loom.minecraft.version`。

### `loomValidateDatabase`

- **方法 / 任务**：Gradle task
- **请求**：托管 `loom.database` 的本地 UTF-8 JSON 快照、SHA-256 摘要文件和 Schema。`loom.database.schema` 默认读取消费项目下的 `schemas/target.schema.json`；仓库测试 fixture `integration-tests/src/test/resources/fixtures/target.schema.json` 仅是本仓库测试输入的位置。
- **响应**：Schema、provenance、摘要和状态校验结果，并生成当前调用的摘要输出。
- **错误**：输入字节、Schema、来源、状态或 Java 角色不合法时返回稳定诊断。

### `loomUpdateDatabase`

- **方法 / 任务**：显式 Gradle task
- **请求**：声明的本地数据库快照和摘要文件。
- **响应**：复制并重新发布到当前调用唯一工作区的不可变快照与摘要，不联网、不启动外部进程，也不覆盖既有输出。
- **错误**：输入校验失败或输出无法写入时失败，不静默更新远程数据。

### `loomResolveSources`

- **方法 / 任务**：Gradle task
- **请求**：托管 `loom.sources` 声明、当前目标 ID、Minecraft 版本族和 Loader。
- **响应**：当前调用唯一工作区中的稳定 Source Overlay manifest，记录固定高到低层顺序 `TARGET`、`LOADER`、`VERSION_FAMILY`、`SHARED`、选中项、shadowed 项、策略和 SHA-256。任务只纳入与当前 versionFamily、loaderId、targetId 匹配的声明；shared 根始终兼容。
- **错误**：返回 `AICL-OVERLAY-ROOT-MISSING`、`AICL-OVERLAY-PATH-ESCAPE`、`AICL-OVERLAY-DUPLICATE`、`AICL-OVERLAY-FQCN-COLLISION`、`AICL-OVERLAY-METADATA-COLLISION` 或既有 `AICL-OVERLAY-READ-FAILURE`。SEC-001 的解析预算、流式摘要及超限诊断合同见 [Phase 3 §3.3–§3.4](specs/phase-3-source-overlay.md#33-解析算法)，该问题已通过窄测、专项及独立只读复核确认修复；只约束解析动作，不承诺约束任务动作前的 `@InputFiles` 指纹，也不改变 canonical manifest 身份或增加 DSL。

### `loomPlan`

- **方法 / 任务**：插件在配置阶段以固定 `TaskProvider<LoomPlanTask>` 惰性注册任务，只连接托管输入、输出和 `planId` 的 Provider，不读取 fixture，不按计划创建任务或依赖。
- **请求**：任务执行时读取 `loom.planner.input` 指向的本地 fixture，使用 `PlannerFixtureLoader.load(Path)` 和 `BuildPlanBuilder.build(request, planId)`；不从真实数据库、锁文件、Overlay 或 backend 组装请求。单独运行 `loomPlan` 不需要声明 fixture 槽位。
- **输出**：成功时同目录暂存完整的 [v1 `BuildPlan` JSON](#fr-19-规范-json-计划)，再原子移动到 `build/allinmc-loom/plans/<invocation-workspace>/build-plan.json`（默认构建目录下的 `@OutputFile`）。`planId` 来自调用级唯一工作区，只出现在 JSON 外层；相同输入的正文与 `planSha256` 可复现，不同调用不复用输出目录。任务默认不使用构建缓存。
- **输入错误**：必需的 `@InputFile` 缺失时，Gradle 可在 `TaskAction` 前报告自身的输入校验错误。进入任务动作后，由 loader 报告的 fixture 读取、解析或校验错误使用 `AICL-PLANNER-INPUT-INVALID`（`field=planner.input`）。
- **规划与输出错误**：输入错误或 Planner 整图失败在写出前终止；整图失败保留 Planner 诊断的 `code`、`field` 和 `message`，不发布部分计划。单个目标被跳过或排除不等于整图失败。输出 I/O 异常（含文件系统不支持原子移动）使用 `AICL-PLANNER-OUTPUT-WRITE-FAILED`（`field=planner.output`），不降级为非原子写入；其他未归类的运行时异常使用 `AICL-PLANNER-EXECUTION-FAILED`（`field=planner`）。
- **当前边界**：FR-20 只适配离线 fixture，不使用 Worker、不创建执行期动态任务图、不执行构建节点，也不接入真实 Minecraft/Loader backend、真实映射源或构件发布。Configuration Cache 与 Isolated Projects 已在当前基线验证。

### `loomBuildFixture`

- **方法 / 任务**：本地 fixture 演练入口，沿用 FR-21 的固定骨架。配置阶段为每个[已声明槽位](#fr-21-fixture-槽位)注册 12 个静态任务，执行阶段不注册任务或依赖。FR-22 接入的 [Worker 执行](../ARCHITECTURE.md#fr-22-worker-隔离与并发预算)已通过本地离线验收，未发版。
- **请求**：只消费本项目本次调用由 [`loomPlan`](#loomplan) 生成的计划。计划检查用同一 fixture 防御性重放一次，校验后发布受检原字节；不接受外部路径或其他项目、其他调用的输出。计划中请求的目标（含跳过或排除项）必须与已声明槽位一一匹配。
- **执行策略**：只取当前项目 `loom.execution` 的 `parallel`、`maxWorkers`、`maxProcesses` 和 `failFast`，沿用上述 DSL 默认值。fixture 的 `snapshot.execution` 只用于规划，不覆盖执行策略；`maxLegacyProcesses` 不参与本任务限流。
- **并发上限**：每个项目、每次 Gradle 调用独立计算；配额值须在项目普通 DSL 配置期间声明，配置完成时定稿。逻辑上限 `L = parallel ? maxWorkers : 1`；`processIsolation` 节点同时占一个逻辑槽和一个进程槽，最多 `min(L, maxProcesses)` 个在途。`maxProcesses` 不统计存活 JVM 或空闲 Worker daemon，也不是整机上限。Gradle 自身的 `--max-workers` / `org.gradle.workers.max`、任务图和可用资源仍约束实际并发；配额不保证达到上限，也不保证顺序。
- **策略校验**：`maxWorkers` 和 `maxProcesses` 都必须是正整数，即使 `parallel=false`、无 `COMPILE` 节点或计划为空也一样。无效值在任务图准备或计划检查时以 `AICL-EXECUTION-POLICY-INVALID` 和准确字段路径（`loom.execution.maxWorkers` 或 `loom.execution.maxProcesses`）拒绝；不发布受检计划或节点状态，不提交 Worker。单独运行 `loomPlan` 不受此守门影响。
- **默认失败策略（`failFast=false`）**：预期 fixture 失败原子写入私有 `FAILED`，但节点 Gradle 任务仍成功。只有实际直接边传播阻断；后继记为 `BLOCKED`，其 `blockedBy` 只列出导致阻断的实际直接前置 ID。独立目标无需 `--continue` 即可继续；状态齐备后由聚合按 `(slotToken, type, nodeId)` 稳定汇总，并以 `AICL-EXECUTION-FIXTURE-NODE-FAILED` 失败。
- **主动停止（`failFast=true`）**：合法计划照常受检；发生预期 fixture 失败时，Worker 先原子发布同格式的私有 `FAILED`，再以 `AICL-EXECUTION-FIXTURE-NODE-FAILED` 抛出异常（附槽位、节点身份和 `failFast` 上下文），使所属 Gradle 节点任务真正失败。有失败依赖的后继和聚合不执行，不补写未运行节点的 `BLOCKED`。停止遵循 Gradle 原生规则：`--continue` 允许无失败依赖的工作继续。插件不改写该选项，不取消已开始的工作，也不保证某个独立节点尚未开始。
- **真实异常**：无效计划、目标不匹配和内部状态无效分别报告 `AICL-EXECUTION-PLAN-INVALID`、`AICL-EXECUTION-TARGET-MISMATCH` 或 `AICL-EXECUTION-STATE-INVALID`；缺少必需文件或意外的 Worker 错误也可能由 Gradle 报告。两种失败策略都不会把这些异常或发布失败记作业务 `FAILED`。
- **当前边界**：只演练 `unverified` 本地 fixture，不证明真实 Minecraft、Loader 或后端受支持。不选真实工具链、不生成模组 JAR，不注册正式 `loomBuild`、`loomBuildTarget`、`loomVerify` 或 `loomReport`，不提供构件缓存、发布或公共执行报告。未新增公共 DSL、任务、隔离选项或状态字段；内部任务名与状态文件不是公共契约。

<a id="fr-09b-engine-内部构件发布协议"></a>

### FR-24 engine 内部构件发布协议

FR-24 当前只提供 `engine` 内部 Java API，不新增 Gradle DSL、任务或公共缓存配置。调用方显式构造 `ArtifactPublicationRequest`，提供对象根、单级 `invocationId`、单级 `targetToken`、可选已知 SHA-256、受控 JAR `Limits` 和 `AUTO` / `SHARED` / `PRIVATE` 模式；`ArtifactPublisher` 返回包含存储范围、相对引用、长度和实际摘要的 `ArtifactPublicationResult`。

- 调用目录在 `invocations/<invocationId>/` 通过 owner marker 排他认领；目标目录下固定创建 `work/` 与 `outputs/`。路径祖先、目录类型和符号链接均使用 NOFOLLOW 语义检查。
- 暂存 JAR 必须位于当前目标 `work/`，通过普通文件、大小、中央目录、`META-INF/MANIFEST.MF`、条目数量/名称长度和 SHA-256 校验；已知摘要只用于实际内容复验，不建立输入键到产物索引。
- `SHARED` 在同一 FileStore 使用不覆盖的硬链接 create-if-absent 竞争，终点已存在时复验长度、摘要和格式；损坏对象、权限、空间和未知 I/O 失败闭锁。`AUTO` 只在明确共享不支持或跨 FileStore 时降级到当前目标 `outputs/` 私有副本。
- 共享对象和私有副本均在返回前复验，发布成功后删除当前暂存别名；FR-24 不提供 manifest、恢复、GC、远程缓存、正式 `loomBuild` 或真实工具链。

<a id="fr-09c-engine-内部调用清单与故障恢复协议"></a>

### FR-25 engine 内部调用清单与故障恢复协议

FR-25 仅提供不依赖 Gradle 的 engine 内部协议。C1/C2 已实现每个调用/目标的不可变清单模型、规范 JSON 编解码、随包 Schema、同目录 pending、最终不覆盖 finalize、只读恢复分类和显式 abandon；C3 已完成 Linux 独立进程中断/重启、故障注入及同输入/不同输入各 32 JVM 压力验收。清单使用 FR-24 的调用/目标身份、相对 artifact 引用、存储范围、长度、SHA-256 和最小稳定输入身份，不包含绝对路径、PID、机器名、时间或随机值。

- 状态只允许 `PREPARED`、`VERIFIED`、`COMMITTED`、`FAILED`；最终清单不可回退或覆盖。相同最终清单的重复 finalize 是幂等成功，冲突或损坏清单失败闭锁。
- 重启恢复默认只读，返回 `COMMITTED`、`INCOMPLETE`、`CORRUPT` 或 `UNKNOWN`；不根据 PID、mtime、目录年龄或进程存活猜测所有权，不自动接管、续跑、删除或 GC。
- 显式 `finalize` 必须重新校验 owner marker、清单归属、artifact 路径、普通文件类型、长度、SHA-256 和 JAR 格式；显式 `abandon` 只删除当前调用明确绑定的临时清单/暂存路径，保留共享对象、已提交副本和其他调用。清理失败必须可观察且不得伪装成完全成功。
- 本批次已验收 Linux 独立进程半写/started 后中断、清理失败注入、无效动作非零退出、恢复分类、清理隔离，以及同输入/不同输入各 32 个独立 JVM 压力；Windows NTFS 和 macOS APFS 列为后续补验。不接正式 `loomBuild`、Gradle DSL、远程缓存或公共报告。详见 [FR-25 规格](specs/phase-7-invocation-recovery.md)。

### `loomBuild`

- **状态**：[FR-43 的计划入口](specs/fr-13b-unified-tasks.md)，尚未注册为 Gradle 任务，不是当前可运行命令。
- **计划请求**：已解析目标及其计划。
- **计划响应**：每个成功目标的已校验不可变构件和调用清单。
- **计划错误语义**：独立目标按 `failFast` 策略隔离失败；依赖失败阻断后继节点。

### `loomVerify`

- **状态**：[FR-43 的计划入口](specs/fr-13b-unified-tasks.md)，尚未注册为 Gradle 任务，不是当前可运行命令。
- **计划请求**：构件、清单、锁文件和元数据。
- **计划响应**：校验结果与稳定诊断。
- **计划错误语义**：格式、校验和、来源、元数据或声明能力不匹配时失败。

### `loomReport`

- **状态**：计划接口，未注册为 Gradle 任务；不是当前可运行的命令。范围见 [FR-42](PRD.md#fr-42) 和 [FR-43](PRD.md#fr-43)。
- **计划请求**：当前调用的计划、事件和结果。
- **计划响应**：机器可读 JSON 报告与人类可读摘要。
- **计划约束**：报告写入仅允许当前调用的唯一目录。当前可用的输出按具体入口读取，如 [`loomPlan` 的 fixture 计划](#loomplan)与 [Fabric 任务的调用清单](#fr-27-fabricbuild-与-fabric-任务)；它们不是通用执行报告。

### `loomUpdateLock`

- **方法 / 任务**：显式 Gradle task
- **输入**：当前项目全部请求目标、版本数据库及其摘要和 Schema、本地 fixture 目录表。
- **行为**：使用 AUTO 对全部目标重新选择，校验选中候选的实际字节；全部成功才创建或原子替换 `gradle/allinmc-loom.lock`。同字节不替换。合法旧锁可显式更新，损坏或未知版本的旧锁不能覆盖。
- **诊断**：锁错误包含稳定错误码和 `fieldPath`。`AICL-LOCK-` 前缀下的 `MISSING`、`INPUT`、`TARGET` 用于缺锁、输入或目标绑定错误；`VERSION`、`FORMAT`、`DIGEST` 用于锁版本、结构或自摘要错误；`DRIFT` 表示锁与当前输入有漂移；`UNSAFE-PATH`、`CONFLICT`、`PUBLISH` 分别表示路径不安全、并发冲突和发布失败。数据库与映射解析错误保留原码和字段；涉及目标时结合 `recordId` 排查。

## 5. SPI

### `MappingProvider`

```java
public interface MappingProvider {
    String id();
    MappingSupportResult supports(MappingRequest request);
    MappingResolution resolve(MappingRequest request);
}
```

FR-14 已提供不依赖 Gradle API 的 `MappingRequest`、`MappingSelection`、`MappingSupportResult`、`MappingTransformationStep`、`MappingCandidate`、`MappingResolution`、`MappingErrorCode` 和 `MappingException`。FR-15 增加 `MappingSelectionMode`、`MappingScore`、`MappingCandidateEvaluation`、`MappingResolutionDecision` 以及 engine 层的 `MappingContentSource`、`MappingResolver` 和独立决策 canonical 序列化；解析器只接受受控 fixture 字节，执行 provider/命名空间/能力/转换路径过滤、来源绑定、实际 SHA-256 验证、锁定五字段精确匹配和 `declared-priority-v1` 自动评分。`MappingProvider` 的 `supports/resolve` 语义保持不变。FR-16 复用该解析器重放选中映射，不把 AUTO 决策摘要当成锁身份，不引入真实 provider、网络或重映射。

<a id="fr-10a-engine-内部-backend-spi"></a>

### FR-26 engine 内部 Backend SPI

FR-26 已在 `api-model` 提供不依赖 Gradle 的不可变 backend 请求、能力、四角色工具链描述、typed `BackendStep`、`BackendResolution`、`BackendException` 和稳定 `AICL-BACKEND-*` 诊断；`engine` 提供显式 `FixtureBackendRegistry` 与 `FixtureBackendResolver`。fixture resolver 只验证目标/profile/Loader、Java 最低要求、能力、remap 决策和步骤拓扑，不联网、不读文件、不启动进程，不代表真实 Minecraft/Loader 支持。

能力集合、backend ID、步骤 ID 和前置关系均稳定排序并防御复制；未知能力、重复/未知前置、循环、能力/工具链/remap 冲突均失败闭锁。FR-26 不接正式任务图；真实 Fabric 目标另见 [FR-27 专用任务](#fr-27-fabricbuild-与-fabric-任务)。

<a id="fr-10b-第一阶段-fabric-fixture-契约"></a>

### FR-27 第一阶段 Fabric fixture 契约

第一阶段只提供纯值模型与 engine 内部 fixture 解析边界，不新增正式 Gradle 任务或真实 Fabric 支持声明。`FabricMetadataLoader` 从调用方提供的离线 `InputStream` 严格解析官方 Minecraft 与 Fabric Meta fixture：官方记录必须精确匹配 Minecraft `1.21.11`、`release`、ISO `releaseTime`、Java 21，以及 client/server artifact 的 URL、大小和 SHA-1；Fabric Meta 必须精确匹配 Loader `0.20.1`、`stable`、Intermediary `1.21.11`、launcher 主类和库。两类记录都必须有可验证的 provenance source URI 与 40/64 位声明摘要；未知字段、`latest`、版本漂移、占位 Intermediary、非法 URL/摘要或不稳定 Loader 均以稳定 `AICL-FABRIC-METADATA`/`AICL-FABRIC-META` 诊断拒绝。

`FabricTargetResolver` 绑定上述目标、四角色工具链和 `MappingProviderBinding`：compiler、worker、runtime Java 必须不低于 21，缺失角色返回 `AICL-BACKEND-TOOLCHAIN-MISSING`；映射 provider 必须是 Fabric 前缀，版本必须为 `1.21.11`，checksum 必须声明 `sha256:` 身份，目标命名空间仅允许 `intermediary` 或 `named`。`RealFabricBackend` 在这条 fixture 路径生成可解释的 typed steps 与 remap decision，不下载、缓存、读取真实构件字节、执行 compile/package/remap、启动进程或接入正式任务。

`FabricBuildResult` 只有两个状态：`FIXTURE_ONLY` 与 `FAILED`。fixture 解析成功返回 `success=true`、`FIXTURE_ONLY`/`UNVERIFIED`，不提交 `COMMITTED` 清单且 `artifact` 为空；任何失败返回 `FAILED`，不提交清单且不携带构件。该结果不是构件发布结果，也不构成真实 Minecraft/Fabric/backend 支持；该批 fixture 验收不覆盖正式 Gradle 任务、compile/package/remap、Minecraft 进程、FR-24、FR-25 正式接线和 client/server smoke。

<a id="fr-10b-2b2d-engine-执行边界"></a>

### FR-27 的 FR-29–FR-31 engine 执行边界

FR-29–FR-31 只增加不依赖 Gradle 任务图的 engine 执行边界，所有网络与文件访问均通过注入式 transport、调用级工作区和显式对象根进入，不能在配置阶段运行。`FabricExecutionMetadataLoader` 读取 Mojang manifest、精确 version JSON 和 Fabric Meta；`JdkFabricExecutionTransport` 使用 HTTPS、禁止重定向并限制流式响应。`FabricProvenanceRecord`/`FabricProvenanceVerifier` 绑定来源 URI、声明摘要、实际摘要、验证阶段和 parser 版本。

`FabricExecutionPlan` 是由配置纯值投影出的不可变执行输入，不携带 Gradle 对象。`FabricInvocationWorkspace`、`FabricImmutableObjectStore`、`FabricArtifactDownloader`、`FabricArtifactVerifier` 和 `FabricArtifactExecution` 在调用/目标唯一目录中执行下载、长度、SHA-1/SHA-256、ZIP/JAR 和符号链接校验，并以不可覆盖对象语义保存结果；这不是 FR-24 正式发布接线。

`FabricMappingProvider` 通过 Fabric Meta v2 选择 stable Intermediary/Yarn，构造受控 Maven URL，校验 `.sha256` sidecar、实际 Tiny/Tiny v2 namespace header，并输出 `MappingCandidate`、provenance 和 transformation path；`MappingResolver` 复用实际 header 校验。该 engine 批次不改变 `fixture://` 的 v1 锁；[正式来源任务](#fr-27-fabricbuild-与-fabric-任务)使用独立 v2。真实映射转换与 remap 使用批准的 mapping-io 0.7.1 + tiny-remapper 0.15.0，仅在 process-isolated Worker 中执行，不进入 engine implementation 或公共 DSL。

<a id="fr-10b-2e-编译重映射与打包-contract"></a>

### FR-32 编译、重映射与打包 contract

FR-32 已从 engine 纯值契约接入 opt-in 正式任务。`api-model` 的 `FabricCompileRequest`、`FabricRemapRequest`、`FabricRemapResult` 及相关构件、mapping、namespace、toolchain 值对象绑定 Overlay manifest digest、游戏/依赖构件、mapping facts、compiler/worker/runtime Java、release、classpath、processor 和参数白名单；canonical identity 不写绝对路径、PID、时间、调用 ID 或 Gradle 对象。模型构造时执行空值、摘要、列表/映射不可变性和正数 release 等输入校验。

`FabricCompileWorkAction` 使用 Gradle 公共 `JavaToolchainService`/`JavaLauncher`，以 `processIsolation()` 在 Worker 内通过 `ToolProvider` javac 编译；默认 release 为 21。`FabricRemapEngine` 根据 `FabricNamespaceFacts.sameNamespace()` 得出 `NOT_REQUIRED` 或 `REQUIRED`，拒绝声明决策与事实冲突；真实 remap 仅在 process-isolated Worker 使用 tiny-remapper 0.15.0 + mapping-io 0.7.1。正式 Worker 在调用独占 raw/staged JAR 中执行归档规范化：原名排序、固定 0 时间与 DEFLATED 级别，条目内容保持且有界验证实际长度/CRC；关闭后才对实际归档计算 SHA-256/长度，既有 remap-result 及下游身份绑定该实际字节。preview/probe、直接源根选择、任务、DSL 与协议均不变。跨时刻固定输入窄测由两处摘要断言红转 1/1 绿，离线专项 24/24，全量离线 878 项通过、2 项原联网 opt-in 按预期跳过，无失败或错误（专项已包含）。42/42 个 Gradle 动作实际执行，Checkstyle Main/Test、Spotless、`validatePlugins` 均通过；限定代码的只读防御复核无阻断，不是整仓审计，见 [§8.15](specs/phase-8-fabric-target.md#815-fr-27-source-overlay-正式链接线)；不据此声明公网复跑、游戏运行或离线复用。

`FabricPackageRequest`、`FabricPackageContract`、`FabricPackageVerifier`、`FabricPackageResult`、`FabricPackageStatus`、`FabricPackageFailure` 和 `FabricPackageException` 定义确定性 JAR package：entry 名称规范化并排序，生成固定 manifest，固定时间戳为零，统一 DEFLATED 压缩；关闭后复验 JAR 结构、manifest、长度和 SHA-256，拒绝重复 entry、非法路径和符号链接。成功结果状态固定为 `VERIFIED`，随后由 FR-33 workflow 发布并提交 `COMMITTED`；失败只清理当前 staging 并返回稳定 code/fieldPath。

<a id="fr-10b-2f-发布编排"></a>

### FR-33 发布编排

`FabricPublicationRequest`、`FabricPublicationSummary`、`FabricPublicationSummaryCodec`、`FabricPublicationWorkflow` 和 `FabricPublicationWorkflowResult` 消费已验证的 `FabricPackageResult`。workflow 复用 FR-24 `ArtifactPublisher` 发布不可变 artifact，复用 FR-25 `ArtifactManifestPublisher` 写入 `VERIFIED` pending 清单并以不覆盖语义提交 `COMMITTED`；最终清单中的路径、存储范围、长度和 SHA-256 必须与发布结果一致。

Fabric 摘要以当前 invocation/target 目录下的规范 sidecar 保存，记录 target、toolchain、mapping、provenance、compile/remap/Overlay identity、input/plan 摘要和 artifact 结果事实。摘要协议拒绝未知字段、重复键、BOM、尾随 JSON、绝对路径、PID、时间和随机 UUID；它不改变通用 FR-25 manifest v1，也不把摘要 digest 冒充 input key、plan digest 或 artifact digest。失败只返回稳定 `AICL-FABRIC-PUBLICATION-*` 诊断，不产生新的 `COMMITTED` 清单。

FR-33 已由 opt-in Fabric 任务链调用，真实 tiny-remapper 只通过 gradle-plugin 内部 process-isolated Worker 执行，依赖版本固定为 0.15.0/0.7.1 并记录 verification metadata；不接正式通用 `loomBuild` 或 Minecraft 进程。

<a id="fr-10b-fabricbuild-与-fabric-任务"></a>

### FR-27 `fabricBuild` 与 Fabric 任务

`loom.fabricBuild` 默认 `enabled = false`；任务固定可发现，禁用时构建入口跳过，不准备输入、不解析 Fabric 工具依赖或输出构件。启用的 `mode = 'local'` 保留本地 `inputArtifact`/`mappingFile` preview，复用 `loomFabricCompile → loomFabricRemap → loomFabricPackage → loomFabricPublish → loomBuildFabric`；既有 [本地验收](specs/phase-8-fabric-target.md#813-fr-27-受控本地验收记录) 不覆盖正式来源模式。

正式来源模式仅接受 Minecraft `1.21.11` + Fabric Loader `0.20.1`。Groovy DSL：

```groovy
loom {
    minecraft { version = '1.21.11' }
    loaders { fabric() }
    fabricBuild {
        enabled = true
        mode = 'real'
        compilerRelease = 21
        targetNamespace = 'intermediary'
        sourceRoots = ['src/main/java']
    }
}
```

- `loomUpdateFabricMappingLock` 只在显式运行时更新独立 v2 `gradle/allinmc-loom.fabric-mapping.lock`。`loomUpdateLock`、`loomValidate` 的 v1 fixture 锁语义和 `loomBuildFixture` 不变。
- `loomBuildFabric` 在 `real` 模式前置 `loomFabricPrepare`，只读重放 v2 锁，不隐式更新。准备任务在执行期输出已校验的 client、Loader、编译依赖及来源 facts，server 只记录 descriptor。Java 源使用 `official` 命名空间，产物为 `intermediary`；不提供 Yarn/named 编译视图。
- 此模式仅支持在线执行；`--offline` 以 `AICL-FABRIC-OFFLINE` 稳定失败，不支持锁定正式输入的离线复用。失败不提交新的 `COMMITTED`；该状态只表示构件发布，不是游戏运行或支持证明。第一切片的历史结果见[§8.14](specs/phase-8-fabric-target.md#814-fr-27-第一正式来源切片)。

#### WCPE 布局的 client JAR 在线复用（FR-45）

- 对已合法启用的 `real` 构建，运行 `./gradlew loomBuildFabric -PloomWcpeCacheReuse=true` 才尝试复用。默认根为本次 Gradle User Home 下的 `caches/fabric-loom`；可在 Gradle 的 `gradle.properties` 设置 `systemProp.fabric.loom.cache.dir` 为已有 WCPE 缓存的绝对根目录，或传等价的 `-Dfabric.loom.cache.dir`。未设置或空值采用默认根；非空但不可用的覆盖值不转去默认根。
- `loomFabricPrepare` 在线通过官方声明和 v2 映射锁复验后，只尝试该根下的 `1.21.11/minecraft-client.jar`。精确原件命中最多省一次 client GET，仍需联网完成其余请求；缺失、不安全或校验失败则按原规则官方下载。缓存和锁不写回，命中不改变规范构件身份。`--info` 可查看命中或回退原因；移除该 `-P` 即恢复原下载路径。
- 不用于 `local`、锁更新或服务端运行输入。若服务端命令按既有依赖先构建模组，该构建的 `loomFabricPrepare` 仍遵守上述开关。WCPE 缓存路径兼容不是旧插件、DSL、任务、Yarn 或派生物兼容，见 [FR-45 主规格](specs/fr-45-wcpe-client-cache.md)。

#### Source Overlay 接线合同（切片已验收，未发版）

- 不新增 DSL 或公共任务，默认仍关闭。仅启用、合法的 `real` 目标且直接 `fabricBuild.sourceRoots` 为空时，正式链采用现有 `loom.sources`；非空直接根明确优先，不调度 `loomResolveSources`，保持原直接根输入和身份语义。本地 preview、禁用和其他不适用路径不因此调度 Overlay。
- `loom.sources.versionFamily`、`targetId` 与 `shared`/`versioned`/`loader`/`target` 沿用原声明；Java、资源均以相对于各自根的逻辑路径解析。复用既有层级、冲突规则与 manifest Schema，选中目录在调用级工作区 staged，仅选中 Java 进入编译、选中资源保持逻辑路径进入包；单份 `fabric.mod.json` 原样保留、不合并，多候选在正式准备前阻断。
- compile 通过托管 Provider 消费可选的 `overlaySources`、`overlayManifest` 并复验 canonical 正文摘要、选中集合及逐文件摘要；`compile.jar` 的 `AllinMC-Overlay-Manifest-Sha256` 为 manifest `contentSha256`。package/publish 复验同一 manifest 与产物，包的 `AllinMC-Overlay-Identity`、Fabric summary sidecar 的 `overlayIdentity` 使用 `overlay:sha256:<contentSha256>`，正式 `planSha256`/`inputKey` 同时绑定该身份；未使用 Overlay 不得伪造该前缀。
- 接线切片的专项、全量回归、静态检查及联网 Overlay 构件验收保留为历史结果，证据见[§8.15](specs/phase-8-fabric-target.md#815-fr-27-source-overlay-正式链接线)，不沿用第一切片的历史通过数据。配置缓存二次复用来自修改选中资源的离线 TestKit 双跑；历史联网仅验证 Isolated Projects 下首次保存，SEC-001 修复本轮未联网复跑。原安全扫描发现的 `SEC-001` 中危可用性风险已由解析预算与流式摘要修复，经本轮专项及独立只读复核确认；预算真源见 [Phase 3 §3.3–§3.4](specs/phase-3-source-overlay.md#33-解析算法)，不外推为 Gradle 指纹阶段资源限制或整仓安全全绿；不新增运行时、其他 Loader、通用 `loomBuild`、Yarn 或离线缓存复用，不声明正式支持。

<a id="linux-服务端运行验证fr-10b-2g开发中"></a>

#### Linux 服务端运行验证（FR-34，开发中）

`loomFabricRunServer` 是独立任务，只接受 Linux 上现有正式目标 Minecraft `1.21.11` / Fabric Loader `0.20.1`、`real` / `intermediary` 和 Java 21 runtime。以下两项加到已有 `loom.fabricBuild` 配置；默认关闭，不影响 `loomBuildFabric`：

```groovy
fabricBuild {
    serverSmokeEnabled = true
    serverEulaFile = layout.projectDirectory.file('server-eula.txt')
}
```

`serverEulaFile` 由用户自行准备；仅执行期读取无歧义的 `eula=true` 文件，原样复制，不创建用户同意或写回原文件。显式运行 `./gradlew loomFabricRunServer` 才进入服务端链；不附加到普通构建，未启用直接请求也跳过。正式链在线读取已锁定的精确来源，`--offline` 不复用构件。

为验收准备单个最小模组，`fabric.mod.json` 声明 `entrypoints.server`；在 `DedicatedServerModInitializer.onInitializeServer()` 完成时，从 `System.getProperty("aicl.fabric.smoke.nonce")` 取 nonce（不存在时不输出），输出独立一行 `AICL_SERVER_MOD_INITIALIZED:<modId>:<nonce>`。`modId` 须与本次发布 JAR 的元数据一致；发现日志或仅把 JAR 放进目录不能替代探针。

工作区、`stdout.log`、`stderr.log` 和成功的 `server-smoke.json` 限于本次调用的 `server-smoke/`。成功需要当前进程就绪、回环 TCP 可连、初始化探针匹配且 `stop` 后退出码为 `0`。启动后失败保留有界日志和 `server-smoke-failure.json`，不会产生成功报告或撤销已有 `COMMITTED`；启动前拒绝以任务诊断为准。运行需要可读的 Linux `/proc` 以核对监听端口归属，以及支持同目录硬链接的报告文件系统。该入口仅用于受控验证，不是部署或运行不可信模组的沙箱。[Phase 8 §8.19](specs/phase-8-fabric-target.md#819-linux-服务端实机验收)记录本机 Linux 单目标 G7 服务端实跑与 G8 技术通过证据；并不表示已正式发版或验证客户端、其他目标和平台。

### `MinecraftBackend`

`MinecraftBackend` 是通用后端的设计概念，不是当前可供实现的公共接口。现有后端契约见 [FR-26 主规格](specs/phase-8-backend-spi.md)：后端只依赖可序列化模型/API，以纯值工具链描述、类型化步骤、能力声明和结构化不支持原因表达边界；Gradle 任务适配由插件层负责。通用 registry 与适配边界仍属 [FR-38 计划](specs/fr-11a-backend-registry.md)，不预定公共签名。
