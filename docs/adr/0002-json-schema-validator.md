# ADR-0002：使用 NetworkNT JSON Schema 校验器

> 格式说明：本 ADR 接受早于现行六段模板（状态/背景/决策/理由/后果/备选方案）；「Phase 2 限制」节承担后果与边界作用，正文按已接受原文保留，未补写的段落在历史上为空。新增 ADR 须使用 [\_template](_template.md)。

## 状态

已接受

## 背景

Phase 2 需要校验既有 `schemas/target.schema.json`，包括禁止未知字段、枚举、Java 角色和结构化错误路径。自行实现不完整的 JSON Schema 引擎会产生兼容性和安全风险。

## 决策

集成 `com.networknt:json-schema-validator:1.5.6`，按 Apache-2.0 许可证进行兼容性处理，并使用其公开 `JsonSchemaFactory`、`JsonSchema` 和 `ValidationMessage` API。版本固定在 `engine/build.gradle.kts`，错误关键字、路径和消息转换为 AllinMC 稳定数据库错误。

## 理由

- 支持现有 Schema 使用的 Draft 2020-12 能力，避免自建通用校验器。
- 公开 API 可在纯 Java `engine` 中调用，不向 Gradle 模型泄漏。
- Apache-2.0 与本项目 MIT 许可兼容，依赖版本可审计。

## 备选方案

- **自建 JSON Schema 引擎**：不完整且难以覆盖未知字段、枚举和错误树，拒绝。
- **仅使用 Jackson 手工校验**：无法完整实现 JSON Schema 关键字，拒绝作为通用校验方案。
- **其他 Schema 库**：若许可证、Draft 2020-12 支持或公开 API 不满足，将在后续 ADR 中替换，不静默改变契约。

## Phase 2 限制

校验器只服务本地版本数据库任务和单元测试；本阶段不访问远程元数据、不下载构件、不实现版本数据库更新服务，也不宣称任何 Loader/Minecraft 组合已支持。
