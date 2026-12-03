# ADR-0003：数据库更新任务使用调用级唯一工作区

> 格式说明：本 ADR 接受早于现行六段模板（状态/背景/决策/理由/后果/备选方案）；「限制」节承担后果与边界作用，正文按已接受原文保留，未补写的段落在历史上为空。新增 ADR 须使用 [\_template](_template.md)。

## 状态

已接受

## 背景

`loomUpdateDatabase` 需要从声明的本地输入生成输出。固定 `build/allinmc-loom/database/database.json` 会让重复 Gradle 调用共享输出并产生覆盖风险，违背不可变构件和调用级隔离约束。

## 决策

通过公开 Gradle `BuildService` 在每个 Gradle 调用中生成唯一 workspace ID，并将任务的 `RegularFileProperty` 输出映射到 `build/allinmc-loom/database/<workspace-id>/`。BuildService 不持有锁、不负责去重、不跨项目保存可变状态。复制操作不使用覆盖式选项。

## 理由

- 输出路径在 Gradle 任务属性中声明，任务图和 Configuration Cache 可以观察输入输出。
- 同一项目的重复调用拥有不同物理输出，不覆盖已有不可变对象。
- BuildService 只提供调用级身份，不把 Gradle Project、Task 或 Configuration 传入引擎。

## 限制

Phase 2 只复制和验证本地数据库输入，不联网、不启动外部进程，也不实现共享对象发布或全局锁。
