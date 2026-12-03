
# FR-30：调用级下载与构件实际字节验证

> 主需求：[FR-30](../PRD.md#4-功能需求fr)

## 1. 背景与目标

本规格为 FR-30 的实施规格，上游边界见 [phase-8-fabric-target](fabric-target.md)。

## 2. 需求（要什么）

### 范围、依赖与边界

消费 [FR-29](official-metadata.md) 的精确元数据和来源声明，在目标／调用独占的暂存中准备游戏、Loader 与有序编译库。下载后关闭写者，再验证类型、路径无符号链接、长度、声明 SHA-1／SHA-256（如适用）、实际 SHA-256 和受控 ZIP/JAR；只把与来源证据绑定的字节交给 [FR-32](compile-remap-package.md)。正式构件准备只取 client、Loader 与编译库，服务端仅记录 descriptor，不下载运行构件。

**共享守卫（share guard）**：早期受控对象存取不构成经实际 FileStore 探针验证的通用共享输入缓存。当前正式准备使用调用私有副本，不启用本项目跨调用共享对象缓存、全局锁或单飞去重；不能因已有同摘要路径就跳过逐件校验。[FR-45](wcpe-client-cache.md) 仅在正式在线复验后，可选地从旧布局读取单件 client 原始字节，仍须逐件校验和物化私有副本。与 [FR-33](artifact-commit.md) 通过 FR-24、FR-25 发布本项目最终模组 JAR 及清单是两个边界。FR-30 不签发 `COMMITTED`，不做服务端运行下载、正式离线复用或远程缓存。

## 3. 设计（怎么做）

设计边界与上游契约见 §2「范围、依赖与边界」及所引规格。

## 4. 任务拆分

实施已随上游 Phase 8 批次完成，未单列任务拆分。

## 5. 验收标准

受控输入验证及正式构件准备已有证据。

- 核对 [FR-30 受控 engine 记录](fabric-target.md#84-第二阶段-fr-拆解与后续门禁)与 [G3](fabric-target.md#85-第二阶段验收矩阵草案)：合格文件字节与 provenance 相符；错误长度／摘要、截断、归档损坏、非法类型或路径、对象冲突不得作为有效输入。隔离用例比较两调用目录和已有对象字节，失败只清理当前暂存；受控测试断言（`engine/src/test/java/cn/allinmc/loom/engine/FabricExecutionRedTest.java` 第 240–424 行）不证明可移植共享发布。
- [§8.14 真实来源](fabric-target.md#814-fr-27-第一正式来源切片)须能复核验证后的 classpath 与实际编译输入一致；缺件或准备失败不进入下游，也不新增成功清单。冷／热离线输入均不是本项的通过结论；未来方案见 [FR-36](locked-offline-reuse.md)。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
