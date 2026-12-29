# 功能通用性评估与待确认清单

> **性质**：只读分析产物。仅呈现「是否符合万能基础框架定位」的评估结论、不符合原因、偏离程度、
> 当前实现位置与影响范围，**不包含任何移除建议、改造方案或优先级排序**，供人工逐项确认。
> **分析基线**：工作区 `HEAD`（`874cd9e1`），覆盖 15 个后端 Maven 模块、
> `pc-admin-vue3-vite` 前端与 `scaffold-admin/src/main/resources/db/init/` 初始化脚本。

## 1. 评估依据（取自仓库自身设计文档）

依据 `docs/FRAMEWORK-DESIGN.md` §1、`docs/ARCHITECTURE.md` §1/§4、`docs/MODULES.md`「依赖方向铁律」：

| 原则 | 含义 |
|---|---|
| G1 通用基础能力优先 | 框架应提供认证、授权、配置、日志、异常、分页、幂等、审计、租户、扩展等跨业务能力，不预置具体业务域 |
| G2 模块边界与依赖无环 | 特性模块间不直连 Service/业务表，经 `common` 的 Port 防腐层或领域事件协作；`common`/`framework` 不含业务语义 |
| G3 技术栈中立可替换 | 消息中间件、工作流引擎、调度器、协议编解码、追踪后端等应以 Port/SPI 隔离，避免强绑定具体实现 |
| G4 可选、按需加载、不侵入核心 | 非通用能力须默认关闭且不侵入核心链路（如全局异常处理、Web 装配、初始化种子） |
| G5 最小核心、易二次开发 | 脚手架应保持精简可裁剪，避免携带完整产品化 UI、演示数据与大体积业务种子 |

**偏离程度口径**：
- **高**：具体业务领域/产品功能、强绑定特定引擎或私有协议、或违反 G2 的跨域耦合；显著超出通用基础框架边界。
- **中**：通用能力之上的场景增强、运营治理或多渠道集成；带明确产品假设，已构成裁剪负担。
- **低**：轻量探针、演示处理器或登录安全策略增强；默认关闭或体量小，对核心链路影响有限。

## 2. 总体评估结果

**符合通用基础框架定位的能力**（不进入待确认清单）：
`common` 的 `Result`/`ErrorCode`/`GlobalExceptionHandler`（通用分支）、i18n、审计切面、`IdempotencyService`、
`SensitiveMasker`、`TenantContext`/`TenantResolver`、`EventPublisher`、插件 SPI、`mybatis.dsl`、导入导出、
`TreeBuilder`/`CircuitBreaker`；`scaffold-extension` 的插件扫描/隔离加载/SHA-256/生命周期事件；
`framework` 的 Spring 装配、数据源路由、缓存、Web/OpenAPI 配置；`security` 的 JWT/OAuth2/刷新令牌/
Token 版本、RBAC、数据权限与列权限、密码策略与锁定、限流、在线会话；`system` 的
`user`/`role`/`menu`/`org`/`post`/`dict`/`config`/`apiresource`/`audit`/`log`/`export`/`importer`/
`profile`/`online`/`password`/`token`/`bootstrap`/`maskstrategy`；`security` 的 `secret` 密钥源 SPI
（Local / Vault KV v2，默认本地实现）；`codegen` 的 CRUD 骨架生成；`monitor` 的
`health`/`livez`/`readyz`/基础指标/运行时采样/N+1 与慢查询检测；`admin` 的唯一启动入口与 JSON 日志编码。

> 工作区未提交改动 `pc-admin-vue3-vite/src/utils/routeAccess.js`、`src/store/auth.js`、
> `src/router/index.js`（菜单加载状态与路由范围鉴权 fail-closed）属于通用权限能力，不计入待确认清单。

**待确认清单共 32 项**：偏离程度 **高 12 项 / 中 15 项 / 低 5 项**。
按功能模块分为 A–E 五类；其中 D 类为「核心层实现耦合视角」，与 A–C 类功能存在同一功能的不同切面，
并非独立新增功能，统计时按实现位置分别列示以免遗漏耦合点。

---

## 3. 待确认清单（按功能模块分类）

### A. 具体业务领域功能（9 项）

| 编号 | 功能 | 偏离度 | 不符合原因（对照原则） | 当前实现位置 | 影响范围 |
|---|---|---|---|---|---|
| S01 | CMS 栏目树与文章发布/下线 | **高** | G1/G5：预置内容管理业务域与文章生命周期，非跨业务基础能力 | `scaffold-cms/src/main/java/com/acme/scaffold/cms/{article,category,support}/`；REST `/api/cms/article`、`/api/cms/category` | 独立模块 `scaffold-cms`；表 `cms_category`、`cms_article`；前端 `api/cms.js`、`views/cms/{ArticleView,CategoryView}.vue`；`db/init/dml.sql` V74 菜单 9301–9303 |
| S02 | IM 会话/成员/消息与已读回执 | **高** | G1：完整即时通讯业务模型与会话语义，属垂直应用而非框架底座 | `scaffold-im/src/main/java/com/acme/scaffold/im/{conversation,message,support}/`；REST `/api/im/conversation`、`/api/im/message` | 独立模块 `scaffold-im`；表 `im_conversation`、`im_conversation_member`、`im_message`；`common/event/domain/ImMessageSentEvent.java`；`scaffold-realtime/listener/ImMessagePushListener.java`；前端 `api/im.js`、`views/im/*`；DML V75 菜单 9401–9403 |
| S03 | Flowable 工作流引擎、审批门户与内置请假/报销流程 | **高** | G1/G3：强绑定 Flowable 7.1.0，且内置具体审批业务样板（leaveApproval/expense）与管理员治理 | `scaffold-workflow/src/main/java/com/acme/scaffold/workflow/{definition,engine,instance,task,admin,approval,monitor,support}/`；`BuiltinWorkflowSeeder.java`；父 POM `flowable.version`；REST `/api/workflow/*`、`/api/approval/*` | 独立模块 `scaffold-workflow`；表 `wf_definition_ext`、`wf_node_config`、`wf_instance_ext`、`wf_task_ext`、`wf_approval_record`、`wf_workflow_design`；前端 `api/{workflow,approval,approvalActions}.js`、`views/{workflow,approval}/*`；DML V18/V49/V73/V76 |
| S04 | 低代码动态表单（定义/渲染/提交管理） | **高** | G1/G5：源码标注「V47 低代码表单试点 / M22 spike」，属产品化低代码子系统 | `scaffold-system/src/main/java/com/acme/scaffold/system/form/`（17 文件，含 `FormSchemaRules`、`FormRenderController`）；REST `/api/system/forms`、`/form-definitions`、`/form-submissions` | `scaffold-system`；表 `sys_form_definition`、`sys_form_submission`；前端 `components/FormDesigner.vue`、`components/DynamicForm.vue`、`views/system/{FormPilot,FormDefinition,FormSubmissionManage}View.vue`、`api/{formDefinition,formSubmission}.js`；DML V47/V62/V67 |
| S05 | 工作台/报表分析/看板模板与跨业务聚合 | **高** | G1/G2/G5：面向具体运营指标的报表与看板产品；`WorkbenchService`/`ReportService` 直接 SQL 读取其他业务域表；另含 M27「运营总览大屏」（租户/用户/登录/通知趋势与逐小时下钻），`DashboardController` 标注 `@TenantIgnorable` 做平台级跨租户统计 | `scaffold-workbench/src/main/java/com/acme/scaffold/workbench/{overview,report,dashboard}/`（`WorkbenchService.java:32-33`、`ReportService.java:76-78`、`DashboardTemplateService.java`）；`scaffold-system/src/main/java/com/acme/scaffold/system/dashboard/`（`DashboardController.java`、`DashboardService.java`，REST `/api/system/dashboard`） | 独立模块 `scaffold-workbench` + `scaffold-system/dashboard`；表 `sys_dashboard_template`；直读 `WF_INSTANCE_EXT`/`WF_TASK_EXT`/`SYS_JOB_LOG`/`SYS_LOGIN_LOG`/`SYS_OPERATION_LOG`，经 `SystemStatsPort` 聚合计数/趋势/下钻；前端 `api/{workbench,report,dashboard,dashboardTemplate}.js`、`views/{dashboard,report}/*`、`components/{ReportPanel,DrillDrawer}.vue`；DML V19/V32/V78 |
| S06 | 公告发布与站内信（含已读回执） | **中** | G1/G5：面向终端用户的消息内容业务，超出系统级通知基础设施 | `scaffold-system/src/main/java/com/acme/scaffold/system/{announcement,message}/`；`scaffold-job/.../AnnouncementExpiryJob.java`；REST `/api/system/announcements`、`/api/system/messages` | `scaffold-system`、`scaffold-job`；表 `sys_announcement`、`sys_announcement_read`、`sys_message`、`sys_message_receipt`；前端 `api/{announcement,message}.js`、`views/system/{Announcement,StationMessage,Notice}View.vue`（含路由 `/system/notice`、`/system/message`）；DML V40 等 |
| S07 | 通知中心多渠道与用户偏好体系 | **中** | G1/G3/G5：7 渠道（邮件/短信/企微/钉钉/Webhook/WebSocket 等）与免打扰/摘要/退订/模板/发送记录构成完整消息产品 | `scaffold-system/src/main/java/com/acme/scaffold/system/notification/`（45 文件，含 `adapter/{WecomRobotAdapter,DingtalkRobotAdapter,EmailNotificationAdapter,HttpSmsGateway,WebhookNotificationAdapter,...}`）、`{notifymgmt,notifylog,notifypref,notifyquiet,notifydigest,notifysupport,smslog}/`；`common/notification/Channel.java`；父 POM `spring-context-support`/`jakarta.mail-api`/`angus-mail` | `scaffold-system` 及 `common`；表 `sys_notification_template`、`sys_notification_record`、`sys_notification_preference`、`sys_notification_quiet_hours`、`sys_notification_digest`、`sys_sms_record`；`NotificationDigestJob`；前端 `api/notification*.js`、`smsLog.js`、`views/system/{NotificationTemplate,NotificationRecord,SmsLog}View.vue`、`profile/components/Notification*Panel.vue`；DML V41–V46 |
| S08 | 文件秒传去重（SHA-256 内容哈希预检） | **低** | G1：业务型网盘优化特性，非通用文件存储底座必需 | `scaffold-system/src/main/java/com/acme/scaffold/system/file/domain/rule/FileDedupRules.java`、`application/FileService.java`、`api/FileController.java`（`/dedup-check`） | `scaffold-system`；表 `sys_file.content_hash`；前端 `api/file.js`、`views/system/FileManagementView.vue`；DML V50 |
| S09 | 可配置告警规则周期评估 | **中** | G1/G5：面向具体监控指标的阈值规则引擎与通知分发，属运维产品功能 | `scaffold-monitor/src/main/java/com/acme/scaffold/monitor/alert/`（`AlertRuleService`、`AlertRuleScheduler`、`AlertDispatchService`、`rules/AlertRuleRules.java`、`controller/AlertRuleController.java`）；REST `/api/monitoring/alert-rules` | `scaffold-monitor`；表 `sys_alert_rule`；前端 `api/alertRule.js`、`views/monitor/components/AlertRuleTab.vue`；DML V70/V84 |

### B. 特定第三方技术栈与私有协议绑定（5 项）

| 编号 | 功能 | 偏离度 | 不符合原因（对照原则） | 当前实现位置 | 影响范围 |
|---|---|---|---|---|---|
| S10 | Kafka 保序消费者、Topic 分级与毒消息补偿 | **高** | G3/G1：强绑定 Kafka 客户端 3.9.2，注释直引特定「设计稿 §2.3 Topic 分级设计」，非可替换消息 Port | `scaffold-kafka/src/main/java/com/acme/scaffold/kafka/{consumer,gateway,monitor,support}/`（`OrderedKafkaConsumer`、`KafkaBus`、`Topology`、`TopicSpec`、`KafkaGatewayProperties`）；REST `/api/kafka/*`；根 POM `kafka-clients`/`zstd-jni` | 独立模块 `scaffold-kafka`；`application.yml kafka.gateway.*`；前端 `api/kafkaMonitor.js`、`views/monitor/components/KafkaTab.vue`；DML V39 可观测中心菜单 |
| S11 | WebSocket 私有二进制帧协议、重连续传与消息分级 | **高** | G3/G2：自定义 `FrameCodec`/`ControlCodec`/`Varint`、`MsgType`/`Tier`/`Envelope` 位于 `common`，绑定具体网关线格式；并附运维侧手动广播/定向推送 REST 入口 | `scaffold-common/src/main/java/com/acme/scaffold/common/messaging/{codec,domain,bus}/`（11 文件）；`scaffold-realtime/src/main/java/com/acme/scaffold/realtime/gateway/`（`GatewayNode`、`Session`、`RateLimiter`）、`controller/RealtimeController.java`（`/api/realtime`）；`framework/config/web/WebSocketConfig.java` | `common`、`realtime`、`framework`；WS `/ws` + REST `/api/realtime`；前端 `api/realtime.js`（注明「wg 二进制协议」）、`utils/realtimePolicy.js`、`views/system/RealtimeView.vue`；DML V55 |
| S12 | Quartz RAMJobStore 与任务 DAG 依赖编排 | **中** | G3/G1：绑定 Quartz 具体存储与调度实现；DAG 依赖与下游触发属业务编排语义 | `scaffold-job/src/main/java/com/acme/scaffold/job/{config,service,domain,port}/`（`QuartzConfig`、`JobDagService`、`SqlJobDagAdapter`、`JobDagRules`）；根 POM `quartz`；REST `/api/jobs/*` | `scaffold-job`；`sys_job`、`sys_job_log`（DAG 反向依赖索引由 `SqlJobDagAdapter` 从 `sys_job` 加载构建，无独立依赖表）；前端 `api/job.js`、`views/job/JobListView.vue`；DML V59/V1031 |
| S13 | OTLP 自研链路追踪导出与租户维度指标 | **中** | G3/G1：自研 OTLP 序列化/导出实现与租户指标模型，与特定追踪后端假设绑定 | `scaffold-framework/src/main/java/com/acme/scaffold/observability/`（18 文件，`OtlpSpanSerializer`、`OtlpSpanExporter`、`OtlpTracingFilter`、`TenantMetricsService`）；`framework/observability/controller/{ObservabilityController,TenantMetricsController}.java`；REST `/api/observability/*` | `scaffold-framework`、`scaffold-monitor`；`application.yml observability.otlp.*`；前端 `api/{observability,tenantMetrics}.js`、`views/monitor/{ObservabilityCenterView.vue,components/TraceTab.vue,components/TenantMetricsTab.vue}`；DML V39 |
| S14 | Alertmanager Webhook 告警收件箱 | **中** | G3：对接特定 Prometheus/Alertmanager 推送格式，不是通用告警抽象 | `scaffold-monitor/src/main/java/com/acme/scaffold/monitor/alert/`（`AlertPayload`、`AlertInboxEntry`、`AlertReceiverService`、`service/AlertInboxService`）；REST `/api/monitoring/alerts/inbox` | `scaffold-monitor`；进程内有界收件箱窗口（`AlertReceiverService#inbox()`，无独立数据库表；多实例为本地视图）；前端 `api/alertInbox.js`、`views/monitor/components/AlertTab.vue`；DML V39 |

### C. 演示、实验与产品运营特性（8 项）

| 编号 | 功能 | 偏离度 | 不符合原因（对照原则） | 当前实现位置 | 影响范围 |
|---|---|---|---|---|---|
| S15 | 混沌工程故障注入 | **高** | G4/G1：实验/演练特性，且以 `GlobalExceptionHandler` 硬编码路径特判侵入全局异常处理 | `scaffold-framework/src/main/java/com/acme/scaffold/chaos/`（9 文件，`ChaosController`、`ChaosFilter`、`ChaosRegistry`、`ChaosFaultType`）；REST `/api/system/chaos/*`；`common/exception/GlobalExceptionHandler.java:96`；`app.chaos.enabled` | `framework`、`common`；内存态故障表；`application.yml:256`；前端 `api/chaos.js`、`views/chaos/ChaosView.vue`、`router/index.js:480`；DML V80 菜单 1150 |
| S16 | AI 辅助脚手架（启发式 + OpenAI 兼容云端调用） | **高** | G1/G3/G5：具体大模型接入与代码生成产品功能，含云端端点/密钥配置与提示词解析 | `scaffold-codegen/src/main/java/com/acme/scaffold/ai/`（`AiScaffoldController`、`AiScaffoldService`、`HeuristicLlmProvider`、`CloudLlmProvider`、`DdlRenderer`）；REST `/api/ai/scaffold`；`application.yml ai.llm.*` | `scaffold-codegen`；前端 `api/ai.js`、`views/ai/ScaffoldView.vue`；DML V77 菜单 9602 |
| S17 | 微前端宿主与演示子应用 | **高** | G1/G5：前端架构方案与演示便签子应用，非后端通用基础框架职责 | `pc-admin-vue3-vite/src/views/micro/MicroFrontendHost.vue`、`src/micro-apps/notes/index.js`；`router/index.js` `/micro/host` | 仅前端；DML V79 菜单种子（复用 `system:monitor:read` 权限） |
| S18 | 配置中心（local/nacos/apollo 接入） | **中** | G4/G3：外部配置中心对接与热刷新产品特性，且 `GlobalExceptionHandler` 特判其关闭路径 | `scaffold-framework/src/main/java/com/acme/scaffold/config/center/`（7 文件，`ConfigCenterPort`、`LocalConfigCenterAdapter`、`ConfigCenterService`、`ConfigCenterController`）；REST `/api/system/config-center/*`；`GlobalExceptionHandler.java:97`；`app.config-center.enabled` | `framework`、`common`（`ConfigRefreshedEvent`）；`application.yml:248`；前端 `api/configCenter.js`、`views/system/ConfigCenterView.vue`、`router/index.js:489`；DML V80 |
| S19 | 多租户态势/治理/隔离审计运营台 | **中** | G1/G5：租户隔离能力本身属通用底座，但租户概览/数据归位/隔离态势/租户指标属于 SaaS 运营产品界面 | `scaffold-system/src/main/java/com/acme/scaffold/system/tenant/`（22 文件，`TenantOverviewService`、`TenantGovernanceService`、`TenantIsolation*`）；`common/tenant/TenantIsolationRules.java`、`TenantIsolationAuditReport.java`；`framework/observability/TenantMetrics*`；REST `/api/system/tenants*`、`/api/system/tenant-isolation*` | `system`、`common`、`framework`；表 `sys_tenant`、`sys_role_data_scope`、`sys_role_data_scope_org`；前端 `api/{tenant,tenantOverview,tenantGovernance,tenantIsolation,tenantMetrics}.js`、`views/system/{Tenant,TenantGovernanceDialog,TenantIsolation}View.vue`；DML V51/M28 |
| S20 | 多区域数据路由与租户单元映射 | **中** | G1/G3：面向多区域部署的特定分片与路由策略（`TenantGroupRange`/`TenantUnitMapping`），一般系统无需 | `scaffold-framework/src/main/java/com/acme/scaffold/config/multiregion/`（7 文件，`MultiRegionRouter`、`MultiRegionInterceptor`、`TenantGroupRange`、`TenantUnitMapping`）、`config/datasource/RoutingDataSource.java`、`DataSourceSwitchAspect.java`；`app.multiregion.enabled` | `framework`、`common`（`WithDataSource`）；`application.yml` 多区域配置；`db/init/README.md` 多区域部署说明 |
| S21 | 连通性慢探针与顶栏连接状态指示灯 | **低** | G4/G5：`/api/connectivity/slow` 默认 `Thread.sleep(5000)` 人为制造超时用于演示；指示灯属产品 UI | `scaffold-common/src/main/java/com/acme/scaffold/common/controller/ConnectivityController.java`（`/api/connectivity/ping`、`/slow`）；`scaffold-security/config/SecurityConfig.java:72-73` 放行；前端 `api/connectivity.js`、`utils/connectivity.js` | `common`、`security`；前端顶栏指示灯与健康提示；`api-contract.json` 豁免 |
| S22 | 内置演示任务与处理器 | **低** | G5：演示用途的内置 Job/Handler，不构成通用调度能力 | `scaffold-job/src/main/java/com/acme/scaffold/job/handler/{DemoJob,DemoEchoHandler,DemoSysInfoHandler,BuiltinJobTasks}.java` | `scaffold-job`；管理端任务处理器下拉选项 |

### D. 核心层实现耦合点（8 项，与 A–C 为同一功能的不同切面）

| 编号 | 功能/耦合点 | 偏离度 | 不符合原因（对照原则） | 当前实现位置 | 影响范围 |
|---|---|---|---|---|---|
| S23 | `common` 内放置私有消息协议与 Topic 分级模型 | **高** | G2/G3：零依赖的 `common` 被特定网关线格式与「设计稿」Topic 分级污染，任何使用该模块的系统都会被动携带 | `scaffold-common/src/main/java/com/acme/scaffold/common/messaging/{codec,domain,bus}/`；`FrameCodec.java:11`、`Varint.java:6`、`Envelope.java:8`、`Tier.java:4`、`MessageBus.java:7` | `common`（被全部 15 模块传递依赖）；`scaffold-kafka`、`scaffold-realtime` 与前端 `api/realtime.js` 消费 |
| S24 | `workbench` 绕过 Port 直读其他业务域表 | **高** | G2：直接引用 `SqlTables.WF_INSTANCE_EXT`/`WF_TASK_EXT`/`SYS_JOB_LOG`/`SYS_LOGIN_LOG`/`SYS_OPERATION_LOG`，形成特性模块间隐式数据耦合 | `scaffold-workbench/src/main/java/com/acme/scaffold/workbench/overview/application/WorkbenchService.java:32-33,55-72`、`report/application/ReportService.java:76-78,149` | `scaffold-workbench` → `workflow`/`job`/`security`；表结构变更会直接影响报表与工作台查询 |
| S25 | 全局异常处理器硬编码可选特性路由 | **中** | G4：核心 `GlobalExceptionHandler` 对 `/api/system/chaos`、`/api/system/config-center` 做路径字符串特判返回 `FEATURE_DISABLED` | `scaffold-common/src/main/java/com/acme/scaffold/common/exception/GlobalExceptionHandler.java:91-104` | `common`（所有模块共享）；与 `framework` 的两个开关耦合 |
| S26 | `common` 内放置 IM 业务领域事件 | **中** | G2：具体 IM 会话/消息事件定义在跨模块 `common.event.domain`，使通用事件包携带业务语义 | `scaffold-common/src/main/java/com/acme/scaffold/common/event/domain/ImMessageSentEvent.java` | `common`；发布方 `scaffold-im`，订阅方 `scaffold-realtime/listener/ImMessagePushListener.java` |
| S27 | 开放平台 OpenAPI 客户端管理 | **中** | G1/G5：面向第三方开放平台的客户端注册/令牌签发治理，超出内部管理后台底座范围 | `scaffold-system/src/main/java/com/acme/scaffold/system/openapi/`；`common/oauth2/OpenApiClientRules.java`；`security/oauth2/OAuth2ClientDataPort.java`、`OAuth2TokenEndpoint.java`、`OAuth2AuthorizeEndpoint.java`、`OAuth2ConsentEndpoint.java`；REST `/api/system/openapi-clients` | `system`、`security`、`common`；表 `sys_openapi_client`、`sys_oauth2_token`、`sys_oauth2_consent`；前端 `api/openApiClient.js`、`api/oauth2.js`、`api/oauth2Token.js`、`views/system/{OpenApiClient,TokenManager}View.vue`、`views/oauth2/ConsentView.vue`；DML V48/V64/V65/V68 |
| S28 | 调度模块内置跨业务域 Job | **中** | G2：`scaffold-job` 内置任务直接调用 `system` 的公告服务与 `monitor` 的采样服务，形成业务模块直连 | `scaffold-job/src/main/java/com/acme/scaffold/job/handler/{AnnouncementExpiryJob,MonitorSampleJob}.java`、`BuiltinJobTasks.java` | `scaffold-job` → `scaffold-system`、`scaffold-monitor`；表 `sys_announcement`、`sys_monitor_sample` |
| S29 | 初始化脚本内嵌产品化菜单/权限/业务种子 | **中** | G5：`db/init/dml.sql`（基线 V85）包含 13+6 个一级目录及上述全部业务功能的菜单、权限与角色绑定，新库初始化即带入完整产品形态 | `scaffold-admin/src/main/resources/db/init/dml.sql`；`ddl.sql` 对应业务表 | 表 `sys_menu`、`sys_api_resource`、`sys_role_menu`、`sys_role_api` 及全部业务表；`scripts/check-permission.py` 与 `check-api-contract.py` 依赖该种子口径 |
| S30 | 完整运营后台前端 UI | **中** | G5：78 个 `.vue` 视图、40+ 路由、68 个 API 客户端与 13+6 一级菜单目录，构成成品后台而非精简脚手架界面 | `pc-admin-vue3-vite/src/views/`（17 目录 78 视图）、`src/api/`（68 客户端）、`src/router/index.js` | 前端全量构建与 CI（`npm test`/`lint`/`budget`）；`scripts/check-directory.py`、`check-permission.py`、`check-api-contract.py` 校验口径 |

### E. 登录安全策略增强（2 项）

| 编号 | 功能 | 偏离度 | 不符合原因（对照原则） | 当前实现位置 | 影响范围 |
|---|---|---|---|---|---|
| S31 | 算术验证码 | **低** | G1/G5：通用登录场景可选策略，但已作为具体验证码形态内置（算术题），偏产品实现 | `scaffold-security/src/main/java/com/acme/scaffold/security/captcha/{CaptchaController,CaptchaService,ArithmeticRules}.java`；REST `/api/auth/captcha` | `scaffold-security`；`AuthService`、`SecurityConfig`；前端 `api/auth.js`、`views/auth/LoginView.vue` |
| S32 | 请求防重放 nonce 过滤 | **低** | G1：通用 API 安全增强，但以固定 Filter 形态强绑定特定实现与内存/Redis nonce 策略 | `scaffold-security/src/main/java/com/acme/scaffold/security/antireplay/{AntiReplayFilter,ReplayNonceService,ReplayProtectionRules}.java` | `scaffold-security`；过滤器链 `SecurityConfig`；前端无需改动 |

---

## 4. 关联校验说明（仅事实，不含处置意见）

以下门禁与文档口径依赖上述功能，人工确认时需一并知悉其影响范围：
- `java-admin-framework/scripts/gate_lib.py`：`MODULES_EXPECTED` 与 `DEPENDENCY_DAG_WHITELIST` 登记了 15 个模块及依赖边。
- `java-admin-framework/scripts/check-directory.py`：D1 模块白名单、D6 文档索引、D7 门禁脚本齐备。
- `java-admin-framework/scripts/check-permission.py`：菜单权限码 ⊆ Java 权限码（含豁免），直接依赖 `db/init/dml.sql` 种子。
- `java-admin-framework/scripts/check-api-contract.py` / `check-cluster-layout.py`：前后端路由对称与 `system` 36 个子域簇清单。
- 文档：`docs/{ARCHITECTURE,MODULES,DIRECTORY,FRAMEWORK-DESIGN,KEY-FLOWS,USAGE,ROADMAP,EXTENDING,CODE-REVIEW-2026-12}.md` 与根 `CHANGELOG.md`。
