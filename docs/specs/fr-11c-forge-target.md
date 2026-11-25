<a id="fr-11cforge-单一现代目标"></a>

# FR-40：Forge 单一现代目标

> 主需求：[FR-40](../PRD.md#fr-40)

> 状态：计划（未启动）

## 1. 背景与目标

在 [FR-39](fr-11b-fabric-adapter.md) 证明正式接线后，选择一个能从官方 Mojang 与 Forge 发布元数据交叉核对的现代组合。由独立 Forge 后端证明从精确目标解析到构件与实际运行的完整路径，不从 Fabric 的成功推断 Forge 能力。

## 2. 需求与非目标

- 为该目标建立独立版本数据库记录、来源事实与锁；校验 Forge 元数据、适用的 installer/launcher profile、依赖、映射和输入/输出命名空间。按能力接入编译、适用的重映射决策、包含 `mods.toml` 的打包、校验及不可变发布，至少验收一种独立真实运行。
- 不覆盖 Forge 历史组合、其他 Minecraft 或 Loader 版本、全平台或全部运行类型。不 fork ForgeGradle，不在首批承诺数据生成、JAR-in-JAR 或通用构建任务。

## 3. 设计约束

Forge 后端消费受检元数据和锁定事实，在 [FR-38](fr-11a-backend-registry.md) 边界只交付纯值与类型化步骤，公共 Planner 不解析 `mods.toml` 或 Forge profile。对 profile 及其所列构件先校验允许来源、格式与字节摘要，不把外部描述当任意命令。执行留在固定 Gradle 任务、适用 Worker/进程及调用独占工作区；默认不启动真实运行，不用 Fabric 锁或身份替代 Forge。

## 4. 前置与计划步骤

依赖 FR-39 验收。获准后先做 Forge 自身 [G0](fr-11-loader-expansion.md#3-设计约束)，记录候选组合与来源、审核和摘要；再用对应元数据样本做离线正反例，最后分别申请实源构建与一类 smoke 的复验。没有合格锚定来源时不补造版本或绕过门禁。

## 5. 验收标准

1. 对精确记录校验 installer/launcher profile 与库绑定；错误 Loader 身份、摘要不符、缺失依赖、profile 或映射/namespace 冲突须拒绝并给出可定位诊断。普通构建前后锁字节不变，不隐式重解或回落其他版本。
2. 在实际 Forge 消费构建中验证编译、remap/免 remap 决策、`mods.toml` 与目标一致性；比较打包、不可变对象、调用清单的实际摘要。用同一工程实际执行两轮确认配置缓存首存、复用及适用的 Isolated Projects；并发与单侧失败按 [FR-11 共性门禁](fr-11-loader-expansion.md#5-验收标准)验收，失败目标不产生新的 `COMMITTED`。
3. 在授权环境运行所声明的一类真实客户端或服务端，证明实际运行同次发布字节、加载测试模组、达到健康判据并受控退出；日志、结果及来源可复核，超时或未初始化不得写成功结果。另一运行类型不继承本次结果。

## 6. 风险与待决项

精确 Minecraft/Forge 组合、profile 格式、映射/工具和验收平台与运行类型由 G0 决定，不预填版本或许可结论。若 profile 需新增步骤类型，先评审封闭模型，再决定是否纳入本项。
