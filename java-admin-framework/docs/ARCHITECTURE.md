# 架构说明

## 1. 定位
基于 Spring Boot 的**模块化单体（modular monolith）**企业后台基础框架，作为后续业务系统的脚手架。覆盖 RBAC 权限、认证授权与刷新令牌、性能监控、工作流审批、统一响应/异常/分页、操作审计与脱敏追溯、写接口幂等、Token 版本失效、数据权限扩展点。

技术栈：持久层 **MyBatis**（自建动态 DSL 兼容层，SQL 由 `DynamicMapper` 经 SqlSession 执行）、任务调度 **Quartz**（RAMJobStore）、工作流 **Flowable 7.1.0**；数据库由 `db/init/` 手工初始化（已移除 Flyway）；全流程**不使用 Docker**。

## 2. 分层
```
基础层      common · extension · realtime · kafka · codegen ← 无业务、可独立复用（extension 只承载可选插件运行时）
框架装配层  framework                                  ← 全局 Spring 配置、指标链路、N+1/慢查询监听
业务域层    security · system · monitor · job · workbench · workflow
启动装配层  admin                                      ← 唯一可部署模块（@SpringBootApplication 扫描 com.acme.scaffold）
```
- `security` 在 V1.0.6 重构中从 `system` 抽出为独立模块，承载认证授权与令牌域。
- `extension`（`scaffold-extension`）承载外部插件 jar 的清单扫描、加载与卸载；
  SPI 契约仍位于 `common.plugin`，业务模块与业务运行时只依赖契约。插件默认关闭
  （`scaffold.plugin.enabled=false`），启用方式见 [EXTENDING.md](EXTENDING.md)。
- `common` 内含 `mybatis.dsl` 单包（40 个类：动态 SQL 兼容类型、表登记、写入助手、映射与分页），`framework` 内含 `config`/`observability`/`monitor.detection` 子包——保留为子包而非独立模块（见 §5 重构说明）。

## 3. 关键技术决策
| 关注点 | 方案 | 说明 |
|---|---|---|
| 持久层 | MyBatis（`mybatis.dsl`：`SqlWriters`/`SqlTables`/`SqlStatement`） | 租户隔离、逻辑删除、审计填充、keyset 分页内建于统一 DSL 层 |
| 调度 | Quartz（RAMJobStore + 应用内嵌线程池） | 周期性任务与 DAG 依赖 |
| 工作流 | Flowable 7.1.0 | 流程定义/实例/任务，认领/转办/完成 + 管理员治理 |
| 认证 | JWT（HS256+RS256 混合 `CompositeJwtDecoder`）+ 刷新令牌 + Token 版本失效 | `sub` 数值声明按 `Number→intValue()` 解析 |
| 授权服务器 | OAuth2 授权码/令牌/同意/内省（资源服务器复用同一解码器） | 权限码由 `ApiResourceAutoSyncRunner` 扫描 `@PreAuthorize` 自动落库并授予 SUPER_ADMIN |
| 实时 | WebSocket（握手鉴权经 `realtime.port.HandshakeTokenAuthenticator`） | 在线会话、实时通知 |
| 多租户 | 租户列 + 旁路上下文（`TenantContext`） | 数据层强制隔离 |
| 数据权限 | `DataScope` 切面 + Port 防腐层 | system 提供适配器，security 定义规则 |
| 脱敏 | `SensitiveMasker` + `SensitiveType` | 字段级脱敏追溯 |
| 写幂等 | 幂等键 + `IdempotencyRecord` | 写接口防重放 |
| 可观测 | Micrometer + N+1/慢查询监听器（`framework.monitor.detection`） | 指标/链路/慢查询探针 |
| 扩展机制 | `common.plugin` 契约 + `scaffold-extension` 运行时 | `@Extension` Bean 自动注册；外部 jar 原子加载/卸载，失败不泄漏注册项 |

## 4. 依赖 DAG（H5 校验通过，无环）
```
common     ← (extension, realtime, kafka, codegen, security)
extension  ← common
realtime← common
security← common, realtime
framework← common, realtime
system  ← common, realtime, security
monitor ← common, framework, security, system
job     ← common, monitor, system
workbench← common, system
workflow← common, monitor, realtime, system
admin   ← 全部模块（聚合装配，无可反依赖）
```

## 5. 历史重构说明（V1.0.6）
**目标**：消除重复、合理拆分模块、产出干净基础版本，并保持对外接口与表结构兼容。

**已做**：
1. 文档清理：`docs/archive`（14 份历史归档）与 `manual/` 内规划/历史/冗余文档已删除；生成 `ARCHITECTURE/MODULES/KEY-FLOWS/USAGE` 四份新核心文档。
2. 模块拆分：将 `system` 内的 `security.*` 子包抽出为独立模块 **`scaffold-security`**（依赖 `common`+`realtime`，被 `system`/`monitor`/`admin` 反向依赖，DAG 安全）。
3. 修复既存坏测试：`scaffold-admin` 的 `CoreApiE2eTest` 因 `TaskView` 记录签名变更未同步而编译失败，已对齐 9 组件签名。

**未做（及原因）**：`mybatis`（在 `common` 内）与 `config`/`observability`/`monitor.detection`（在 `framework` 内）**未**抽成独立模块——
- `common` 与 `mybatis` 存在**双向依赖环**（common 用 `SqlWriters` 写入、mybatis 用 common 的 `Result`/`ErrorCode`），强行拆分将导致 Maven 编译顺序崩溃；
- `framework` 内 `config` 依赖自身的 `monitor.detection` 与 `realtime`，子包互相耦合，抽出需先抽取 N+1 探测子系统，连锁风险高。
保持子包形态是当下**唯一不破坏 929+ 测试的解**；若后续要彻底解耦，应先打破 `common↔mybatis` 环（把 `SqlWriters` 所依赖的 common 类型下沉或反向整理），再逐步抽离。

**当时验证**：受影响模块 `mvn -o -pl <受影响模块> -am clean test` 全绿、`scripts/check-conventions.py` exit=0。
该节是 V1.0.6 历史记录，当前模块数与测试口径以 §2、§4 与根 `pom.xml` 为准。

---

## 6. 演进路线与候选模块（规划态）

> 详细路线图、阶段划分、优先级与验收口径见 **[ROADMAP.md](ROADMAP.md)**；
> 平台化方案见 **[PLATFORM-EVOLUTION-PLAN.md](PLATFORM-EVOLUTION-PLAN.md)**；
> 外部扩展开发方式见 **[EXTENDING.md](EXTENDING.md)**。本节仅作架构层面的衔接说明。

### 6.1 演进目标
当前 15 个模块已实现功能完整的模块化单体脚手架，并把插件运行时独立为 `scaffold-extension`。
下一阶段目标：在不破坏既有依赖 DAG 与对外契约的前提下，持续增强可扩展性、可观测性与可维护性。

### 6.2 规划方向
- 独立前端组件库包（`packages/ui`）、网关层与多区域复制仍为规划项，见
  [PLATFORM-EVOLUTION-PLAN.md](PLATFORM-EVOLUTION-PLAN.md)。
- 低代码表单、AI 脚手架、CMS、IM、审批门户与插件运行时已落地，真实归属以
  [MODULES.md](MODULES.md) 和根 `pom.xml` 为准；不再将已落地能力列为“未创建模块”。

### 6.3 对既有架构约束的延续
- **依赖 DAG 无环（H5）不可破坏**：任一候选模块加入后，须通过 `scripts/check-conventions.py` 校验；特性模块之间不互相直连 Service，协作经 **Port 防腐层** 或上层 `admin` 编排。
- **`common ↔ mybatis` 环仍在**：新增模块应避免把扩展逻辑塞回 `common`；插件机制以"外部 jar 仅经 Port/事件访问领域"为契约。
- **统一门禁与开发约定不变**：新增模块须 `python3 scripts/check-all.py`（7 步，硬性项 EXIT=0）+ `mvn -f pom.xml -pl <module> -am test` BUILD SUCCESS；同时更新 `scripts/gate_lib.py` 模块白名单/DAG 与文档。DDL 引号、i18n 命名空间、权限码自动登记等铁律延续（详见 ROADMAP §5）。
- **当前 §4 依赖 DAG 为权威基线**：候选模块的依赖边不得与现有 15 个模块形成环；外部扩展只能依赖 SPI 契约或经 Port/事件访问业务。
