# ADR-0004：Source Overlay 稳定选择与 manifest 边界

> 格式说明：本 ADR 接受早于现行六段模板（状态/背景/决策/理由/后果/备选方案）；「限制」节承担后果与边界作用，正文按已接受原文保留，未补写的段落在历史上为空。新增 ADR 须使用 [\_template](_template.md)。

## 状态

已接受

## 决策

Source Overlay 固定使用 `TARGET > LOADER > VERSION_FAMILY > SHARED` 优先级。相同逻辑路径由高层选择并记录 shadowed 候选；同层重复、不同路径相同 FQCN 和已知元数据多候选显式失败，普通资源只选择最高层，不做隐式文本合并。

manifest 只包含目标上下文、层、稳定根身份、逻辑路径、文件类型、FQCN 和 SHA-256，不包含机器绝对路径或随机 workspace ID。`loomResolveSources` 在任务执行阶段读取源根，输出路径使用调用级唯一 workspace service。

## 理由

- 固定优先级和稳定排序让不同文件系统枚举顺序产生相同结果。
- manifest 可作为后续编译输入和缓存身份，不泄漏机器路径或调用随机数。
- 元数据合并属于 Loader/backend 语义，本阶段显式拒绝多候选，避免错误拼接。

## 限制

本阶段不实现映射、规划器、Worker、编译、源物化或后端结构化合并。
