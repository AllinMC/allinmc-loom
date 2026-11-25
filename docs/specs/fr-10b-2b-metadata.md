<a id="fr-10b-2b执行期官方元数据获取与校验"></a>

# FR-29：执行期官方元数据获取与校验

> 主需求：[FR-29](../PRD.md#fr-29)
>
> 状态：开发中；受控 engine 验证和正式来源的联网接线分别有证据，未发版。

## 范围、依赖与边界

前置 [FR-28 来源审查](fr-10b-2a-source-approval.md)。只在执行期由 `FabricExecutionMetadataLoader` 使用注入式 transport，按 Mojang manifest → 精确 version JSON、Fabric Meta 精确条目取得选择事实，给 [FR-30](fr-10b-2c-verified-artifacts.md) 提供声明来源、长度和摘要。目标固定为 `1.21.11` release、Fabric Loader `0.20.1`、stable Intermediary `1.21.11`、Java 21；校验 version JSON 的声明与实际摘要、字段、入口/库与 provenance，不回退 `latest` 或机器本地文件。真实 transport 只接受受控 HTTPS，无重定向，响应有界；配置不发 HTTP，不携带 Gradle 对象进入 engine。

元数据描述不是 client/server/Loader JAR 的实际复验，不发布对象或清单、不验运行、其他目标或离线复用。正式构件准备只记录 server descriptor；服务端实际输入由独立的 [FR-34](fr-10b-2g-linux-server-smoke.md) 验证。

## 验收与证据

- 在合成 transport 中断言精确请求和出参，覆盖不受控来源/跳转、版本/Java/稳定性或摘要失配、无效/超量/截断响应；诊断稳定，失败不调度编译或提交新清单。参考受控测试（`engine/src/test/java/cn/allinmc/loom/engine/FabricExecutionRedTest.java` 第 48–215 行）与 [Phase 8 §2.1](phase-8-fabric-target.md#21-minecraft-官方元数据)、[§2.2](phase-8-fabric-target.md#22-fabric-meta-元数据)的字段合同。
- [G2](phase-8-fabric-target.md#85-第二阶段验收矩阵草案)用来源记录、声明及实际响应摘要取证；[§8.14 历史联网验收](phase-8-fabric-target.md#814-fr-27-第一正式来源切片)另证正式 `loomFabricPrepare` 对真实官方输入的接线。受控离线用例不是正式离线构建证据。
