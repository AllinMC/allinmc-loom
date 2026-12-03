
# FR-31：正式 Fabric 映射、独立锁与只读重放

> 主需求：[FR-31](../PRD.md#4-功能需求fr)

## 1. 背景与目标

本规格为 FR-31 的实施规格，上游边界见 [phase-8-fabric-target](fabric-target.md)。

## 2. 需求（要什么）

### 范围、依赖与边界

依赖 [FR-28 审查](source-approval.md)、[FR-29 精确元数据](official-metadata.md)、[FR-30 调用级字节验证](verified-artifacts.md)及 [Phase 4 映射锁边界](mapping-lockfile.md)。Provider 绑定精确 Fabric Meta 记录、受控 Maven 归档与 `.sha256` 旁车，校验实际归档和 Tiny 字节（不是只相信声明），输出 provider/version、来源、source/target namespace、转换路径和摘要；[FR-32](compile-remap-package.md)仅据实测命名空间作 remap 决策。

- **历史 v1**：早期 FR-31 受控验证包含 Intermediary/Yarn 候选、Tiny header，未放宽 `fixture://` v1。`loomUpdateLock`／`loomValidate` 和 `loomBuildFixture` 保留原语义；`official → named` 的隔离 probe 不是正式 Yarn 支持。
- **现行独立 v2**：按 [ADR-024](../adr/decision-register.md#adr-024-fabric-正式来源使用独立-v2-映射锁)仅锁 `1.21.11` + Fabric Loader `0.20.1` 的官方 Intermediary `-v2.jar`、`official → intermediary`。只有 `loomUpdateFabricMappingLock` 可更新 `gradle/allinmc-loom.fabric-mapping.lock`；普通 `loomBuildFabric` 只读在线复验长度、归档／Tiny SHA-256 和命名空间，不迁移、不回退 v1 或接受本地替代。不做正式离线复用、其他 provider/目标、工具库分发或游戏运行。

## 3. 设计（怎么做）

设计边界与上游契约见 §2「范围、依赖与边界」及所引规格。

## 4. 任务拆分

实施已随上游 Phase 8 批次完成，未单列任务拆分。

## 5. 验收标准

早期 provider 事实和正式独立 v2 链分别已验收。

- 按 [G4](fabric-target.md#85-第二阶段验收矩阵草案)复验实际归档字节、锁定 namespace 与转换身份；显式更新一次后普通构建应保留锁字节及修改时间。拒绝缺锁、错误协议、来源／版本／摘要漂移与非法 Tiny，不发布新 `COMMITTED`。
- 早期 provider 验证与正式 v2 实证分别见 [§8.4](fabric-target.md#84-第二阶段-fr-拆解与后续门禁)、[§8.14](fabric-target.md#814-fr-27-第一正式来源切片)；正式锁的 v2 Schema 为 `engine/src/main/resources/fabric-mapping-lock.schema.json`。受控 fixture、内置 remap probe、真正在线只读重放的通过记录分别计算。

## 6. 风险 / 待定

暂无已登记的额外风险与待决项。
