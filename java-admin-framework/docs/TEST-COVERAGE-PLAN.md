# 测试覆盖重建计划（TEST-COVERAGE-PLAN）

> 状态：重建立项（V1.1.0）。V1.0.9 提交 `c9d248e` 删除了后端 929+ 测试，本计划分批恢复
> 关键模块覆盖，并按阶段收紧 JaCoCo 阈值。CI 覆盖率门禁以本计划口径为准。

## 1. 目标与阈值演进

| 阶段 | INSTRUCTION | BRANCH | 生效版本 | 说明 |
|------|-------------|--------|----------|------|
| 起步线 | ≥ 0.10 | ≥ 0.05 | 1.1.0 | 全部报告合计的聚合口径，防「零测试/覆盖率断崖」回退；弱模块逐个告警 |
| 第二批 | ≥ 0.40 | ≥ 0.30 | 1.2.0 | common/security 全量 + system 主链路 |
| 目标线 | ≥ 0.70 | ≥ 0.60 | 1.3.0 | 业务模块主链路全覆盖 |

## 2. 已恢复（1.1.0）

| 模块 | 测试类 | 覆盖目标 | 用例数 |
|------|--------|----------|--------|
| scaffold-common | `api/ResultTest` | 统一响应封装 ok/fail/分页 | 6 |
| scaffold-common | `sensitive/SensitiveMaskerTest` | 手机号/身份证/邮箱/姓名脱敏、凭证键值/嵌套容器/回归边界 | 17 |
| scaffold-common | `resilience/CircuitBreakerTest` | 熔断状态机（CLOSED→OPEN→HALF_OPEN→CLOSED）、半开单探针 | 8 |
| scaffold-common | `export/XlsxDataExporterTest` | OOXML 非法控制字符与 emoji 代理对保留 | 1 |
| scaffold-common | `tenant/TenantResolverTest` | 租户请求头仅平台管理员可覆盖、禁用回落默认租户 | 3 |
| scaffold-common | `web/ClientIpResolverTest` | XFF 可信跳数、伪造前缀与多级代理 | 4 |
| scaffold-security | `password/PasswordPolicyTest` | 密码策略（长度/复杂度/弱口令库） | 8 |
| scaffold-framework | `config/center/ConfigCenterServiceTest` | 配置中心前缀白名单、敏感值脱敏与空白名单 fail-closed | 1 |
| scaffold-extension | `ExtensionRegistryTest` | 扩展注册去重、注销、排序与 `@Extension` Bean 收集 | 3 |
| scaffold-extension | `PluginManagerTest` | 插件加载/重复拒绝/失败回滚/卸载后可重载 | 4 |
| scaffold-codegen | `ai/port/CloudLlmProviderTest` | 云大模型响应解析/JSON 提取/类型归一/501 语义 | 8 |
| scaffold-codegen | `ai/service/AiScaffoldServiceFallbackTest` | 编排降级语义（回退/501 不静默/无云 Bean） | 5 |
| pc-admin-vue3-vite | `src/api/__tests__/realtimePolicy.test.js` | 实时通道策略（连接/退避/恢复） | 9 |
| pc-admin-vue3-vite | `src/utils/__tests__/tree.test.js` | flattenTree/collectSubtreeIds（缩进/成环守卫/自定义键） | 9 |
| pc-admin-vue3-vite | `src/utils/__tests__/formSchema.test.js` | 表单 Schema（默认值/条件可见性/校验规则/离线校验） | 14 |

## 3. 第二批（1.2.0，按优先级）

当前基线：后端 68 例（common 39 / security 8 / codegen 13 / framework 1 / extension 7），
前端 46 例（7 个测试文件：realtimePolicy 9 / tree 9 / formSchema 14 / routeAccess 4 /
connectivity 4 / csv 3 / httpError 3），合计 114 例。
下一阶段优先补齐：

1. **scaffold-security**：TokenService（签发/刷新/吊销轮换）、数据权限 SQL 织入、限流器、
   OAuth2 回调、在线会话管理——安全核心，优先级最高。
2. **scaffold-common**：幂等（IdempotentStore）、审计（AuditRecorder）、导入导出（Importer/Exporter）、
   树构建（TreeBuilder）、租户上下文（TenantContext）。
3. **scaffold-system**：用户/角色/菜单/接口资源服务主链路（内存 H2 或 Mock Mapper）；
   登录失败锁定、角色/菜单、任务 DAG 状态机等需要数据库语义的场景优先补 H2 集成测试。

## 4. 执行方式

- 后端：`mvn -B -Pcoverage verify`（显式激活 jacoco profile，否则 verify 不生成报告）；报告位于 `target/site/jacoco/`。
- CI：`.github/workflows/ci.yml` 的 backend job 显式带 `-Pcoverage`，`coverage-gate` job 下载并解析全部 JaCoCo XML，按 §1 聚合阈值阻断；单个模块低于起步线时打印 WARN 模块清单。
- 收紧阈值或引入逐模块硬阈值时，同步修改 `ci.yml` 内 `MIN_INSTRUCTION / MIN_BRANCH`（及校验逻辑）并更新本表。
