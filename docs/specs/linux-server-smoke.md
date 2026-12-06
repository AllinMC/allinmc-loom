
# FR-34：Linux 单目标真实服务端 smoke

> 主需求：[FR-34](../PRD.md#4-功能需求fr)

## 1. 背景与目标

本规格为 FR-34 的实施规格，上游边界见 [phase-8-fabric-target](fabric-target.md)。

## 2. 需求（要什么）

### 范围、依赖与边界

依赖 [FR-29–FR-33 的精确元数据、映射与正式构件](fabric-target.md#84-第二阶段-fr-拆解与后续门禁)，消费本调用 `real`／`intermediary` 的 `COMMITTED` 模组，另验官方 server bundler、Fabric 服务端入口、运行库和独立 Java 21 runtime。只由 `loomFabricRunServer` 显式进入，经默认关闭的 `serverSmokeEnabled` 和用户提供的 `serverEulaFile` 守门；不替用户接受条款，不挂入普通 `loomBuildFabric`，不为未批准的真实启动提供默认执行。

独占游戏工作区、IPv4 回环端口、结构化参数、限时和有界日志；配置缓存只可复用任务图。失败不写成功运行报告、不撤销已经提交的模组。仅 Linux server，不验证客户端、其他平台／目标／Loader、正式输入离线复用或正式发行支持；构件发布与候选安装门禁不替代运行。

## 3. 设计（怎么做）

设计边界与上游契约见 §2「范围、依赖与边界」及所引规格。

## 4. 任务拆分

实施已随上游 Phase 8 批次完成，未单列任务拆分。

## 5. 验收标准

G7 和 G8 已在本机 Linux／Minecraft `1.21.11`／Fabric Loader `0.20.1`／Java 21 的单目标技术范围内通过。

- 按 [§8.16](fabric-target.md#816-fr-34-linux-服务端验证入口)核对合成进程守门、超时／失败清理、同目标并发隔离及 Gradle 缓存／项目隔离。独立消费者构建和[启动前复验](fabric-target.md#818-linux-服务端启动前置复验非-g7)不能计作 G7。
- **G7** 只认同一次真实执行中的就绪行、回环可连、模组初始化 nonce、stdin `stop`、退出 `0` 和资源清理；随后才写 `server-smoke.json`，能复核运行 Java、精确目标、实际输入摘要、provenance、日志与探针。实际运行模组的字节须与该次发布对象匹配。
- **G8** 只认本机 Linux 单目标技术门禁。[§8.19](fabric-target.md#819-linux-服务端实机验收)为 2026-11-21 唯一一次获准真实启动及全量回归证据，真实任务在 Isolated Projects 下首次保存配置缓存，复用／并发证据来自其他明示用例，不声称实机第二次运行。成功不触发正式支持、分发或 FR-11；[客户端](client-smoke.md)另立未验证项。
- **实机留档**：后续授权的真实 G7 复跑，执行后应按[实机留档运行证据模板](../evidence/linux-server-smoke-template.md)逐项填充并归档，覆盖 nonce、回环、stdin `stop` 退出码、模组 SHA-256 与发布对象一致性、运行时长、环境（OS/Java/Fabric Loader 版本）、EULA 授权确认与可复核产物落点。真实 G7 须用户本人 EULA 授权；CI 合成服务端只验证机制，不替代真实 G7。2026-11-21 那次实机的原始证据由维护者本地留存，仓库内尚无按该模板填充的可复核产物。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
