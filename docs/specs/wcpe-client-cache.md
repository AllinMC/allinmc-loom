# 功能规格：WCPE 布局的官方 client JAR 只读复用

> 主需求：[FR-45](../PRD.md#4-功能需求fr)
>
> 交付状态见 PRD。本轮获准实现并验证受控输入；真实官方缓存命中须另行验证。

## 1. 背景与目标

在 Phase 8 的固定正式目标（Linux、Minecraft `1.21.11`、Fabric Loader `0.20.1`、Java 21，`official → intermediary`）中，已有同版本官方原始 client JAR 的用户可避免重复下载该文件。采用 WCPE Loom `8eb2e119` 的目录约定，不接管其缓存，也不以布局兼容代替插件迁移。

## 2. 需求（要什么）

- 只有 `-PloomWcpeCacheReuse=true` 才尝试读取。优先用 Gradle 系统属性 `fabric.loom.cache.dir` 指定的绝对目录（`gradle.properties` 键为 `systemProp.fabric.loom.cache.dir`）；未配置或为空时用 Gradle 此次运行的 User Home 下 `caches/fabric-loom`，包括 `--gradle-user-home`。只选择 `<根>/1.21.11/minecraft-client.jar`，不猜测其他版本或位置。无法使用显式目录时直接回到官方下载，不悄悄换到默认目录。
- 只优化 `real` 的 `loomFabricPrepare` 在线 Worker。无需在配置期访问或把外部目录声明成 Gradle 文件树输入。默认关闭，`help`、`local` preview、锁更新和服务端运行任务本身不读取候选；`--offline` 保持 `AICL-FABRIC-OFFLINE`。若服务端任务经既有依赖先构建模组，只有这一步的正式准备仍可按开关复用 client，不替代任何服务端运行输入校验。
- 不读取 WCPE 映射、元数据、缓存锁、派生 JAR 或模组；不写、硬链接、清理、预热或接管 WCPE 缓存。不新增目标、命名空间、旧插件 ID、任务别名或运行路径；不修改 WCPE 示例。锁定正式构件的离线复用仍属未解锁的 [FR-36](locked-offline-reuse.md)。

## 3. 设计（怎么做）

- Gradle 仅用公开 Provider 和托管值传递已选择的根；不把 Gradle 可变模型、共享缓存内容或路径指纹传入 engine 的规范身份。配置缓存、Isolated Projects 和调用隔离不变。
- engine 保留独立 v2 的在线只读重放和受控官方元数据的精确加载，先取得 client 的官方 URL、长度与 SHA-1；有官方 SHA-256 声明则也核对。既有 `64 MiB` 单件、`256 MiB` 总量等预算不变。仅替换一次 client GET 的字节来源，不替代其余来源请求或验证。
- 用户选定目录或实际 Gradle User Home 可经实际路径解析；其下以安全目录句柄和 `NOFOLLOW_LINKS` 定位、只打开普通文件。应选择受信根及其祖先路径。Linux 上从选定根到版本目录的各级目录必须归当前调用用户所有，且组与其他用户不可写；逐段核验类型和身份，最后只读普通文件。不能满足安全访问条件就放弃候选，不为敌对同账户进程或不受信文件系统提供沙箱。有界读取一次到当前调用，校验该副本的声明长度、摘要与 ZIP/JAR，计算实际 SHA-256。原文件不重开用于复制，不把外部路径或命中状态写入规范 facts、计划、输入键、锁或构件。缺失、不可用和校验不合格只记无路径的原因，回到现有 GET。官方链失败仍失败，不发布成功清单。
- 依赖：[FR-29 正式元数据](official-metadata.md)、[FR-30 受检构件](verified-artifacts.md)、[FR-31 独立 v2](official-mappings.md)、[FR-35 正式 Gradle 接线](gradle-candidate-gate.md)。遵守 [ADR-024](../adr/decision-register.md#adr-024-fabric-正式来源使用独立-v2-映射锁)，不改变仅在线重放的决定。

## 4. 任务拆分

- [x] 先以受控 transport 让只有 client GET 失败，观察未实现时的失败。
- [x] 实现安全只读候选、回退与正式准备接线；证明命中和直下输出等价。
- [x] 在隔离入口验证 Gradle 配置缓存首存／复用、Isolated Projects、调用隔离及离线守卫。
- [x] 同步 PRD、架构、API、运维和未发布日志，记录实际证据。
- [ ] 配齐普通依赖后补跑原仓库 JUnit、TestKit、Checkstyle、Spotless 和 `validatePlugins`。
- [ ] 另获授权且有精确版本原件后，复验真实 WCPE 缓存命中。

## 5. 验收标准

1. 合成官方元数据及 v2 有效、仅 client GET 失败；开关开启且目录含精确原件时成功。与直下对照：其余请求不变，`sources.json`、私有 JAR 摘要和下游身份一致，缓存文件及目录没有写入。
2. 默认未开启、缺件或仅有其他版本、错长度／摘要、非 ZIP、超量、非普通文件及子路径符号链接，均不能用作候选。核对稳定回退和下载失败无成功输出。官方元数据或 v2 异常时不读取候选。
3. TestKit 验证默认关闭、显式目录或实际 Gradle User Home、非准备入口不访问、正式 `--offline` 仍拒绝；同一配置缓存首存、次用及调用私有输出互不覆盖。运行相关测试、格式与 `validatePlugins`，记录实跑结果。
4. 真实迁移的独立手动验收：在另获授权且有同版本 WCPE 官方原始 client JAR 时，于合法 `real` 工程分别关闭和开启复用。核对只省 client GET、旧文件不变、正式结果一致。示例的 `1.20.1`／`1.21.1` 或合成数据均不代替这项证据；本轮不联网预热或启动游戏。

### 本机验收记录（2026-11-25）

在 Linux 上用 JDK 17 和固定 Gradle 9.9.1 验证，预览用已安装的 JDK 21。标准入口以 `--offline --dependency-verification=strict` 运行 `:engine:test --tests 'cn.allinmc.loom.engine.FabricSourcePreparationTest.reusesVerifiedWcpeClientWithoutChangingPreparedSources'`，在 `:build-logic` 配置阶段因缺普通依赖元数据失败（例如 Gson 2.11.0 POM、Coroutines 1.8.0 `.module`），未执行测试。未联网补件、更新校验表或修改仓库的构建接线。

以下是**隔离替代证据**。私有启动器使用实时源码，按项目校验表比对可用依赖，SLF4J 2.0.16 不可得时使用同表认可的 2.0.17。测试使用原方法体与独立断言，不经过 JUnit，不能记作原仓库门禁通过。`$EVIDENCE_ROOT` 表示此次私有本机证据根，不是发行输入。

| 隔离入口与命令 | 实际结果 |
|---|---|
| `unshare --user --map-root-user --net ruby "$EVIDENCE_ROOT/engine-probe.rb"` | 修复前退出 `1`，唯一拒绝的 client GET 返回 503；修复后退出 `0`，其余请求顺序、规范 JSON、Tiny、classpath 摘要和来源身份相同，旧文件及目录无改写。 |
| `unshare --user --map-current-user --net ruby "$EVIDENCE_ROOT/engine-suite-probe.rb"` | 最终 47 项通过、0 跳过；含 SHA-256 严格校验、目录权限及类型拦截、ZIP 错误回退的红绿与回归；并发准备获得独立私有副本。 |
| `unshare --user --map-root-user --net bash -c 'ip link set lo up && exec ruby "$@"' bash "$EVIDENCE_ROOT/offline-gradle.rb" accept-probe` | 固定版本 TestKit 实跑 13 项通过。包括实际 User Home／`-g`、Isolated Projects 下配置缓存首存与复用、输出路径独立、非法 v2 在真实准备 Worker 内拒绝、`--offline` 守卫及预览。服务端只验证缺 EULA 拒绝，不启动游戏。 |
| 同一隔离 Gradle 启动器，模式 `validate` | 最终源码 `validatePlugins --rerun` 实跑成功。 |
| `unshare --user --map-root-user --net ruby "$EVIDENCE_ROOT/fr45-checkstyle.rb"` | 固定 Checkstyle 10.20.1 用原项目规则检查本轮 8 个 Java 文件，退出 `0`。 |

未运行原仓库 JUnit、Spotless、完整候选门禁或托管 CI。Engine 的命中用合成官方响应；TestKit 证明接线及守卫，不代替真实 v2 与真实 WCPE 原件命中。FR-36 仍阻塞，FR-45 仍为开发中、未发版。

**发行范围**：鉴于本 FR 证据等级最低（隔离替代证据、不能记作原仓库门禁通过；真实 v2 与真实 WCPE 原件命中未验；标准 JUnit/TestKit/Checkstyle/Spotless/`validatePlugins` 与真实命中均待补，其中真实命中需联网与精确版本原件），FR-45 **不纳入 0.1.0 发行范围，推至 0.1.0 之后**。在补齐上述待验项并按 [release-gates](release-gates.md) 取得实测与审批证据前，不得登记为已交付；本标注不改变其"开发中、未发版"状态，仅明确发行排期边界。

## 6. 风险 / 待定

旧示例用 `top.wcpe.loom`、Yarn、Loader `0.16.10` 和 `minecraft`／`mappings`／`modImplementation`，不是本项目的固定正式目标。即使命中，仍须迁移目标、源码命名空间、依赖与构建任务；不会让只替换插件 ID 的旧工程直接运行。不能安全读取的文件系统走原官方下载，本轮不外推其他平台。
