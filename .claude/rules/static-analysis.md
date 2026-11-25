# 代码风格与静态检查（防风格 / 质量漂移）

> AllinMC Loom 使用 Java/Kotlin Gradle 插件技术栈。工具版本固定在 Gradle 构建配置中，Phase 0 已建立 Spotless、Checkstyle 和 CI 骨架，后续按验证证据扩展。

## 1. 工具链

- **Kotlin**：优先使用 `ktlint` 或 `detekt`，版本固定后纳入 `check` 与 CI。
- **Java**：使用 `spotless`（google-java-format 或项目选定格式化器）配合 `checkstyle` 或 `pmd`，版本固定后纳入 `check` 与 CI。
- **Gradle 构建脚本**：遵循 Kotlin/Java 风格和中文注释规则；禁止 Gradle 内部 API 与反射访问。
- **依赖漏洞**：Phase 0 只有插件骨架与测试依赖，不引入重型漏洞扫描工具；扫描工具延后到生产依赖引入或 Phase 2，并在 CI 与实施计划中明确记录，不伪装为已完成扫描。

## 2. 强制要求

- CI 中格式检查、静态检查、`validatePlugins`、单元测试和 TestKit 验证均为合并门禁；Phase 0 的本地验证结果必须记录准确命令，不能把本地结果冒充 CI 已通过。
- 本地提交前运行受影响模块的格式化检查、静态检查和测试。
- 禁用 lint 规则必须集中配置并写明中文原因，不在代码中零散关闭。
- 发现 Gradle API 使用不兼容、配置缓存问题或跨项目状态访问时，优先修复设计，不以抑制检查绕过。
