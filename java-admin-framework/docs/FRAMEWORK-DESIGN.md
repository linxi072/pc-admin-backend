# 通用系统基础框架设计说明书

> 本文是 `java-admin-framework` 的**总体设计入口**，面向架构评审、二次开发与缺陷治理。
> 模块是否存在的最终判据是根 `pom.xml` 的 `<modules>`；具体包归属与依赖白名单以
> [MODULES.md](MODULES.md)、[ARCHITECTURE.md](ARCHITECTURE.md)、[KEY-FLOWS.md](KEY-FLOWS.md)
> 与 `scripts/gate_lib.py` 为准。本文与上述文档互补，不另立事实来源。

## 1. 设计目标与原则

| 目标 | 落地方式 |
|---|---|
| 基础能力开箱即用 | 认证、授权、配置、日志、异常、分页、幂等、审计、多租户统一收敛到基础/框架层，业务模块只声明式使用 |
| 可扩展、可插拔 | 15 个 Maven 模块组成无环 DAG；SPI 契约（`common.plugin`）与运行时（`scaffold-extension`）分离；特性协作经 Port 防腐层与领域事件 |
| 默认安全（fail-closed） | 租户覆盖、数据权限、字段脱敏、配置快照、缓存白名单、限流均以「异常即拒绝」为默认口径 |
| 并发与资源可控 | 写接口唯一约束 + 条件更新、一次性凭证原子抢占、熔断单探针、清单/上传体积上限、类加载器与 Bean 回滚回收 |
| 易维护、易二开 | 分层与命名由 7 步静态门禁守护；模块边界由 Maven 依赖强制；对外契约由统一 `Result`/`ErrorCode` 与 OpenAPI 描述 |

技术基线：Java 17、Spring Boot 3.3.4、MyBatis（`common.mybatis.dsl` 统一 DSL）、Quartz（RAMJobStore）、Flowable 7.1.0、JWT（HS256/RS256）、WebSocket、Kafka 客户端；数据库通过 `scaffold-admin/src/main/resources/db/init/` 的 `ddl.sql` / `dml.sql` 初始化。

## 2. 整体架构

### 2.1 分层视图

```mermaid
flowchart TB
  subgraph ACCESS["接入层"]
    FE["pc-admin-vue3-vite / 第三方客户端"]
  end
  subgraph BOOT["启动装配层"]
    ADMIN["scaffold-admin（唯一 @SpringBootApplication，聚合全部模块）"]
  end
  subgraph DOMAIN["业务域层"]
    SEC["scaffold-security<br/>认证·OAuth2·令牌·权限·限流"]
    SYS["scaffold-system<br/>RBAC·用户·字典·参数·租户·审计"]
    MON["scaffold-monitor"]
    JOB["scaffold-job"]
    WB["scaffold-workbench"]
    WF["scaffold-workflow"]
    CMS["scaffold-cms"]
    IM["scaffold-im"]
  end
  subgraph ASSEMBLY["框架装配层"]
    FW["scaffold-framework<br/>全局配置·配置中心·缓存·链路·N+1/慢查询"]
  end
  subgraph BASE["基础与扩展层"]
    COM["scaffold-common<br/>Result/ErrorCode·审计·幂等·租户·事件·MyBatis DSL·插件 SPI"]
    EXT["scaffold-extension<br/>插件清单扫描·隔离加载·回滚/卸载"]
    RT["scaffold-realtime"]
    KAFKA["scaffold-kafka"]
    CG["scaffold-codegen"]
  end
  FE --> ADMIN
  ADMIN --> SEC & SYS & MON & JOB & WB & WF & CMS & IM & FW & COM & EXT & RT & KAFKA & CG
  SEC & SYS & MON & JOB & WB & WF & CMS & IM --> FW
  SEC & SYS & MON & JOB & WB & WF & CMS & IM --> COM
  FW & EXT & RT & KAFKA & CG --> COM
  EXT -.->|仅依赖 SPI 契约| COM
```

依赖方向铁律（H5 门禁校验，无环）：

```
common ← (extension, realtime, kafka, codegen, security)
extension ← common
realtime ← common
security ← common, realtime
framework ← common, realtime
system ← common, realtime, security
monitor ← common, framework, security, system
job ← common, monitor, system
workbench ← common, system
workflow ← common, monitor, realtime, system
cms / im ← common
admin ← 全部模块（无可反依赖）
```

特性模块之间**不直连 Service**：共享能力下沉到 `common` 的 Port/事件，跨业务编排在 `admin` 或上层服务中完成。

### 2.2 一次请求的纵向链路

```
HTTP 请求
  → 过滤器链（TraceId MDC / ClientIp / AntiReplayFilter / RateLimiter / OnlineSessionFilter）
  → 认证（CompositeJwtDecoder → JwtAuthConverter / OAuth2 自省；TokenVersionVerifier 校验版本）
  → 授权（SecurityConfig + @PreAuthorize 权限码；@DataScope 注入行级条件；列权限脱敏）
  → 租户解析（TenantResolver：仅平台管理员允许 X-Tenant-Id 覆盖；TenantContext 不可变作用域）
  → 控制层 / 业务服务（@Idempotent 幂等抢占；@AuditOperation 审计切面）
  → 持久层（DSLContext / SqlWriters：自动填充租户、逻辑删除、审计字段；keyset 分页）
  → 异常归一（GlobalExceptionHandler → Result<T>；敏感细节只入日志）
  → 响应脱敏与审计落库（AuditLogService / SensitiveMasker）
```

## 3. 基础功能设计与实现

| 能力 | 核心模块 | 关键类 / 机制 | 安全与健壮性设计 |
|---|---|---|---|
| **用户认证** | `security` | `AuthController`、`JwtProvider`、`CompositeJwtDecoder`、`JwtAuthConverter`、`OAuth2TokenEndpoint`、`RefreshTokenService`、`TokenVersionCache` | BCrypt + 历史密码防复用；登录失败原子自增与渐进锁定（`LockoutRules`）；刷新令牌轮换与并发条件抢占；Token 版本自增使旧令牌即时失效；`isLocked`/`assertUsable` 统一守卫登录与 OAuth2 password 模式；JWKS/RS256 与 HS256 混合解码 |
| **权限管理** | `security` + `system` | `SecurityConfig`、`@PreAuthorize`、`ApiResourceAutoSyncRunner`、`DataScopeAspect`/`DataScopeConditions`、`ColumnPermissionApplier` | 菜单/API 权限码自动扫描落库；行级 `DataScope` 与列级 `ColumnPermission`；缺失规则、空机构集合、目标列缺失时 **fail-closed**，拒绝而非放行；字段重建失败直接抛异常，避免返回未脱敏对象 |
| **配置管理** | `framework` + `system` | `ConfigCenterPort`、`LocalConfigCenterAdapter`、`ConfigCenterService`、`ConfigCenterProperties`、`system.config.application.ConfigService` | 配置快照按 `snapshotPrefix` 白名单过滤，显式前缀必须是白名单子集，空白名单 fail-closed；敏感键正则（可配置 `sensitiveKeyPattern`，非法正则全量脱敏）掩码；`refresh()` 发布 `ConfigRefreshedEvent` 供订阅方热重载 |
| **日志记录** | `common` + `framework` + `system` | `@AuditOperation`、`AuditLogService`、`SensitiveMasker`、`LoginLogRecorder`、`TraceContext`、`OtlpSpanSerializer`、`LoggingCacheErrorHandler` | 审计字段脱敏持久化；W3C `traceparent` / MDC `traceId` 贯穿链路；N+1 与慢查询监听器、Micrometer 指标、可选 OTel 导出；关键拒绝与未预期异常带 traceId 落日志 |
| **异常处理** | `common` | `Result<T>`、`ErrorCode`/`CommonErrorCode`、`BusinessException`、`GlobalExceptionHandler` | 统一包络与错误码；校验/参数类型/上传/并发冲突/超时/未预期异常分类映射；4xx 可解释、5xx 只回通用文案，堆栈仅进服务端日志 |
| **多租户与幂等** | `common` + `security` | `TenantResolver`、`TenantEnforcement`、`IdempotencyAspect`、`IdempotencyService`、`ReplayNonceService` | 写入层强制注入当前租户，禁止 POJO 伪造 `tenant_id`；幂等唯一键 `(tenant_id, idempotency_key, api_scope)` + `REQUIRES_NEW` 独立事务 + FAILED→PROCESSING 条件更新；防重放 nonce 原子 `putIfAbsent` |

## 4. 可扩展性设计

### 4.1 三层扩展机制

1. **模块化扩展（构建期）**：按 [MODULES.md](MODULES.md#新增模块步骤) 六步新增 Maven 模块，仅声明必要依赖；登记到根 POM 与 `scripts/gate_lib.py` DAG 白名单；跨模块协作使用 Port 或领域事件（`EventPublisher`）。
2. **进程内扩展（运行期，推荐）**：实现 `common.plugin` 中的 `ExtensionPoint` 子接口（`MenuContributor` / `RouteContributor` / `ApiResourceContributor`）并标注 `@Extension`；`DefaultExtensionRegistry` 启动时自动收集，按 `order` 与 id 稳定排序，单个扩展异常隔离不影响宿主。
3. **外部插件 jar（运行期隔离）**：`scaffold-extension` 扫描 `scaffold.plugin.dir` 下 jar 的 `META-INF/scaffold-extensions/extensions.json`，每个插件独立 `URLClassLoader`；`PluginManager` 保证加载/卸载原子性：

```mermaid
stateDiagram-v2
  [*] --> 校验清单: loadPlugin(jar)
  校验清单 --> 校验类型: 体积≤64MiB / 清单≤1MiB / 条目≤200
  校验类型 --> 创建Bean: initialize=false 加载类并校验 ExtensionPoint
  创建Bean --> 注册扩展: 重复 id 拒绝
  注册扩展 --> 已加载: 记录 PluginHandle
  校验清单 --> 回滚: 任一步失败
  校验类型 --> 回滚
  创建Bean --> 回滚
  注册扩展 --> 回滚
  回滚 --> [*]: 撤销注册 → 销毁 Bean → 关闭类加载器
  已加载 --> 卸载中: unloadPlugin(id)
  卸载中 --> [*]: 撤销注册 → 销毁 Bean → 关闭类加载器（清理异常聚合抛出）
```

- **默认关闭**：`scaffold.plugin.enabled=false`，普通部署不加载外部 jar；启用配置见 [EXTENDING.md](EXTENDING.md)。
- **可信边界**：插件与宿主共享 JVM，不是安全沙箱；仅允许加载经签名/哈希校验与评审的受信 jar，禁止开放为上传目录。
- **配置中心 / 通知 / LLM 等 Port**：远端配置中心、通知渠道与云模型提供者均通过 Port 接口由外部实现注入，避免把第三方 SDK 耦合进核心模块。

## 5. 常见缺陷识别与修复清单

以下缺陷按「性能瓶颈 / 安全漏洞 / 并发冲突 / 资源泄漏」归类，均已在代码中落地修复或本轮补强；定位以源码为准。

### 5.1 安全漏洞

| 缺陷 | 根因 | 修复位置与手段 |
|---|---|---|
| `X-Tenant-Id` 任意用户可跨租户读写 | 请求头覆盖未鉴权 | `TenantResolver.resolveTenantId(..., allowHeaderOverride)` 仅平台管理员可覆盖；`TenantBypassAspect` 拒绝越权；写入层 `TenantEnforcement` 强制当前租户 |
| 数据权限/字段脱敏缺失时静默放行 | 空规则/缺列返回全集 | `DataScopeConditions`、`DataScopeAspect`、`ColumnPermissionApplier` 改 fail-closed；重建失败抛异常 |
| OAuth2 授权码/刷新令牌并发重放、禁用账号绕过 | 一次性凭证非原子兑换；账号状态未统一守卫 | `OAuth2AuthorizationCodeService.putIfAbsent`、`OAuth2TokenEndpoint` 条件抢占与 jti 容量上限；统一 `assertUsable`/`isLocked`；自省仅接受客户端身份或真实 `introspect` scope |
| 登录失败计数并发覆盖导致锁定失效 | 读-改-写旧快照覆盖 LOCKED | 数据库原子自增，非锁定路径只写失败计数 |
| 配置快照越权回显与敏感键明文 | 显式前缀绕过白名单；仅按固定子串脱敏 | `ConfigCenterService.snapshot()` 白名单子集校验 + `sensitiveKeyPattern` 正则脱敏（本轮加固：覆盖 `pwd`/`accessKeyId`/`privateKey`/`authorization`/`license`，非法正则 fail-closed 全量脱敏） |
| 外部插件非扩展类静态块在类型校验前执行 | `Class.forName(..., true, cl)` 过早初始化 | `PluginManager` 改 `initialize=false`，通过 `ExtensionPoint` 校验后再由 `beanFactory.createBean` 实例化（本轮加固） |
| 脱敏正则分组错位、嵌套 JSON/表单漏脱敏；XFF 伪造；XLSX 非法 XML 字符 | 边界解析不严谨 | `SensitiveMasker` 非捕获组 + 嵌套容器扫描；`ClientIpConfig` 按可信代理跳数解析；`CsvExporter`/XLSX 按码点过滤非法字符且保留非 BMP 字符 |

### 5.2 并发冲突

| 缺陷 | 根因 | 修复位置与手段 |
|---|---|---|
| 写接口并发重复执行 | 幂等表无唯一约束、竞态双登记 | `sys_idempotency_record` 增加 `(tenant_id, idempotency_key, api_scope)` 唯一键；冲突重查/清理过期行；FAILED→PROCESSING 条件更新；`REQUIRES_NEW` 保证业务回滚不抹掉记录 |
| 熔断 HALF_OPEN 并发洪峰 | 多线程同时进入试探 | `CircuitBreaker.halfOpenProbeInFlight` 单探针锁内放行，失败重开、成功关闭 |
| 缓存 loader 异常后重复执行 / 重入 | 无执行状态记录 | `StatisticsCache` 记录已执行 loader，避免异常后二次执行 |
| 防重放 nonce 并发通过、告警规则状态抖动、任务一次失败误记完成、IM 已读游标回退 | 非原子判断与事件提前发布 | 原子 `putIfAbsent`/`replace`；启用/重启用重置边沿；原子状态计数与提交后发事件；游标只前进 |

### 5.3 性能瓶颈

| 缺陷 | 根因 | 修复位置与手段 |
|---|---|---|
| 深度分页全表扫描、N+1 查询 | `OFFSET` 分页与循环单查 | `mybatis.dsl` keyset 游标分页（`CursorCodec` 校验非法游标返回 400）；`framework.monitor.detection` N+1/慢查询监听与指标桥接 |
| 通知/导出/导入阻塞请求或 OOM | 同步发送、无体积上限 | 通知异步化 + 熔断 + 失败保留摘要；导出行/字节双上限；导入上传字节预检与分段解析 |
| LIKE 通配符全表扫描、BigDecimal 精度丢失 | 未转义 `%`/`_`、经 `double` 中转 | `TreeBuilder`/LIKE 工具转义通配符；数值映射保真 |
| 前端包体与响应噪声 | 依赖全量引入、图表 option 浅拷贝 | 路由懒加载/按需引入规划；图表 option 深拷贝避免污染 |

### 5.4 资源泄漏与生命周期

| 缺陷 | 根因 | 修复位置与手段 |
|---|---|---|
| 插件卸载后陈旧实例仍被调用、类加载器未关闭 | 卸载只关 `URLClassLoader` | `scaffold-extension` `PluginManager`：先撤销扩展注册 → 销毁 Bean → 关闭类加载器；加载失败全量回滚；重复 id 拒绝覆盖 |
| 插件清单/归档无界消耗内存 | 全量读取清单与无上限扩展条目 | `ExtensionScanner` 清单 ≤1 MiB / 条目 ≤200；`PluginManager` jar ≤64 MiB（本轮加固） |
| 缓存/连接/流未释放 | 异常路径缺失清理 | 缓存错误处理器记录并降级；所有清单读取与压缩流使用 try-with-resources；清理异常通过 `addSuppressed` 聚合，保证其余资源继续释放 |

## 6. 核心模块职责划分（15 个模块）

| 模块 | 层 | 职责 | 关键包 / 入口 |
|---|---|---|---|
| `scaffold-common` | 基础层 | 统一 `Result`/`ErrorCode`、异常、i18n、审计/幂等切面、导出导入、MyBatis DSL、租户与事件基础设施、插件 SPI 契约 | `common.api`/`error`/`exception`/`audit`/`idempotency`/`tenant`/`event`/`plugin`、`mybatis.dsl` |
| `scaffold-extension` | 扩展运行时 | 插件清单扫描、隔离类加载、扩展注册/回滚/卸载生命周期；默认关闭 | `plugin.ExtensionScanner`、`plugin.PluginManager`、`plugin.config.PluginAutoConfiguration` |
| `scaffold-realtime` | 基础层 | WebSocket 握手鉴权端口、会话与消息网关、背压与限流 | `realtime.port`/`realtime.gateway` |
| `scaffold-kafka` | 基础层 | Kafka 保序规则、消费者薄封装与毒消息水位补偿 | `kafka.*` |
| `scaffold-codegen` | 工具层 | 表元数据读取、CRUD 骨架生成、AI 辅助脚手架 | `codegen.*`、`ai.*` |
| `scaffold-security` | 业务域 | 认证授权、JWT/刷新令牌/Token 版本、OAuth2 授权与资源服务器、密码策略、数据/列权限、防重放、限流、在线会话 | `security.auth`/`oauth2`/`jwt`/`permission`/`token`/`ratelimit`/`online` |
| `scaffold-framework` | 框架装配 | 全局 Spring 配置、数据源路由、Redis/缓存、配置中心、OpenAPI/WebSocket 装配、指标链路与 N+1/慢查询监听 | `config.*`、`observability.*`、`monitor.detection.*` |
| `scaffold-system` | 业务域 | 系统管理与 RBAC：用户/角色/菜单/机构/字典/参数/文件/站内信/公告/租户/审计/导入导出 | `system.*`、`bootstrap.ApiResourceAutoSyncRunner` |
| `scaffold-monitor` | 业务域 | 告警收件箱、健康探针、缓存与监控指标查询 | `monitor.alert`/`monitor.health`/`monitor.service` |
| `scaffold-job` | 业务域 | Quartz 任务定义、周期调度与 DAG 依赖 | `job.*` |
| `scaffold-workbench` | 业务域 | 工作台看板与报表聚合 | `workbench.*` |
| `scaffold-workflow` | 业务域 | Flowable 流程定义/实例/任务、认领/转办/完成与管理员治理、审批门户 | `workflow.*` |
| `scaffold-cms` | 业务域 | 栏目/文章/内容管理 | `cms.*` |
| `scaffold-im` | 业务域 | 站内即时消息与会话管理 | `im.*` |
| `scaffold-admin` | 启动装配 | 唯一可部署入口、运行期配置与 `db/init` 初始化脚本、前端契约聚合 | `FrameworkApplication`、`db/init/` |

## 7. 二次开发与质量门禁

- **加业务能力**：优先在对应业务域模块内按 `controller → service → domain` 落位；需要新模块时严格遵循 [MODULES.md](MODULES.md#新增模块步骤) 的六步（根 POM、最小依赖、包根、权限/菜单/路由种子、门禁 DAG 登记、文档同步）。
- **接第三方能力**：实现 `common` 定义的 Port（如 `ConfigCenterPort`、`NotificationPort`、`DivisionLlmProvider`）或 `ExtensionPoint`；不要修改核心模块源码，也不要让 `scaffold-extension` 反向依赖业务模块。
- **发版前验证**（工具链：JDK 17 + Maven 3.9 + Python 3；前端 Node 20）：

```bash
python3 java-admin-framework/scripts/check-all.py   # 7 步门禁，硬性项失败即阻断
mvn -f java-admin-framework/pom.xml test
mvn -f java-admin-framework/pom.xml -Pcoverage verify
```

- **已知边界与优先事项**（详见 [CODE-REVIEW-2026-12.md](CODE-REVIEW-2026-12.md)）：数据库语义集成测试待补（幂等并发、租户 SQL、OAuth2 并发兑换等）；`check-api-contract.py` 严格模式待开启；扩展贡献自动落库/下发、插件签名校验与卸载后宿主缓存清理尚未内置；增量 DDL 需为已部署环境单独提供升级脚本。
