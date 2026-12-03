# FR-02：Gradle 插件与模块骨架

> 主需求：[FR-02](../PRD.md#4-功能需求fr)

## 1. 背景与目标

Phase 0 在 [FR-01 治理基线](sdd-governance.md) 上建立可应用的二进制插件。验收范围是唯一核心插件 ID `cn.allinmc.loom`、插件标记、实现类及 `loom` 扩展的注册，并建立四模块和质量门禁骨架。完整 DSL、版本数据库、规划与执行、Minecraft/Loader 后端均不是本项的验收对象。

## 2. 需求（要什么）

本规格为汇总入口，范围内/外边界见 §1。

## 3. 设计（怎么做）

### 设计入口

- 以[公共插件契约](../API.md#gradle-插件)为准。最小实现使用公开 Gradle API，生产依赖方向为 `gradle-plugin -> engine -> api-model`，`integration-tests` 负责 TestKit；模块边界见[架构](../../ARCHITECTURE.md#2-模块与依赖)。
- [ADR-011](../adr/decision-register.md#adr-011-phase-0-构建基线与模块边界)记录 Gradle 9.9.1 / Java 17 的 Phase 0 基线与 Spotless、Checkstyle、TestKit 门禁。[ADR-012](../adr/decision-register.md#adr-012-isolated-projects-下的模块本地配置)要求模块本地配置，不从根脚本配置其他项目。基线不是最低版本、完整兼容矩阵或 Isolated Projects 稳定性承诺。

## 4. 任务拆分

任务拆分已在实施中合并执行，未单列。

## 5. 验收标准

1. `settings.gradle.kts` 声明 `api-model`、`engine`、`gradle-plugin`、`integration-tests`；生成的 `META-INF/gradle-plugins/cn.allinmc.loom.properties` 指向已编译的 `cn.allinmc.loom.gradle.AllinMcLoomPlugin`。
2. 插件应用 TestKit（`integration-tests/src/test/java/cn/allinmc/loom/gradle/PluginApplicationTest.java`）在独立工程按 ID 应用插件，实际检查 `loom` 注册；在同一临时工程检查 Configuration Cache 首次保存、二次复用。另用无用户初始化脚本的 Gradle 用户目录检查 `help --isolated-projects`，不以 `help` 代替应用测试。
3. 基线要求本地 `check validatePlugins` 成功；CI 工作流 `.github/workflows/ci.yml` 是验收路径，工作流存在不等于托管执行通过。

2026-11-17 本机阶段报告记录应用 TestKit 1 项通过、本地 `check validatePlugins` 成功和隔离用户目录下的 `help --isolated-projects` 成功，参见 [ADR-012](../adr/decision-register.md#adr-012-isolated-projects-下的模块本地配置)与[未发布日志](../../CHANGELOG.md#未发布版本)。该历史验收没有覆盖干净环境下的 Wrapper 首次下载、跨版本/跨平台矩阵、真实目标或正式发行。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
