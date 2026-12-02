# 测试覆盖重建计划（TEST-COVERAGE-PLAN）

> 状态：重建立项（V1.1.0）。V1.0.9 提交 `c9d248e` 删除了后端 929+ 测试，本计划分批恢复
> 关键模块覆盖，并按阶段收紧 JaCoCo 阈值。CI 覆盖率门禁以本计划口径为准。

## 1. 目标与阈值演进

| 阶段 | INSTRUCTION | BRANCH | 生效版本 | 说明 |
|------|-------------|--------|----------|------|
| 起步线 | ≥ 0.10 | ≥ 0.05 | 1.1.0 | 仅防「零测试」回退（CI coverage-gate 已按此阻断） |
| 第二批 | ≥ 0.40 | ≥ 0.30 | 1.2.0 | common/security 全量 + system 主链路 |
| 目标线 | ≥ 0.70 | ≥ 0.60 | 1.3.0 | 业务模块主链路全覆盖 |

## 2. 已恢复（1.1.0）

| 模块 | 测试类 | 覆盖目标 | 用例数 |
|------|--------|----------|--------|
| scaffold-common | `api/ResultTest` | 统一响应封装 ok/fail/分页 | 6 |
| scaffold-common | `sensitive/SensitiveMaskerTest` | 手机号/身份证/邮箱/姓名脱敏与边界 | 12 |
| scaffold-common | `resilience/CircuitBreakerTest` | 熔断状态机（CLOSED→OPEN→HALF_OPEN→CLOSED）、半开探针 | 7 |
| scaffold-security | `password/PasswordPolicyTest` | 密码策略（长度/复杂度/弱口令库） | 8 |
| scaffold-codegen | `ai/port/CloudLlmProviderTest` | 云大模型响应解析/JSON 提取/类型归一/501 语义 | 8 |
| scaffold-codegen | `ai/service/AiScaffoldServiceFallbackTest` | 编排降级语义（回退/501 不静默/无云 Bean） | 5 |
| pc-admin-vue3-vite | `src/api/__tests__/realtimePolicy.test.js` | 实时通道策略（连接/退避/恢复） | 9 |
| pc-admin-vue3-vite | `src/utils/__tests__/tree.test.js` | flattenTree/collectSubtreeIds（缩进/成环守卫/自定义键） | 9 |
| pc-admin-vue3-vite | `src/utils/__tests__/formSchema.test.js` | 表单 Schema（默认值/条件可见性/校验规则/离线校验） | 13 |

## 3. 第二批（1.2.0，按优先级）

1. **scaffold-security**：TokenService（签发/刷新/吊销轮换）、数据权限 SQL 织入、限流器、
   OAuth2 回调、在线会话管理——安全核心，优先级最高。
   - 进展（1.2.0 第一批）：`TokenVersionRulesTest`（5 例：claim 归一/版本失效 >= 语义/历史 token 兼容）、
     `SessionLimitRulesTest`（7 例：上限判定/淘汰顺序/tie-break/不变量）、
     `DataScopeResultTest`（5 例：fail-closed 兜底/不可变集合）、
     `RateLimiterTest`（5 例：固定窗口/窗口重置/并发上限/fail-closed）。
   - 进展（2026-12-01）：`RefreshTokenServiceLifecycleTest`（14 例，FakeMapper 假持久层）——
     签发（SHA-256 哈希落库不存明文 / UA 截断 500 / TTL 精确生效）、校验（有效刷新 last_used_at /
     已吊销连带家族 / 过期不连带 / 未知令牌）、轮换（历史数据无 familyId 兼容签发 / 过期拒绝不占用）、
     吊销（登出 LOGOUT / 会话 / 客户端 / 空设备回落全量并返回 -1）、会话挤占（最早登录淘汰
     交由 SessionLimitRules 纯函数裁决）。至此计划中「TokenService 签发/刷新/吊销轮换」项收口。
2. **scaffold-common**：幂等（IdempotentStore）、审计（AuditRecorder）、导入导出（Importer/Exporter）、
   树构建（TreeBuilder）、租户上下文（TenantContext）。
   - 进展（1.1.0）：`TreeBuilderTest` 已落地（6 例：层级/保序/森林升根/成环守卫/空输入/孤儿忽略）。
   - 进展（1.2.0 第一批）：`IdempotencyRecordRulesTest`（6 例：容错查询归一/时间窗收敛/过期判定）、
     `TenantContextTest`（9 例：严格模式/嵌套恢复/旁路语义/线程隔离）。
3. **scaffold-system**：用户/角色/菜单/接口资源服务主链路（内存 H2 或 Mock Mapper）。
   - 进展（1.1.0）：`JavaTypeMapperTest` 已落地（11 例：全类型矩阵/tinyint(1)/大小写归一/
     needsImport/toJavaField/toClassName 前缀剥离）。
   - 进展（1.2.0 收尾批）：`MenuTypeRulesTest`（4 例：全名/单字母双字面量兼容）、
     `PostRulesTest`（6 例：编码校验/岗位集合去重与上限）、
     `FileValidatorTest`（4 例：扩展名白名单/图片与PDF魔数）、
     `FileDedupRulesTest`（5 例：SHA-256/哈希格式/删除引用计数）。
    - 修复：`PostRules` 编码正则原拒绝中文，与注释「总经理-001 合法」及调用方预期不符，
      已扩充白名单支持 CJK 统一表意文字（行为修正，测试锁定）。
   - 进展（2026-12-01）：`UserServiceCreateChainTest`（7 例，mockStatic(SqlWriters)）——
     用户创建主链路：预校验顺序（用户名查重先于插入且失败不落库 / 角色部门绑定必填先于密码策略 /
     弱口令拒绝先于实体存在性 / 角色实体缺失 fail-fast / 手机占用可读 409）、数据库唯一键
     DataIntegrityViolation 冲突回查映射回「用户名已存在」且不写密码历史、创建成功全链
     （哈希落库非明文 / password_expired=1 首登强改密 / 初始口令入历史 / 岗位可选兼任透传）。
   - 进展（2026-12-01 第二批收口）：`RoleServiceChainTest`（8 例）、`MenuServiceChainTest`
     （11 例）、`ApiResourceServiceChainTest`（7 例）——角色绑定二义契约（null=不改动 /
     空集合=清空）与令牌失效联动、删除级联清理顺序（含 CUSTOM 数据权限机构关联）、
     菜单防环校验与 version/tenant_id 保护、用户动态菜单树（过滤 + 祖先链补全 + 确定性
     排序）、接口资源扫描同步契约（三字段同步、人工字段保护、SUPER_ADMIN 幂等授权）。
     至此第 3 项（用户/角色/菜单/接口资源服务主链路）全部收口。
   - 进展（2026-12-01 第二批收口）：`OAuth2AuthorizeEndpointTest`（11 例）、
     `OAuth2ConsentEndpointTest`（8 例）、`OnlineSessionFilterTest`（8 例）、
     `UserDisabledSessionRevokerTest`（3 例）、`LoginRestrictionAutoReleaseTest`（5 例）
     ——授权端点协议校验顺序与 consent 分流（RS256 consent_token 签发/解码断言）、
     同意端点签名校验与跨用户防护（subject 不匹配拒绝）、强制下线过滤器下一请求即 401、
     fail-open 立场（无会话行/查询异常放行）、心跳节流、禁用事件全量踢下线与异常自愈、
     登录限制到期自动解除（定时任务 + 启动补偿）。至此第 1 项（TokenService / 数据权限 /
     限流器 / OAuth2 回调 / 在线会话）全部收口。

> 第二批累计新增 61 例纯单元测试（12 个测试类），后端累计 138 例全绿。集成测试采用「纯单测 + 内存 fake」
> 形态（Q4 决策，零新增依赖）；JaCoCo 插件离线不可用，CI 阈值维持起步线 0.10/0.05（Q3 决策）。
> T1 已收口：`SessionCleanupRulesTest`（会话空闲回收）已落地于
> `scaffold-security/src/test/.../token/rules/`（计划文档此前滞后，2026-11-30 核实修正）。

## 3.5 目标线推进（E6，1.3.0 预研）

JaCoCo 插件在离线仓库中不可用（`-Pcoverage` 因 `jacoco-maven-plugin:0.8.12` 未缓存而失败），
因此 1.3.0 的 INSTRUCTION≥0.70 / BRANCH≥0.60 目标线**暂无法用真实覆盖率度量**。
在 Q4「纯单测 + 内存 fake」口径下，以「关键业务链路纯逻辑测试覆盖」作为可落地的替代指标。

**E7 批次（2026-12-01，workflow 业务链路）**：`ApprovalActionServiceTest`（16 例——
发起 PUBLISHED 守门含空数据兜底与门面自行守门、TRANSFER 语义拦截、参数前置校验与
委托编排）与 `WorkflowMonitorServiceTest`（13 例——定义挂起/激活幂等守卫、催办守卫链
404/409/429 与推送+落库同事务、统计五计数器装配、超期任务视图映射含扩展缺失降级）。
后端累计 1358 例全绿。

**E8 批次（2026-12-01，workbench 业务链路）**：`ReportStatsTest`（6 例——分布分桶
NULL 桶优先的历史缺陷锁定、P95 最近秩、小时/日期连续补零序列）、
`ReportCsvWriterSheetsTest`（10 例——CSV 多段结构与统计/使用视角标签口径、明细缺失
key 归一空串、BOM+CRLF 字节、多 Sheet 模型与 CSV 同源同口径）、`WorkbenchServiceTest`
（2 例——周期型真实环比 vs 快照型恒持平、未登录待办为零且不查任务表）。
后端累计 1376 例全绿。

**E9 批次（2026-12-01，monitor 告警收件箱链路）**：`AlertReceiverServiceTest`（8 例——
webhook 入箱映射与事件发布、null 元素防御、环形裁剪与容量下限钳 1、合成告警共用
收件箱/事件流、清空窗口语义、快照副本）与 `AlertInboxServiceTest`（5 例——状态/
severity 筛选与 limit 按容量钳制、汇总含 unknown 桶且总数=各桶之和、清空委托）。
后端累计 1389 例全绿。

**E10 批次（2026-12-02，im 会话主链路）**：`ImConversationServiceChainTest`（12 例——
创建校验四类拒绝与顺序、P2P 不落标题、创建者去重并入且 OWNER 入会、群成员增删
（唯一键复活 deleted=1 行 / 群主不可移除 / 逻辑删除移除）、群主退出按成员行 id 升序
交接最早成员（memberRole 与 ownerId 同步）、最后一名成员退群整体逻辑删除、删除仅
群主且级联成员与消息）。后端累计 1392 例全绿。口径修正：HEAD 基线复跑实测为 1380 例
（surefire 模块汇总），此前批次所记 1389 系统计口径偏差；自本批起累计数以实测为准。

**E11 批次（2026-12-02，job DAG 调度编排链路）**：`JobDagServiceChainTest`（13 例——
成功事件驱动幂等即时触发（仅 WAITING 且就绪者）、悬空上游视为已满足、手动触发返回
实际触发数、调度不可用降级、CRON/SIMPLE/ONE_TIME 三种注册分支、SIMPLE 间隔非法与
未知触发类型拒绝、删除守卫、WAITING 精确写、下游查询委托、就绪判定（缺失任务 /
无依赖 / COMPLETED 或 success_runs>0）、依赖编辑校验（自依赖/不存在/环）与无环、
空依赖放行）。后端累计 1405 例全绿。

**E12 批次（2026-12-02，N+1 检测链路与就绪探针）**：`NPlusOneDetectionChainTest`
（11 例——同构指纹归一化、跨阈值仅越限一次、阈值钳 2、请求级 reset、监听器越限点
登记与 fail 模式阻断、登记失败旁路、过滤器先清理再放行、留存环形淘汰/倒序检索/
防御性登记/清空保累计）与 `NPlusOneServiceTest`（4 例——limit 校验、倒序视图映射、
状态装配、清空留列表保累计）、`ReadinessServiceTest`（2 例——UP/DOWN 判定与
details 口径，只看数据库）。后端累计 1422 例全绿。至此 E 口径候选业务主链路全部
收口，后续批次转向环境受限项或按需补强。

**E13 批次（2026-12-02，cms 文章主链路）**：`CmsArticleServiceChainTest`（15 例——
创建默认 DRAFT 与作者回落、直接 PUBLISHED 创建补登发布时间并广播事件、未来排期归
SCHEDULED、栏目两类拒绝、更新前版本快照（C4）与置空列显式声明、发布/下线幂等、
重新发布清下线时间与排期、浏览计数失败不阻塞、定时发布逐条容错、批量移动/排序/
恢复归一去重与缺失跳过、悬挂栏目守卫、purge 级联物理清理）。后端累计 1437 例全绿。
（口径修正：E13 初稿「cms 模块零测试」表述失实——该模块此前已有规则层与树构建/
状态校验/浏览计数口径的局部测试，E14 批次核实修正。）

**E14 批次（2026-12-02，cms 栏目守卫与版本/预览令牌）**：`CmsCategoryServiceChainTest`
（5 例——编码唯一更新排除自身、父栏目存在性、缺省归一、删除守卫文案与放行）、
`CmsArticleVersionServiceChainTest`（7 例——快照去重、版本号 max+1、回滚三类拒绝、
写回显式清排期、OFFLINE 目标保留 offline_at、回滚固化新版本）与
`CmsPreviewTokenServiceChainTest`（6 例——令牌生成 32 位十六进制与 TTL 缺省、统一
404 校验不泄露有效性）。**测试驱动修复**：`CmsPreviewTokenRules.expiryAfter` 参数
`int → Integer`（控制器省略 ttlHours 时拆箱 NPE → 500，null 回落默认 24h）。
后端累计 1455 例全绿。cms 模块主链路至此收口。

**E15 批次（2026-12-02，codegen 生成主链路）**：`TableSchemaServiceTest`（4 例——
空白表名不触库、表缺失返回 null、字段元信息映射（tinyint(1)→Boolean/主键/自增/
驼峰字段/表名推导类名）、业务表清单）与 `CodeGenServiceTest`（4 例——404/400 守卫、
预览清单后端六层恒定 + 前端两文件受 withFrontend 控制、功能名/作者缺省回落、zip
entry 与预览一一对应且内容一致、zip 文件名含裁剪表名）。后端累计 1463 例全绿。
codegen 服务层至此收口。

**E16 批次（2026-12-02，workflow 实例治理与审批门户）**：
`WorkflowInstanceAdminServiceChainTest`（7 例——重新指派四类守卫与逐任务改派/扩展表
回写/REASSIGN 审计、事务提交后推送（回滚不误推）、挂起/恢复幂等拒绝与审计、迁移
三类守卫与回写/MIGRATE 审计）与 `ApprovalPortalServiceTest`（3 例——PUBLISHED 过滤、
四口径统计聚合、直通委托）。后端累计 1473 例全绿。workflow 模块服务级覆盖至此收口。

**E17 批次（2026-12-02，realtime 实时推送主链路）**：`RealtimePushServiceChainTest`
（9 例——网关未启用降级 0、序列化失败放弃且不触达网关查找（verify getIfAvailable
never）、定向推送 DELIVERED 计 1 与 Envelope 契约断言（key=String.valueOf(userId)/
DATA/SEQ_UNASSIGNED/traceId 空串/payload JSON）、非 DELIVERED（NOT_LOCAL/
SESSION_CLOSED）不计、批量混合结果仅计 DELIVERED 且逐用户 key 顺序断言、空集合 0、
广播单次 broadcast 调用 + key="broadcast" + 逐连接计数）。后端累计 1482 例全绿。

**E18 批次（2026-12-02，system 导入中心运行时）**：`ImportCenterServiceTest`
（15 例——模板查找 404、上传守卫五类 400 且零落库、逐行独立语义（校验失败不落库/
RuntimeException 前缀/BusinessException 原文/FailedRow 原始值）、dryRun 只校验、
全空行跳过、错误明细上限与真实失败计数分离、多段 CSV 拒收、工作表名大小写无关匹配
与逐段统计）。**测试驱动修复**：`importMultiSegment` 半截导入缺陷——原实现按段顺序
落库，后续段缺失工作表/表头不符时前段已落库，与「缺失工作表或表头不符即整体拒绝」
契约矛盾；修复为先预检全部段再统一落库，新增 2 例锁定拒绝后零落库。后端累计
1497 例全绿。

**E19 批次（2026-12-02，system 公告服务状态机）**：`AnnouncementServiceTest`
（16 例——状态机三类 409 守卫、创建 DRAFT 初始语义与发布人上下文、三入口有效期
校验 400 且零写库、编辑覆盖语义（null 不清空/生效期无条件覆盖）、发布编排
（orKeep 保留原值/offlineAt 显式置空/受众快照=活跃用户数）、下线/置顶/逻辑删除/
404、浏览计数 +1、list effective 可见性映射与排序白名单、offlineExpired 自动下线）。
后端累计 1513 例全绿。announcement 模块服务级覆盖至此收口。

**E20 批次（2026-12-02，workflow 设计主链路）**：`WorkflowDesignServiceChainTest`
（15 例——草稿骨架默认值与幂等创建、状态机守卫（已发布保存 400/草稿取消发布 400/
404）、删除墓碑 key 改名含 128 列宽截断、发布链路（validateConfig 预检 → 真实 BPMN
编译 → 引擎部署 → 版本递增与部署元数据回写、损坏 JSON 400 不触达部署）、发起变量
构建（表单合并/APPROVAL assignees+threshold(ANY/ALL/RATIO)+rejected/CC 仅 assignees/
空受让人 400）。后端累计 1528 例全绿。workflow 设计服务覆盖至此收口（KeyConflict
并发路径与主链路互补）。

**E21 批次（2026-12-02，system 通知聚合摘要）**：`NotificationDigestServiceTest`
（16 例——shouldDigest 预检矩阵（开关/类型白名单/广播/WEBHOOK/EMAIL·SMS 目标形态）、
enqueue 合并写入（新行默认值/现存行计数与条目合并/达阈值刷新/maxItems 保留最近/
空条目只计数/接收人去重）、EMAIL·SMS 全映射才聚合（外部地址整体放弃零写库）、
findDue 透传、buildDigestMessage 渠道差异化构造（IN_APP 模板渲染/EMAIL·SMS 地址现查/
缺失与防御 null/损坏 items_json 容错）、delete 物理删除）。后端累计 1544 例全绿。

本批新增 5 测试类 / 29 例（后端累计 253 例全绿）：

| 测试类 | 覆盖链路 | 用例数 |
|---|---|---|
| `OAuth2TokenRulesTest` | OAuth2 令牌端点：PKCE S256 已知向量、方法白名单/长度/字符集、三种 grant 形态、响应体拼装 | 6 |
| `NotificationPreferenceRulesTest` | 通知偏好：渠道/类型归一、sys_user 总开关映射、两级生效判定、接收者/地址过滤、16 格矩阵 | 6 |
| `FormSchemaRulesTest` | 表单 Schema：类型/目标归一、版本/字段/options/长度属性校验、字段数上限 | 10 |
| `TenantIsolationAuditRulesTest` | 租户隔离存量自检：空列表/全通过/违规聚合/检查失败置顶 | 4 |
| `AuditRetentionRulesTest` | 审计留存：清理禁用、cutoff 时间窗、过期与 null 安全 | 3 |

**测试驱动的缺陷修复**（测试先失败、定位为生产代码错误后修复）：

- `TenantIsolationAuditRules.audit` / `topOffenders`：比较器用 `Long.MAX_VALUE` 标记「检查失败」(−1)，
  在升序排序中反被排到末尾，与「检查失败置顶」注释及运维优先处置诉求相反；改为 `Long.MIN_VALUE`。
- `FormSchemaRules.validateSchema`：可选字段 `title` 缺省时 `obj.path("title")` 返回 `MissingNode`，
  被误判为「title 必须为字符串」，导致合法 Schema（无 title）被拒绝；补 `!isMissingNode()` 守卫。

> 仍需人工确认：覆盖率数字本身（待 JaCoCo 插件进入离线仓库或 CI 联网后按 §1 收紧阈值）；
> 本批不擅自修改 CI 阈值，避免无度量依据的门禁收紧。

## 4. 执行方式

- 后端：`mvn -B verify`（根 POM 已绑定 surefire + jacoco）；报告位于 `target/site/jacoco/`。
- CI：`.github/workflows/ci.yml` 的 `coverage-gate` job 解析 JaCoCo XML 并按 §1 阈值阻断。
- 收紧阈值时同步修改 `ci.yml` 内 `MIN_INSTRUCTION / MIN_BRANCH` 并更新本表。
