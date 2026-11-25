# 功能规格：Phase 3 Source Overlay
> 主需求：[FR-05](../PRD.md#fr-05)
> 状态：Phase 3 已通过本地离线验收（2026-11-18，未发版）；原验收工作区：master（未创建提交）。

## 1. 背景与目标

Phase 2 已建立离线目标数据库，但尚未把 shared、Minecraft 版本族、Loader 和精确目标的源代码组合成可编译视图。Phase 3 提供确定性的 Source Overlay 解析：在任务执行阶段枚举声明的源根，按固定优先级选择每个逻辑路径，检测同层重复、FQCN 冲突和符号链接逃逸，并生成作为后续编译输入的稳定 manifest。

本阶段只解析源文件与资源，不编译、不下载、不修改用户源目录，不实现映射、规划器、Loader 后端或真实 Minecraft 目标矩阵。

## 2. 需求（要什么）

- 支持 shared、version-family、Loader、exact-target 四类源根，并允许通过 `loom.sources {}` 声明路径和当前解析目标上下文。
- 固定优先级：exact target > Loader > Minecraft version-family > shared；同一逻辑路径由高优先级覆盖低优先级，并在 manifest 记录被覆盖候选。
- 同一层出现同一逻辑路径多次时失败；不同逻辑路径产生相同 FQCN 时失败；禁止依赖文件系统枚举顺序决定结果。
- 规范化相对路径为 `/`，拒绝绝对路径、`..` 逃逸和符号链接解析后离开声明源根的文件。
- 对 Java 源和资源使用明确的选择策略；普通资源允许按层级选择，已知元数据文件不得被隐式拼接，必须选择单一候选或显式报错。
- 生成稳定 manifest：目标 ID、解析器版本、层顺序、选中文件、内容 SHA-256、被覆盖候选和策略身份均可机器读取；相同输入产生相同 manifest 内容。
- 提供显式 `loomResolveSources` Gradle 任务，manifest 是任务输出和后续编译的显式输入；任务执行时才读取源目录，不修改用户源树。
- 为优先级、冲突、路径安全、资源策略、manifest 确定性和配置缓存添加单元/TestKit 测试。

范围内：

- `api-model` 中的源层、源根、解析请求、候选、选中项、覆盖项、资源策略和 manifest 不可变模型。
- `engine` 中的纯 Source Overlay 解析器、路径安全、FQCN 检测、SHA-256 和稳定 manifest 序列化。
- `gradle-plugin` 中托管 `sources` DSL 扩展和 `loomResolveSources` 任务；使用现有调用级 workspace service 生成唯一 manifest 输出路径，不引入全局锁。
- `integration-tests`/单元测试覆盖所有优先级与安全规则。
- `docs/PRD.md`、`ARCHITECTURE.md`、`docs/API.md`、`docs/adr/decision-register.md`、`CHANGELOG.md` 和本规格同步。

不做（范围外）：

- 不实现 Phase 4 Mapping Provider、映射下载/转换或锁文件。
- 不实现 Phase 5 Build Planner、目标笛卡尔积、DAG 或真实版本族推导；当前任务一次解析一个显式目标上下文。
- 不实现 Phase 6 Worker 执行或编译任务接线；只生成可作为未来编译输入的 manifest。
- 不修改、复制、重写或删除用户声明的源目录；不访问网络、不启动外部进程、不对大型源树做配置阶段哈希。
- 不对 `fabric.mod.json`、`mods.toml`、`neoforge.mods.toml`、mixin 配置或 `pack.mcmeta` 做盲目文本合并；本阶段只实现选择/冲突策略，不实现后端结构化合并。

## 3. 设计（怎么做）

### 3.1 不可变模型与层级

- `SourceLayer` 枚举固定为 `SHARED`、`VERSION_FAMILY`、`LOADER`、`TARGET`，并携带数值优先级。
- `SourceRoot` 包含层、选择键、声明路径和规范化身份；`OverlayRequest` 包含 `targetId`、`minecraftVersion`、`versionFamily`、`loaderId` 和各层源根。
- `OverlayCandidate` 包含逻辑相对路径、层、根身份、实际路径、内容 SHA-256、文件类型和 FQCN（若为 Java 源）。
- `OverlayManifest` 包含解析器版本、目标上下文、固定高到低层顺序 `TARGET`、`LOADER`、`VERSION_FAMILY`、`SHARED`、选中项、shadowed 项、资源策略、输入根身份和稳定内容摘要；所有列表按固定比较器排序并防御性复制。
- `api-model` 和纯 `engine` 不依赖 Gradle `Project`、`Task`、`Configuration`、扩展对象或内部 API。

### 3.2 Gradle DSL 与任务边界

保留 Phase 1 的 `sources.roots` 作为 shared 根的兼容入口，并增加最小声明形态：

```kotlin
loom {
    minecraft { version = "1.21.1" }
    loaders { fabric() }
    sources {
        versionFamily = "1.21"
        targetId = "fabric-1.21.1"
        shared("src/shared/java")
        versioned("1.21", "src/versions/1.21/java")
        loader("fabric", "src/loaders/fabric/java")
        target("fabric-1.21.1", "src/targets/fabric-1.21.1/java")
    }
}
```

`SourceSpec` 使用 Gradle `Property<String>`、`ListProperty<String>` 和 `MapProperty<String,String>` 托管值；任务使用 `@Input` 的根路径声明、可选的 `@InputFiles` 文件集合和 `@OutputFile`/`@OutputDirectory` 等公开 API 连接值。根路径字符串负责稳定声明和缺失根诊断，文件集合负责追踪声明根内文件内容与相对路径；文件集合显式允许缺失，以便缺失根不被 Gradle 输入校验提前跳过或吞掉，仍由任务执行阶段返回 `AICL-OVERLAY-ROOT-MISSING`。配置阶段只注册 Provider/任务，不 walk 源目录、不读取文件内容。

`loomResolveSources` 每次解析一个显式 `targetId`/版本族/Loader 上下文，只纳入匹配的 versioned、loader、target 声明，shared 根始终兼容。所有根以稳定字符串输入声明，缺失根留到任务执行阶段返回 `AICL-OVERLAY-ROOT-MISSING`；输出 manifest 路径使用现有调用级 workspace service 或等价的公开 Gradle 生命周期服务生成，不覆盖其他调用输出；manifest 内容本身不包含随机 workspace ID。

### 3.3 解析算法

以下解析预算已用于修复 SEC-001：窄测由旧实现的 5 项政策断言失败转为 14/14 通过，合法输入的固定 canonical SHA-256 保持不变；专项 31/31 通过，独立只读复核确认原调用链的该问题已修复。本轮整体回归与静态检查已通过，详细证据见 [Phase 8 §8.15](phase-8-fabric-target.md#815-fr-27-source-overlay-正式链接线)。§3.3–§3.4 是预算数值、计量和诊断的唯一详细真源，不新增 DSL、协议字段或 ADR；结论只覆盖解析动作，不是整仓安全全绿声明。

1. 在任务执行阶段读取声明源根并验证根存在、为目录且可解析。每次 `resolveSelection` 创建独立预算，由该次解析纳入的全部候选源根共享；后续解析重新计量，不使用静态或跨调用累计状态。
2. 以有界深度流式遍历枚举目录和普通文件，先计量再累计候选；目录和文件均保留物理路径归属检查，只保留根内路径，拒绝绝对路径、规范化后离开根的 `..` 和 `toRealPath()` 后位于根外的符号链接。根内既有链接语义不变，打开文件前拒绝非普通文件，不因预算放宽路径检查。
3. 使用固定小缓冲流式计算每个候选文件的 SHA-256，按实际读取字节计量；大小元数据可用于提前拒绝，但不能替代读取过程的预算检查。恰好达到字节限额时只探测一个额外字节以确认 EOF，不整文件读入内存。
4. 将相对路径统一为 `/`，按层、选择键、路径排序；同层同一逻辑路径出现多次立即返回 `AICL-OVERLAY-DUPLICATE`。
5. 按 exact target、Loader、version-family、shared 的优先级选择每个逻辑路径；低优先级候选进入 shadowed 清单。
6. 对选中的 `.java` 文件只从规范化逻辑路径计算 FQCN，不读取 package 文本；不同逻辑路径得到同一 FQCN 时由候选校验边界返回 `AICL-OVERLAY-FQCN-COLLISION`。当前路径推导下自然冲突难以构造，该校验属于防御性边界。
7. 普通资源默认采用 `SELECT_HIGHEST`；已知元数据文件仅在请求策略为 `ERROR_ON_METADATA_COLLISION` 且存在多个候选时失败，显式 `SELECT_HIGHEST` 时选择最高层并记录 shadowed。
8. 复用候选内容 SHA-256，生成稳定排序的 manifest，并将 manifest 作为任务输出；选中项与 shadowed 候选的摘要、canonical 内容身份和解析器版本保持原契约。

一次解析的默认内部限额如下，等于限额允许继续，超过限额才拒绝：

| 预算 | 默认上限 | 计量范围 |
|---|---|---|
| 遍历条目 | 100000 | 全部纳入根下的遍历项共享累计，根目录、子目录（包括空目录）和普通文件均计入，不只计算选中文件 |
| 相对根深度 | 64 | 每个根独立计算相对深度，根为 0；目录及文件均受约束 |
| 单文件字节 | 64 MiB（67108864 字节） | 每个候选普通文件的实际读取字节 |
| 候选总字节 | 1 GiB（1073741824 字节） | 跨所有纳入根累计全部候选实际读取字节，包括最终被 shadowed 的文件 |

预算不可通过公共 DSL 配置；包内低限额测试接缝仅用于正常小样本验证边界。预算值、剩余额度、机器路径和调用信息均不进入 manifest 或其 canonical 摘要。

### 3.4 错误与安全

稳定错误码包括：`AICL-OVERLAY-ROOT-MISSING`、`AICL-OVERLAY-PATH-ESCAPE`、`AICL-OVERLAY-DUPLICATE`、`AICL-OVERLAY-FQCN-COLLISION`、`AICL-OVERLAY-METADATA-COLLISION` 及既有 `AICL-OVERLAY-READ-FAILURE`。结构化异常携带 `errorCode`、可空 `layer`、可空 `rootIdentity`、可空 `logicalPath`、可空 `fieldPath` 和可读解释；不吞掉权限、符号链接或读取失败。

预算超限复用 `AICL-OVERLAY-READ-FAILURE`，不新增协议字段或错误码；分别以既有 `fieldPath` 的 `limits.entries`、`limits.depth`、`limits.fileBytes`、`limits.totalBytes` 定位超出的条目、深度、单文件或候选总量预算，并保留当前层、稳定根身份及适用的逻辑路径。失败不得返回有效解析结果或成功 manifest；正式链沿用既有依赖边阻断准备，不改编译发布接线。

预算只约束解析器动作自身的遍历、候选累计和内容读取，不承诺限制 Gradle 在任务动作之前对 `@InputFiles` 执行的独立指纹阶段，也不构成执行沙箱或恶意同账户写入隔离。源根身份和文件摘要进入 manifest 内容，但调用 workspace 路径、机器路径和随机 ID不进入 manifest 内容摘要。用户源目录只读访问，任何物化/临时输出只能位于当前调用独占目录。

## 4. 任务拆分

- [x] 定义 SourceLayer、SourceRoot、OverlayRequest/Candidate、Manifest 和稳定错误模型。
- [x] 扩展托管 `SourceSpec`，保留 shared roots 兼容入口并添加 versioned/loader/target 声明。
- [x] 实现纯 Source Overlay 枚举、路径规范化、符号链接边界和内容摘要。
- [x] 实现优先级选择、同层重复、FQCN 冲突和元数据资源策略。
- [x] 实现稳定 manifest 序列化和显式 `loomResolveSources` 任务。
- [x] 添加优先级、覆盖记录、同层冲突、FQCN、路径逃逸、资源策略、manifest 稳定性和不修改源树测试。
- [x] 添加 TestKit DSL/任务、Configuration Cache 和 Isolated Projects 测试。
- [x] 同步 PRD、ARCHITECTURE、API、DECISIONS、CHANGELOG、本规格和实施计划。
- [x] 运行单元测试、TestKit、`check`、`validatePlugins` 和无污染用户目录的 `help --isolated-projects`。

## 5. 验收标准

- 同一逻辑路径按 exact target > Loader > version-family > shared 选择，shadowed 候选被记录；同层重复必失败。
- 不同路径的 Java 文件产生相同 FQCN 时失败，并返回稳定错误码、涉及路径和层信息。
- 相对路径统一为 `/`；绝对路径、`..` 逃逸和符号链接解析到根外均失败；用户源目录内容与时间戳不被修改。
- 普通资源遵循明确的选择策略；已知元数据文件不会被盲目拼接，多候选时有显式选择或稳定冲突错误。
- 相同源树、目标上下文和策略以不同文件系统枚举顺序运行时生成字节相同的 manifest；manifest 包含目标、层顺序、选中路径、SHA-256 和 shadowed 信息，不包含机器绝对路径或随机 workspace ID。
- `loomResolveSources` 在任务执行阶段读取源目录，声明完整输入/输出，配置缓存首跑/复用和适用的 Isolated Projects 测试通过。
- `api-model`/`engine` 不依赖 Gradle API；不访问网络、不启动外部进程、不修改用户源目录；Phase 4 及后续能力未被提前实现。
- PRD、ARCHITECTURE、API、DECISIONS、CHANGELOG 和本规格与实现状态一致。

SEC-001 解析预算的增补验收（窄测、专项、整体回归、静态检查及同范围独立只读复扫已完成，证据见 Phase 8 §8.15；不沿用 Phase 3 历史通过状态）：

- 使用包内低限额与正常小样本验证条目、深度、单文件字节及候选总字节的恰好达到/超过边界，分别核对 §3.4 的既有错误码与 `fieldPath`；不构造资源耗尽输入。
- 条目测试计入根、普通目录、空目录和文件；深度以根为 0；跨根累计条目与字节，且 shadowed 文件也消耗候选字节预算，不以选中结果数量替代输入计量。
- 连续两次解析验证预算重置；使用固定缓冲流式摘要，保留根内链接既有语义、常规文件及物理路径归属校验，已有冲突/逃逸测试继续成立。
- 至少独立核对一个选中项和一个 shadowed 项的内容 SHA-256 及 canonical manifest，证明预算与流式读取不改变已有身份、Schema 或解析器版本。
- 红测失败来自预期的超限断言，而非编译/环境错误；再以同一窄命令见绿，补正式链与 standalone Overlay 的配置缓存/项目隔离回归、相关全量检查及 SEC-001 原调用链复扫证据后，才更新问题验收状态。Gradle `@InputFiles` 指纹阶段不计入本预算的完成承诺。

## 6. 风险 / 待定

- Java FQCN 可通过路径推导时依赖用户源目录遵循标准包路径；若后续需要解析 package 声明，应增加专门语法解析规格，不在本阶段引入脆弱文本扫描。
- 符号链接语义在 Windows、Linux、macOS 不同；测试应在支持符号链接的平台运行，并在不支持时明确跳过而不是伪造通过。
- 资源结构化合并属于 Loader/backend 语义，本阶段只提供选择和冲突策略，后续需由对应后端规格明确合并契约。
- 版本族与目标矩阵当前由显式任务上下文提供；自动推导和多目标规划留给 Phase 5。
- Gradle 9.9.1 的 Isolated Projects 仍为 incubating：在无用户 `init.d` 脚本的隔离用户目录中，根项目 `help --isolated-projects --configuration-cache` 与 Source Overlay TestKit 均可验证；默认用户目录若存在跨项目初始化脚本，Gradle 可能在配置缓存存储阶段拒绝该脚本，这不作为插件稳定兼容承诺。
