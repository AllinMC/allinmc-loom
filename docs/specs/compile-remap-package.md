
# FR-32：Java 21 编译、重映射与打包

> 主需求：[FR-32](../PRD.md#4-功能需求fr)

## 1. 背景与目标

本规格为 FR-32 的实施规格，上游边界见 [phase-8-fabric-target](fabric-target.md)。

## 2. 需求（要什么）

### 范围、依赖与边界

使用 [FR-30 的已验证 classpath](verified-artifacts.md)、[FR-31 的正式映射](official-mappings.md)、[FR-05 源覆盖层](source-overlay.md)与 [FR-23 身份协议](cache-key.md)，在显式启用的 Fabric 链中对目标产生 `VERIFIED` 打包候选，交由 [FR-33](artifact-commit.md)发布；本地 preview 合同与正式输入合同各自保留。不启动游戏，不扩 Yarn/named 或其他 Loader，不把工具 probe 或打包成功当作支持证明，不承诺跨平台归档字节相同。

- 非空 `sourceRoots` 优先；否则只用同次 Overlay 解析后的选中视图，冲突在正式准备前失败。只复制选中 Java／资源；单份 `fabric.mod.json` 不合并。身份贯通编译、重映射、打包与发布，不为直接源根伪造 Overlay 身份。
- 公共 Java Toolchains 选择 launcher，javac 在 `processIsolation()` Worker 内，release 21；区分 host、compiler、worker、runtime。输入身份绑定实际工具、映射、源、classpath、processor 与有效参数，不含机器路径、PID 或调用 ID。
- 实际 namespace 决定 remap，正式路径仅 `official → intermediary`；批准工具在隔离 Worker 内运行。正式 remap 与 package 分别以受控条目布局重建、验证关闭后的实际归档；失败只影响依赖后继与本次暂存，不产生可提交候选。

## 3. 设计（怎么做）

设计边界与上游契约见 §2「范围、依赖与边界」及所引规格。

## 4. 任务拆分

实施已随上游 Phase 8 批次完成，未单列任务拆分。

## 5. 验收标准

本地 preview、正式构件、Overlay 接线和归档确定性分别有证据。

按 [Phase 8 §8.7](fabric-target.md#87-fr-32-编译重映射与打包规格已接入受控真实-pipeline)和 [E0–E6 判据](fabric-target.md#89-fr-32-验收门禁)核对 Java 21 产物标记、实际 Worker 隔离、namespace、资源／元数据、长度与 SHA-256，覆盖输入漂移、非法归档和失败隔离。[§8.15](fabric-target.md#815-fr-27-source-overlay-正式链接线)分别保留接线、SEC-001 修复、直接根、同输入跨时刻和官方输入双跑的证据。官方双跑须比对同一锁／事实与 compile/remap/package 的实际字节和独立调用，不以摘要前缀或历史并发偶过代替；同机同工具链通过不外推到跨平台、离线复用或游戏运行。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
