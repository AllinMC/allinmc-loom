# 功能规格：Phase 1 DSL 与不可变模型
> 主需求：[FR-03](../PRD.md#fr-03)
> 状态：Phase 1 已通过本机阶段验收（2026-11-17）；未发版，交付状态仍为“开发中”。原验收工作区：master（未创建提交）。

## 1. 背景与目标

Phase 0 已建立 `cn.allinmc.loom` 插件入口、`loom` 扩展注册、四模块 Gradle 骨架和 TestKit 配置缓存/项目隔离验证。Phase 1 为该扩展提供第一版可配置 DSL 与不可变快照，使 Kotlin DSL 与 Groovy DSL 都能声明目标和执行策略，并在配置边界拒绝明显无效输入。

本阶段只实现公共 DSL、模型和校验，不解析真实 Minecraft/Loader 元数据，不下载网络构件，不创建版本数据库、源覆盖、映射、规划器或后端能力。

## 2. 需求（要什么）

- 在现有 `loom` 扩展下提供托管 Gradle 属性，至少覆盖 `minecraft`、`loaders`、`mappings`、`sources`、`execution` 和 `cache` 的第一版声明入口。
- 提供可被 Gradle 管理对象实例化的模型类型，并能把声明值转换为不依赖 `Project`、`Task` 或 `Configuration` 的不可变模型快照。
- 支持 Kotlin DSL 与 Groovy DSL 的最小目标声明，避免暴露后端实现类名或可变全局状态。
- 校验缺少 Minecraft 版本、重复目标、非法 Loader ID 和非法并发值，并给出稳定、可定位的错误信息。
- 配置阶段不得访问网络、下载/解压/反编译 Minecraft 或 Loader 构件，也不得启动外部进程或计算大型源树哈希。

范围内：

- `api-model` 中的不可变值对象、枚举/错误码和模型快照接口。
- `gradle-plugin` 中使用 Gradle `ObjectFactory`、`Property<T>`、`ListProperty<T>`、`MapProperty<K,V>` 等公开托管属性的 DSL 扩展实现。
- `integration-tests` 中 Kotlin DSL、Groovy DSL、配置错误和 Configuration Cache 首跑/复用测试。
- `docs/PRD.md`、`docs/API.md`、`ARCHITECTURE.md`、`docs/adr/decision-register.md`、`CHANGELOG.md` 与本规格同步。

不做（范围外）：

- 不实现 Phase 2 版本数据库、远程/本地元数据解析、来源或校验和验证。
- 不实现 Phase 3 源覆盖、Phase 4 映射解析、Phase 5 规划器或任何 Phase 6+ 任务/Worker 执行。
- 不实现真实 Fabric、Forge、NeoForge、Minecraft 运行配置或历史工具链。
- 不在配置阶段注册每个潜在 Minecraft 版本的任务，不下载或修改用户源目录。

## 3. 设计（怎么做）

### 3.1 模型与模块

- `api-model` 继续只包含纯 Java 不可变值对象、模型快照和稳定校验错误类型，不依赖 Gradle API。
- `gradle-plugin` 保留 `LoomExtension` 为 Gradle 托管扩展，使用注入的 `ObjectFactory` 创建 `MinecraftSpec`、`LoaderSpec`、`MappingSpec`、`SourceSpec`、`ExecutionSpec` 和 `CacheSpec`。
- 为保持当前 Java 骨架和最小依赖，本阶段模型实现使用 Java 的抽象 Gradle 管理对象与值对象，不引入 Kotlin 编译插件；Kotlin/Groovy 兼容性由 TestKit DSL 测试证明。
- `engine` 只接收 `api-model` 的不可变快照，提供纯校验/快照边界，不读取 Gradle 项目模型。

### 3.2 第一版 DSL 约定

支持下列最小声明形态：

```kotlin
loom {
    minecraft {
        version = "1.21.1"
    }
    loaders {
        fabric()
    }
    execution {
        parallel = true
        maxWorkers = 8
        maxProcesses = 3
        failFast = false
    }
}
```

Groovy DSL 使用等价闭包语法。第一版允许的 Loader ID 为 `fabric`、`forge`、`neoforge`；本阶段只校验标识格式和白名单，不宣称对应版本或后端可用。

执行策略第一版约束：`parallel` 为布尔值；`maxWorkers`、`maxProcesses` 为正整数；若存在 `maxLegacyProcesses`，同样必须为正整数；`failFast` 为布尔值。默认值以 [API §3 公共插件与 DSL](../API.md#3-公共插件与-dsl) 为准，本阶段不触发任何真实解析。

### 3.3 校验与快照

- 在显式 `finalizeValue`/快照任务边界执行校验，避免配置阶段进行网络或重型 I/O。
- 缺少 Minecraft 版本、同一目标重复、非法 Loader ID、并发值小于 1 时抛出稳定错误类型/错误码，并包含字段路径。
- 快照只包含字符串、布尔值、数值、不可变列表/映射等可序列化值，不携带 `Project`、`Task`、`Property` 或管理对象引用；映射选项按键稳定排序且不可修改。
- 快照序列化顺序稳定，为后续 Phase 5 规划器和 Configuration Cache 提供确定性输入；本阶段不生成构建 DAG。

### 3.4 架构裁决

本阶段沿用 `ARCHITECTURE.md` 与 `docs/adr/decision-register.md` 的公共 API、单向依赖、配置缓存和 Isolated Projects 约束。若实现过程中需要改变模型语言、公共 DSL 形态或错误码策略，先追加 ADR 并暂停超出本规格的实现。

## 4. 任务拆分

- [x] 定义 `api-model` 的不可变目标、Loader、执行策略和校验错误模型。
- [x] 将 `LoomExtension` 改为托管 Gradle 扩展并注册子模型对象。
- [x] 实现 Kotlin/Groovy 可用的最小 DSL 访问方式和默认值。
- [x] 实现缺失版本、重复目标、非法 Loader ID、非法并发值校验。
- [x] 实现不可变快照转换，并验证不携带 Gradle 可变对象。
- [x] 添加 Kotlin DSL、Groovy DSL、非法输入和 Configuration Cache 首跑/复用 TestKit 测试。
- [x] 更新 PRD 状态/验收、ARCHITECTURE、API、DECISIONS 和 CHANGELOG。
- [x] 运行受影响模块测试、`check`、`validatePlugins`、配置缓存和适用的 Isolated Projects 检查。

## 5. 验收标准

- Kotlin DSL TestKit 项目可应用 `cn.allinmc.loom`，声明最小 `loom {}` DSL，并成功完成配置缓存首跑与二跑复用。
- Groovy DSL TestKit 项目可使用等价闭包语法完成同一声明，且不依赖网络或 Minecraft 下载。
- 缺少 Minecraft 版本、重复目标、非法 Loader ID，以及 `maxWorkers`、`maxProcesses`、`maxLegacyProcesses` 三个非法并发字段各有独立失败测试；错误包含稳定错误码或类型以及字段路径。
- 快照模型只包含不可变、可序列化值；`api-model` 与 `engine` 不导入任何 Gradle `Project`、`Task`、`Configuration` 或内部 API。
- `check`、`validatePlugins`、受影响 TestKit 测试、Configuration Cache 复用测试和适用的 `help --isolated-projects` 在无污染环境中通过。
- 配置阶段没有网络访问、Minecraft/Loader 构件下载、外部进程、源树大规模哈希或用户源目录修改。
- PRD、ARCHITECTURE、API、DECISIONS、CHANGELOG 和本规格与实现状态一致；不得标记任何真实 Loader/Minecraft 组合为已支持。

## 6. 风险 / 待定

- Gradle 管理对象的 Kotlin/Groovy DSL 语法可能存在细微差异；必须以 TestKit 实际脚本验证，不凭 API 形状推断兼容性。
- 当前阶段不应把 Loader ID 白名单误解为后端支持声明；真实版本和兼容性只能由 Phase 2 版本数据库及后续后端测试决定。
- 本阶段不引入远程元数据或真实构件，因此离线测试不会证明后续解析/构建能力。
