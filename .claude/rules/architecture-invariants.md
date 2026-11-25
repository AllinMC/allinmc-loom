# 架构不变量（防架构漂移）

> 以下约束依据[当前架构](../../ARCHITECTURE.md)、[决策登记](../../docs/adr/decision-register.md)、[ADR](../../docs/adr/README.md)和 [PRD §4](../../docs/PRD.md#4-功能需求fr)所链的各 FR 主规格。违反任一条即为架构漂移；确需改变时先追加 ADR 取代旧决策，经确认后再改。

## 1. 分层与依赖方向

- Gradle 插件适配层负责 Project、Task、Provider 和 Gradle 服务；不得把这些对象带入模型、规划器、后端或 Worker。
- 依赖方向固定为 `gradle-plugin -> engine -> api/model`；后端实现公共 SPI 并依赖模型/API。
- 构建规划器必须是纯规划组件，不访问 Project、Task、Configuration，不下载文件，不启动线程，不写输出。
- Worker 只接收可序列化的不可变值和文件路径；不得保存跨任务或跨项目可变状态。
- 插件只配置所属 Project，不读取或修改其他 Project 的可变模型。
- 模块内按职责划分实现包，公开入口、托管类型和跨模块契约保持原位；不为跨包访问而批量扩大可见性，不引入反向依赖。

## 2. 简单优先与禁用项

- 不 fork Fabric Loom、Architectury Loom、ForgeGradle 或 Stonecutter。
- 不引入第二套隐藏任务执行引擎；Gradle 原生任务图是唯一执行编排边界。
- 不实现自有 remapper/decompiler，除非有明确缺口并完成许可、兼容性与 ADR 评审。
- 不使用 Gradle 内部 API、反射访问内部实现、修改 daemon，也不以 BuildService 充当全局构件锁。
- 不引入运行时服务或数据库来替代本地锁定快照与构建输入。
- 禁止用正则识别、校验、切分或脱敏文件系统路径、归档条目名、URI 路径和直接用作路径的组件。宿主文件使用 JDK `Path`／`Files`，地址使用 `URI`，可移植协议字段按各自字面分段规则校验；不得以词法规范化替代文件归属或符号链接校验。诊断只投影允许公开的逻辑信息，不回显原始异常或宿主路径。

## 3. 真源与一致性约束

- 产品需求、范围和验收以 `docs/PRD.md` 为真源；当前架构以 `ARCHITECTURE.md` 为真源；公共契约以 `docs/API.md` 为真源。
- 现行细化事实归 [FR 主规格](../../docs/specs/README.md)；[决策登记](../../docs/adr/decision-register.md)保留简明裁决，[SDD ADR](../../docs/adr/README.md)通过交叉引用补充叙事，不删除或覆盖已接受的决策。旧设计包原件只作本机历史留存，不作为规范依据；Schema 和验证工具不是过程稿。
- 版本数据库是实际目标支持状态的真源；产品版本范围不是支持承诺。未验证目标不得宣称稳定支持。
- 映射、Loader、后端和数据库选择必须可解释、带来源/校验和并由锁文件固定；普通构建不得静默更新。
- 每次调用拥有唯一工作区和清单；最终构件不可变，任何共享发布不得覆盖现有对象。

## 4. 技术栈锁定

- Java/Kotlin Gradle 插件、多模块 Gradle 构建、Gradle TestKit、Worker API 和 Java Toolchains。
- 仓库构建与验收统一使用 Gradle Kotlin DSL 和类型化的 `build-logic` 任务，不新增或调用 Python 脚本；本机归档不能作为构建输入。候选门禁见 [ADR-0006](../../docs/adr/README.md#adr-0006)。
- 只使用现代公开 Gradle API：`tasks.register`、`TaskProvider`、托管属性、Worker API、Toolchains 和受支持的 BuildService。
- Configuration Cache 兼容是强制要求；Isolated Projects 是一等设计约束和 CI 目标，但因 Gradle 当前仍为 incubating，不得宣称稳定支持。
- Gradle 主机 JVM、编译工具链、后端 Worker JVM 和 Minecraft 运行时 JVM 必须独立建模。
- 所有注释、日志和提交正文使用简体中文；测试标识符遵守 `.claude/rules/test-conventions.md`。

## 红线（出现即停止并先确认）

引入被禁的 fork/隐藏执行引擎/Gradle 内部 API · 跨层传递 Gradle 可变对象 · 破坏 PRD/架构/ADR/版本数据库真源 · 让普通构建静默漂移映射或 Loader · 使用全局构建/JAR/输出锁 · 复用或覆盖非本调用工作区 · 将未验证目标宣称为稳定支持 · 擅自更换技术栈或已接受架构决策。
