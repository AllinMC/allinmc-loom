
# FR-36：锁定正式 Fabric 编译输入的离线复用

> 主需求：[FR-36](../PRD.md#4-功能需求fr)

## 1. 背景与目标

执行阻塞（`blocked`），未实施、未验收。本规格登记待做方案，不授予实施许可。现行 [ADR-024](../adr/decision-register.md#adr-024-fabric-正式来源使用独立-v2-映射锁)不变：`real` 只读在线重放，`--offline` 仍以 `AICL-FABRIC-OFFLINE` 拒绝。未来须明确批准本切片和新的 ADR，仅取代「正式仅在线／拒绝离线」的相应决策，不改已接受正文。

## 2. 需求（要什么）

### 1. 范围、依赖与非目标

只提议让 Linux 上的 Minecraft `1.21.11` + Fabric Loader `0.20.1`、Java 21、`official → intermediary` 正式编译构件在**精确双锁、完整本地对象、已预置工具**条件下可离线重放。依赖 [FR-30 正式准备](verified-artifacts.md)、[FR-31 独立 v2 锁](official-mappings.md)、[FR-32、FR-33 构件链](fabric-target.md#815-fr-27-source-overlay-正式链接线)及 [FR-24 无覆盖发布原语](artifact-publication.md#33-共享对象发布)。沿用 [FR-35 的正式 Gradle 接线](gradle-candidate-gate.md)；同属 FR-35 的本地 Maven 候选安装是独立门禁，不证明正式输入可缓存复用，本项也不要求从候选构建模组。现有 v2 只钉 Intermediary 归档和 Tiny，不能代表 Mojang client、Loader 或有序编译库；旧 `sources.json` 自摘要、Gradle 缓存和上一调用 `COMMITTED` 都不是独立信任锚。

保持默认关闭、`local`、`loomBuildFixture`、非空直接 `sourceRoots` 优先、合法 Overlay 的解析失败先于准备。不变更 v1/v2 格式和既有编译身份、FR-25 Schema、公共 DSL 或依赖。范围外：Minecraft 启动、server 下载、Yarn、额外版本／Loader、通用 `loomBuild`、远端缓存、跨项目共享、GC、分发或支持声明。Linux 初验不外推到其他文件系统或断电耐久性。

## 3. 设计（怎么做）

### 2. 计划合同

#### 2.1 双锁与显式预热

- 仅提议通过用户主动运行 `loomUpdateFabricSourcesLock` 写项目持有的 `gradle/allinmc-loom.fabric-sources.lock`。先确认支持目标、允许联网且已有合法独立 v2 映射锁；通常先单独运行现有 `loomUpdateFabricMappingLock`。新任务不得改映射锁，也不得依赖或隐式触发映射更新、Overlay、编译、发布。普通在线 `loomBuildFabric` 走原路径，不要求来源锁、不自动更新或补库；显式预热在离线模式拒绝。
- 预热通过现有官方 HTTPS、禁止重定向、元数据／构件校验，准备有序 `FabricSourceFacts`、classpath 和被 v2 钉住的映射原归档。来源锁仅含 v1 格式号、精确目标、严格解码后的 v2 **规范语义** SHA-256、规范 facts 的实际长度与字节 SHA-256；无机器路径或时间。沿用 facts 字节协议，保留元数据来源与摘要、server 声明、各构件坐标／来源／长度／实际 SHA-256 和 classpath 顺序。预热须核验官方响应及声明摘要；离线只证明与项目采纳快照一致，不证明上游仍提供它，不必缓存滚动清单、HTTP 旁车或原始响应。
- 本项目对象目录为 `.gradle/allinmc-loom/fabric-sources/v1/objects/sha256/<digest>`，与 Gradle 依赖缓存、其他项目、最终模组输出库分开；只从双锁钉住的事实派生对象名。暂存须独占并与对象终点同 FileStore，关闭并校验后用安全 create-if-absent 发布；同名竞争完整复验胜者，冲突或无法安全发布则失败，不写新锁。不得以旧 Fabric store 的 `ATOMIC_MOVE`＋整文件回读冒充安全共享，也不放宽最终 JAR 发布器来接收任意数据。
- 对象和 facts 全部复验、释放暂存别名并确认 v2 未变后，才原子替换来源锁；这是唯一提交点。提交前中断保留旧锁，提交后必须是完整可复验快照；不自动清扫对象。并发预热仅能提交各自完整的 pin，读者只接受读取时完整匹配的双锁。项目锁与目录依赖 OS 权限，不提供签名、租户隔离或敌对同账户写入保护。

#### 2.2 只读、无网络离线准备

- 仅在合法 `real --offline` 选择独立无传输入口，在 Worker 构造 HTTP 客户端**之前**分流。严格读取 v2、来源锁、钉住的 facts 字节与完整有序对象集合；缺一不继续，无联网或其他退路。对映射必须复验原归档的长度、SHA-256、ZIP、Tiny 精确入口／格式、命名空间和 Tiny SHA-256；不以单独缓存的 Tiny 或旧工作目录替代。
- 来源锁为封闭字段的有界 UTF-8，拒绝重复键、未知字段、尾随值及目标／v2 语义不匹配。受控路径逐段 `NOFOLLOW`，只收普通文件；按锁定长度与流式 SHA-256 复制到本调用私有暂存，再对副本复验 JAR/ZIP，不向可写消费目录硬链接。classpath 最多 128 件、单件 64 MiB、合计 256 MiB，facts 最多 256 KiB、来源锁最多 16 KiB，映射沿用既有归档／展开限额。不扩张现行准入规则。
- 私有准备仍用原受控 classpath／映射合同，`sources.json` 最后按既有格式发布。命中也必须实跑准备、编译、重映射、打包和发布；不改双锁、对象库或旧工作区。缓存命中、路径和时间不进入 `sources.json` 规范身份、plan／inputKey 或构件摘要。

##### 失败语义与顺序

| 检查 | 必须观察到的结果 |
|---|---|
| 非目标组合；合法目标的 Overlay 解析失败 | 前者保持 `AICL-BACKEND-UNSUPPORTED`；后者先于 prepare。 |
| v2 映射锁 | 缺失仍为 `AICL-FABRIC-LOCK-MISSING`；格式错误或失配仍为 `AICL-FABRIC-MAPPING-LOCK`。 |
| 已通过 v2；来源锁或锁定对象确知缺失 | `AICL-FABRIC-OFFLINE`，用稳定逻辑原因区分缺锁和缺件；未知 I/O 不算冷缓存。 |
| 来源锁非法或与目标／v2 不匹配 | `AICL-FABRIC-SOURCES-LOCK`。 |
| 对象类型、读取、长度、摘要或格式异常（含锁定 facts） | `AICL-FABRIC-OFFLINE-INTEGRITY`，不回退联网。 |

诊断不含机器路径。工具齐备时按上述准备顺序验收；任何准备失败阻断下游，不为本次调用产生新 `COMMITTED`。

#### 2.3 Gradle 与工具边界

保留固定 TaskProvider 任务图及显式更新隔离，分开正式目标合法性与联网条件。只用公共 Gradle API 和托管属性绑定 offline、锁、对象定位及实际输出；配置不下载、不读内容、不启动进程，Worker 不持有 Gradle 项目对象。不扫描或快照整个对象库，不把共享对象和用户锁当构建输出；不允许 UP-TO-DATE 或 Build Cache 跳过离线准备复验。禁止全局锁、内部 API、旧工作区或预填 `COMMITTED` 绕过。

Loom 输入命中不提供 Wrapper、插件、现有 remap 工具依赖或 JDK 21；完整离线构建须预置这些依赖且 JDK 21 可发现，Gradle 以自身离线机制解析并保留声明的工具解析边。正式离线 compile/remap 在查找 launcher 之前要求 `org.gradle.java.installations.auto-download=false`，不替用户改配置。Configuration Cache 的原生工具依赖缺失可能先于 prepare 失败；此类失败独立于来源缓存诊断。

## 4. 任务拆分

尚未获准实施，任务拆分待批准后补充。

## 5. 验收标准

1. **先红测并固定边界**：获准并通过 ADR 评审后先固定 pin、诊断及命令。以完整合成双锁／对象和已预置工具真实运行 `loomBuildFabric --offline`；旧实现应确实到达准备的 offline 守卫失败，不以缺接口编译或缺工具代替红测。
2. **预热与抗损坏**：使用受控合成 transport 验空库预热、明确离线拒绝、部分失败或中断保留旧锁、完整复验后才替换来源锁、并发发布与读取隔离。检验严格双锁、冷库、缺任一对象、目标／v2 漂移、facts 篡改、截断、超量、错误类型、不可读／未知 I/O 和不安全路径，并按表判定稳定诊断。显式预热或准备失败都不得伪造成功清单或影响其他调用。
3. **真实任务链与无网**：TestKit 内层使用 `--offline --no-build-cache`，在断公网或受控网络隔离下以合成锁定快照运行真实 prepare/compile/remap/package/publish，不清空任务动作、不注入 `preparedSources`。验证双锁及对象只读、没有官方请求、本次独立 `COMMITTED` 绑定实际对象；相同输入时 facts／构件身份相同。核对 Isolated Projects 与 Configuration Cache 首存／复用，在保留前一调用产物时实际再次运行，两个工作区不重叠，旧产物不变。在复用路径上移除对象要失败，改变选中资源要实际重建；若工作区独占性不成立，停止门禁，另审最小修正。
4. **回归与归档**：验证默认关闭／`help`、不支持目标、缺工具的独立失败，以及 v2 更新、在线／`local`／fixture、直接源根和 Overlay 旧语义。留存红绿窄测、专项与全量离线 Test／Checkstyle／Spotless／`validatePlugins` 的实际命令、日志与 XML，通过／失败／跳过分开记录；对锁、对象和无网分支做只读防御复核。旧联网证据仍是历史，不充当本 FR 结果。
5. **正式来源证据须另授权**：默认验收不访问公网。如另获批准，用空库真实官方联网预热，再用同一 pin 和已预置工具完全断网启动独立调用，复验实际构件；证据与受控合成快照分开统计。没有这组实证，仅能登记受控快照离线重放，不能声明正式离线支持、FR-27 整体通过或据此启动 FR-11。

## 6. 风险 / 待定

风险与待决内容见 §1 执行阻塞说明及 §3 计划合同各小节。
