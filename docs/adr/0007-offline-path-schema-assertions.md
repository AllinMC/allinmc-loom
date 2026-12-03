# ADR-0007：路径使用类型化 API，随包路径断言离线注册

## 状态

已接受。补充 [ADR-0002](0002-json-schema-validator.md)，不取代版本数据库现有的标准 JSON Schema 校验。

## 背景

宿主文件、归档条目、URI 和诊断文本不是同一种路径。将它们交给正则进行识别或验证，会让平台差异和各协议的限制混在同一段规则中；诊断中的普通编号也不应被当作文件系统信息。另一方面，随包 Schema 原有的路径断言不能直接删掉，否则只读取 Schema 的校验器可能误接收无效文档。

## 决策

- 宿主文件用 Java 17 `Path` 和 `Files` 表达目录、路径段、文件类型与符号链接；存在性、文件归属和不覆盖仍由原边界验证。`normalize()` 不访问文件系统，不能证明实际目标就在工作区内。
- `URI` 的组成与来源白名单在地址边界验证；协议中的相对路径、归档条目和逻辑标识用各自的字面语法，不交给宿主平台猜测。生成清单和摘要时只使用允许公开的逻辑字段，不回显原始异常文本。
- 构件清单、Planner 输入、规范计划、fixture 映射锁中原有的路径断言改用 Draft 2020-12 必需词汇 `urn:allinmc:loom:vocab:path:v1`，由固定 NetworkNT `1.5.6` 依 [随包元 Schema](../../engine/src/main/resources/allinmc-path.schema.json) 在本地显式注册。保留原资源名、`$id`、实例字段与版本；分别维护 Schema 的形状限制和 engine 的更严格语义验证。正式 v2 映射锁及版本数据库的标准 Schema 不改。禁止远程解析补齐元 Schema 或断言。

## 理由

[Java SE 17 `Path`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/nio/file/Path.html) 与 [`URI`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/net/URI.html) 已提供与对象语义一致的 API；Gradle 配置继续使用公开的文件属性和 Provider。对持久化字符串，必须保留所属协议的约束，不能用宿主路径转换代替。按 [JSON Schema Draft 2020-12 Core §8.1.2](https://json-schema.org/draft/2020-12/json-schema-core.html#section-8.1.2)，不支持必需词汇的实现应拒绝处理该 Schema，而不是把断言当作注解。

## 后果

只能用认识该词汇的校验器独立校验这四份 Schema；未注册校验器不得将它们作为普通标准 Schema 放行。仓内读取入口自动走离线注册的校验器，无需使用者改变实例文档、Gradle DSL、Java 包名或 Maven 坐标。候选制品门禁核对本轮元 Schema 和契约资源的字节。不把本决定视为正式发行、跨平台文件系统或通用校验器兼容性声明。

## 备选方案

- 删除 Schema 路径断言，仅在 Java 开放时复验：会放宽独立 Schema 验证，不采用。
- 改用可选 `format`、更宽的 glob 或统一的字符串扫描器：会失去各协议自己的约束，也不能可靠失败关闭，不采用。
- 改实例路径字段类型或引入新通用校验器：改变文件格式或依赖，超出本次重构，不采用。
