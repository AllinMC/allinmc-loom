# 功能规格：Phase 4 Mapping Provider SPI 与 fixture 模型
> 主需求：[FR-14](../PRD.md#fr-14)
> 状态：已通过本地离线验收（2026-11-18，未发版；canonical provenance evidence 已过滤机器绝对路径）　·　阶段：Phase 4　·　原验收工作区：master（未创建提交）。

## 1. 背景与目标

Phase 3 Source Overlay 已通过验收。Phase 4 先建立映射解析的公共契约和离线 fixture 边界，为后续确定性候选解析、校验和验证以及 lockfile 提供稳定输入。本规格只覆盖 FR-14，不接入真实映射源，不联网，不执行反编译或重映射。

目标是提供不依赖 Gradle API 的 Mapping Provider SPI、不可变请求/候选/解析模型、受控 fixture provider 和稳定解析记录序列化，使后续 FR-15 可以在不改变公共模型的前提下实现候选评分与锁定选择。

## 2. 需求（要什么）

### 2.1 范围内

- 在 `api-model` 中增加映射请求、锁定选择、候选、支持性结果、转换步骤、解析结果和稳定错误码/异常模型。
- 在 `api-model` 的公共 API 包中增加 `MappingProvider` 接口；接口只接受/返回不可变值，不暴露 Gradle `Project`、`Task`、`Property` 或文件句柄。
- 在 `engine` 中增加只使用显式本地候选的 `FixtureMappingProvider`，测试通过构造器传入候选，不使用全局注册表、网络或环境变量。
- 在 `engine` 中增加 `MappingResolutionSerializer`，提供不含机器绝对路径、不含随机工作区标识的 canonical bytes；字段和集合顺序必须固定。
- 复用现有 `LoomTarget`、`LoaderId` 和 `ProvenanceRecord`，保持 `gradle-plugin -> engine -> api-model` 的依赖方向。

### 2.2 不做（范围外）

- 不实现 FR-15 的候选评分、自动解析器、歧义处理、校验和实际验证或 provider 注册排序逻辑。
- 不实现 FR-16 的 lockfile 读写和 `loomUpdateLock`；本阶段只为锁定选择提供值对象。
- 不修改 `loom` DSL、注册 Gradle 任务、引入 TestKit 任务适配或修改配置缓存行为。
- 不访问网络、下载映射、读取远程元数据、启动外部进程、反编译、重映射或编译。
- 不接入 Official、Yarn、Intermediary、MCP、SRG、Tiny 或任何真实 provider；fixture 不代表真实目标支持。

## 3. 设计（怎么做）

### 3.1 模块边界

| 模块 | 变更 | 约束 |
|---|---|---|
| `api-model` | 纯 Java 17 不可变 record、枚举和异常 | 不依赖 Gradle、网络库或文件系统；集合防御性复制并按契约排序 |
| `engine` | fixture provider、解析记录 canonical 序列化和单元测试 | 只接受内存模型；不访问网络，不持有静态可变注册表 |
| `gradle-plugin` | 不变更 | FR-14 不注册任务、不扩展 DSL |

### 3.2 公共模型

模型名称和职责固定如下；具体构造器应使用现有 record 风格，在紧凑构造器中校验必填值并防御性复制集合。

- `MappingRequest`
  - `LoomTarget target`
  - `String sourceNamespace`
  - `String targetNamespace`
  - `List<String> allowedProviderIds`
  - `MappingSelection lockedSelection`（允许为空，表示没有锁定选择）
  - `List<String> requiredCapabilities`
  - `Map<String, String> options`
- `MappingSelection`
  - `String providerId`
  - `String mappingVersion`
  - `String sourceNamespace`
  - `String targetNamespace`
  - `String contentSha256`
  - 该值对象只表达锁定身份，不负责验证摘要；验证留给 FR-15、FR-16。
- `MappingSupportResult`
  - `boolean supported`
  - `String reason`
  - `List<String> missingCapabilities`
  - 不包含评分；评分属于 FR-15。
- `MappingTransformationStep`
  - `String stepId`
  - `String fromNamespace`
  - `String toNamespace`
  - `String toolId`
  - `String toolVersion`
  - 只描述转换路径，不执行转换。
- `MappingCandidate`
  - `MappingSelection selection`
  - `String sourceUri`
  - `ProvenanceRecord provenance`
  - `List<String> capabilities`
  - `List<MappingTransformationStep> transformationPath`
  - `int declaredPriority`
  - `declaredPriority` 是 fixture 显式提供的声明值，不由 provider 注册顺序推导。
- `MappingResolution`
  - `MappingCandidate candidate`
  - `List<MappingTransformationStep> transformationPath`
  - 解析结果复制候选的身份/来源信息，并固定最终转换路径；不携带 Gradle 对象、文件路径或运行时句柄。

### 3.3 Provider SPI

公共接口位于 `cn.allinmc.loom.api.MappingProvider`，契约为：

```java
public interface MappingProvider {
    String id();
    MappingSupportResult supports(MappingRequest request);
    MappingResolution resolve(MappingRequest request);
}
```

契约要求：

- `id()` 非空且在单个解析上下文中稳定。
- `supports` 只判断 provider 能否处理请求，返回稳定原因和缺失能力，不改变请求或 provider 状态。
- `resolve` 只返回与请求匹配的 fixture 解析结果；请求不支持或没有匹配候选时抛出 `MappingException`，不得伪造解析结果。
- provider 不自行联网、不读取 Gradle 对象、不依赖调用顺序、不使用静态可变缓存。

### 3.4 Fixture Provider

`engine` 中实现 `FixtureMappingProvider`：

- 构造器接收候选列表并进行防御性复制；候选按稳定身份排序，不保留调用方集合。
- provider ID 由构造器显式传入或固定为 `test-fixture`，不能从机器路径或随机值生成。
- `supports` 检查目标、源/目标命名空间、允许 provider、锁定 provider/version/namespace/checksum 和 required capabilities；只要不满足即返回 `supported=false` 及中文原因。
- `resolve` 只有在当前请求恰好匹配一个 fixture 候选时才返回解析结果；无匹配候选返回 `AICL-MAPPING-NOT-FOUND`，多个匹配候选返回 `AICL-MAPPING-NOT-SUPPORTED`，不得在本阶段自行评分、排序后选择或使用 `declaredPriority` 消歧。候选声明顺序变化不得改变唯一匹配结果。
- fixture 的 `sourceUri` 必须是稳定的逻辑 URI，例如 `fixture://test-fixture/<name>`，不得写入本地绝对路径。

### 3.5 错误模型

新增 `MappingErrorCode`，FR-14 只定义以下错误：

- `AICL-MAPPING-REQUEST-INVALID`：请求必填字段为空、命名空间非法或集合含空值。
- `AICL-MAPPING-NOT-SUPPORTED`：provider 明确不支持请求。
- `AICL-MAPPING-NOT-FOUND`：provider 支持请求但没有可返回的 fixture 候选。

新增 `MappingException`，至少携带 `MappingErrorCode`、`fieldPath` 和稳定中文消息，消息以错误码开头；不在本阶段加入 FR-15、FR-16 的锁失配、摘要错误或歧义错误。

### 3.6 稳定序列化

`MappingResolutionSerializer.canonicalBytes(MappingResolution)` 使用现有 Jackson 能力生成 UTF-8 JSON：

- 顶层字段顺序固定为 `providerId`、`mappingVersion`、`sourceNamespace`、`targetNamespace`、`contentSha256`、`sourceUri`、`provenance`、`capabilities`、`transformationPath`。
- `capabilities` 和转换步骤按模型定义的稳定顺序输出；不使用输入集合/注册顺序作为隐含排序依据。
- canonical bytes 不包含计算后的 digest、机器绝对路径、随机 workspace ID 或当前时间；来源 evidence 中可移植的 fixture 标识保留，机器路径元素在 canonical 投影中省略。
- 序列化失败转换为带中文消息的 `IllegalStateException`；FR-15、FR-16 再复用该 canonical bytes 计算摘要和锁文件内容。

## 4. 任务拆分

- [x] 创建 `api-model` 映射模型、错误码、异常和 `MappingProvider` SPI。
- [x] 创建 `engine` 的 `FixtureMappingProvider` 和 `MappingResolutionSerializer`。
- [x] 先写失败测试，再实现支持/拒绝、锁定字段匹配、集合不可变、候选顺序稳定和 canonical bytes 稳定行为。
- [x] 验证 `api-model`/`engine` 不引用 Gradle API、网络或外部进程。
- [x] 同步 `docs/API.md`、`ARCHITECTURE.md`、`CHANGELOG.md` 的“当前实现”描述；不注册 Gradle 任务，不更新 FR-06 为已交付。
- [x] 运行受影响模块测试、`check` 和 `validatePlugins`，记录 FR-15、FR-16 未实现边界。

## 5. 验收标准

- `MappingProvider`、请求、候选、解析结果和转换步骤均可在 `api-model` 独立编译，且不引入 Gradle API。
- fixture provider 对支持请求返回稳定解析结果，对不支持请求返回结构化 `AICL-MAPPING-NOT-SUPPORTED`，没有候选时返回 `AICL-MAPPING-NOT-FOUND`。
- 所有输入列表、集合和映射完成防御性复制；调用方修改原始集合或尝试修改结果集合不会改变 provider/结果。
- 相同请求和候选集合仅改变声明顺序时，`MappingResolutionSerializer.canonicalBytes` 字节完全一致；输出不包含机器绝对路径、随机工作区标识或当前时间。
- 锁定选择的 provider、版本、命名空间和摘要字段会被 provider 检查；不匹配不会回退到其他候选。锁文件本身仍由 FR-16 实现。
- 测试标识符使用英文 lowerCamelCase；`@DisplayName`、断言消息和注释使用简体中文。
- 相关单元测试、`check` 和 `validatePlugins` 通过；不要求也不得声称真实 provider、网络、重映射或 Gradle 任务已可用。

## 6. 风险 / 待定

- FR-15 需要在本模型基础上冻结候选评分和同分失败规则；本阶段不提前实现评分，避免把解析策略与 provider SPI 混在一起。
- FR-16 需要决定 lockfile 的完整顶层结构和原子替换细节；本阶段只提供 `MappingSelection`，不写锁文件。
- 真实 provider 接入必须单独完成许可证、公开 API、来源、校验和和 provenance 审查；本规格不把 fixture 结果解释为真实支持。
- 若实现过程中发现必须改变已接受 ADR、增加外部依赖或把 Gradle 对象带入模型，应停止并先追加/取代 ADR，不在代码中静默偏离。
