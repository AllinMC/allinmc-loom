# FR-09：不可变构件引擎

> 主需求：[FR-09](../PRD.md#4-功能需求fr)

## 1. 背景与目标

本规格汇总 FR-09 不可变构件引擎的范围与验收证据。

## 2. 需求（要什么）

### 范围与非目标

同一目标的多个调用可以独立工作：先取得与机器无关的输入身份，再在各自工作区校验并发布构件，最后独立提交可复验的调用清单。中断后的默认操作是只读分类，不接管工作区，也不把已存在对象当作调用成功。本项只定义 engine 原语，不新增 Gradle 任务、真实工具链接线、公共执行报告、输入键到产物的索引、远端缓存或自动清理，不承诺断电耐久性。

## 3. 设计（怎么做）

### 依赖与设计边界

以前序 [Phase 6 执行边界](worker-execution.md)为使用背景；三项按 FR-23 → FR-24 → FR-25 验收，不把 Gradle 模型带入 engine：

| 主子规格 | 合同边界 |
|---|---|
| [FR-23 输入键](cache-key.md) | 分域规范输入键不等于 plan 摘要、节点身份或实际字节的 `ArtifactDigest`。 |
| [FR-24 工作区与对象](artifact-publication.md) | 调用排他认领；按实际字节验证内容；无覆盖地共享发布或按限定条件保留私有副本。正确性不依赖全局锁、单飞或去重。 |
| [FR-25 调用清单与恢复](invocation-recovery.md) | `COMMITTED` 必须在复验归属和对象后提交；只读 classify、显式 `finalize`/`abandon` 不覆盖或清理其他调用。 |

**缓存职责分层（设计原则）**：只有输出可复现、输入输出完整声明并满足任务缓存契约的 Gradle 任务，才适合由 Gradle Build Cache 复用任务输出；不另做一套任务输出缓存。AllinMC 的内容对象按实际字节的摘要保存不可变构件，调用清单另记输入与来源，二者不替代任务缓存，也不把规范输入键当作对象地址或缓存命中。此处不启用新缓存，不新增索引或远程能力。

后续 [FR-33 最终模组发布](artifact-commit.md)消费这些原语，接线详见 [Phase 8 §8.10](fabric-target.md#810-fr-33-engine-only-发布编排已实现)。这不是 Phase 7 的 Gradle 公共入口，也不授予缓存命中或跨平台保证。

## 4. 任务拆分

本规格未单列任务拆分；子规格任务见所列各规格。

## 5. 验收标准

Phase 7 engine 已有 Linux 本地证据；Windows NTFS、macOS APFS 仍待实测。

- 按 [FR-23 的黄金向量与输入扰动](cache-key.md#5-验收标准)、[FR-24 的竞争、错误分类与私有降级](artifact-publication.md#5-验收标准)、[FR-25 的提交、恢复与隔离](invocation-recovery.md#5-验收标准)分别留证。验证对象字节、所有权、退出码和残留，不以文件存在或任务状态代替。
- [FR-24 原专项](artifact-publication.md#本批次-engine-验收记录)与[后续 C3 Linux](invocation-recovery.md#c1c2c3-linux-验收记录)是独立批次。同输入与不同输入各 32 个独立 JVM 已在 Linux 实跑；清理隔离与中断场景也有 C2/C3 证据，不回计 FR-24 原批次。
- `artifact-filesystem` CI（`.github/workflows/ci.yml` 第 41–106 行）只是平台路径：两组压力用例只为 Linux 启用。Windows NTFS、macOS APFS 须在实际文件系统运行对应专项，记录系统与文件系统、实跑项目和退出结果；工作流配置、跳过或 Linux 结果均不能替代。现有证据不代表跨平台验收或正式交付。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
