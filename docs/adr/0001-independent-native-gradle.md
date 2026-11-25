# ADR-0001：独立实现与原生 Gradle 执行边界

## 状态

已接受

## 背景

AllinMC Loom 需要统一管理 Minecraft 1.6–26.x 的多版本、多 Loader 构建，同时保持配置缓存、项目隔离、并发构建和可审计性。既有开发包已锁定独立实现，不 fork Fabric Loom、Architectury Loom、ForgeGradle 或 Stonecutter，并要求 Gradle 任务图成为执行引擎。

## 决策

AllinMC Loom 自主维护公共 DSL、模型、规划器、源覆盖、映射策略、后端 SPI、调度适配和构件模型；以 Gradle 公共 API、`TaskProvider`、托管属性、Worker API、Java Toolchains 和受支持的 BuildService 作为集成边界。规划器保持纯净，不依赖 Project/Task；Worker 只接收可序列化值和文件路径。

## 理由

- 独立实现避免继承其他项目的架构、版本和许可边界。
- 原生任务图让 Gradle 能观察依赖、缓存、失败传播和并发调度。
- 公共 API 是配置缓存和 Isolated Projects 约束下可验证、可升级的最小依赖面。
- 纯模型/规划器可在不启动 Gradle 的情况下进行确定性测试。

## 后果

- 插件必须将 Gradle 模型转换为不可变领域输入，不能把 Gradle 对象泄漏到引擎或 Worker。
- 每个任务必须声明完整输入/输出；下载、反编译、映射和大型哈希只能在执行阶段发生。
- 未来若要引入新的核心执行引擎、Gradle 内部 API 或 fork 代码，必须先追加 ADR 取代本决策并完成许可/兼容性评审。
- 具体并发、映射、JVM 和版本数据库约束继续以 [`DECISIONS.md`](decision-register.md) 及既有 `docs/` 细化文档为准。

## 备选方案

- **fork 现有 Loom/ForgeGradle**：会带来不必要的实现耦合，违背独立产品边界。
- **自建隐藏任务执行器**：Gradle 无法完整观察其依赖、缓存和生命周期，违背原生任务图约束。
- **使用 Gradle 内部 API**：短期可能减少适配代码，但破坏公共 API 和版本兼容边界，明确不采用。
