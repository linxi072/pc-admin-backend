# Changelog

本文件记录 pc-admin-backend（java-admin-framework + pc-admin-vue3-vite）的版本演进。
版本号以仓库根 `CHANGELOG.md` 为准，与后端根 POM、前端 package.json 强制一致
（由门禁 `scripts/check-version.py` 守护）。格式参考 Keep a Changelog。

## [Unreleased]

### Added

- 新增 [功能通用性评估与待确认清单](java-admin-framework/docs/FRAMEWORK-SCOPE-AUDIT.md)：
  按 G1–G5 原则逐项评估全部已实现功能，列出 32 项偏离（高 12 / 中 15 / 低 5）的实现位置与影响范围，
  仅呈现分析结果，不含处置建议。
- 新增独立 `scaffold-extension` Maven 模块：承载插件清单扫描、外部 jar 加载/回滚/卸载与生命周期管理；
  扩展契约保留在 `common.plugin`，业务模块只依赖契约，`scaffold-admin` 聚合运行时。
- 插件管理：重复扩展 id 拒绝覆盖、扩展注销 API、加载失败原子回滚（撤销注册/销毁 Bean/关闭类加载器）、
  卸载撤销扩展并可重新加载；补充 `PluginManagerTest`（4 例）与 `ExtensionRegistryTest`（3 例）。
- 补充 common 单测：XLSX 导出非法 XML/emoji、租户请求头越权重放、XFF 可信代理、脱敏嵌套容器/表单/Bearer
  （common 共 39 例）；framework 配置快照白名单与 fail-closed（1 例）；前端表单数值边界修正。
- 新增 [通用系统基础框架设计说明书](java-admin-framework/docs/FRAMEWORK-DESIGN.md)
  （整体架构与请求链路、基础功能实现、扩展机制、四类缺陷修复清单与 15 模块职责总表）、
  [扩展开发指南](java-admin-framework/docs/EXTENDING.md) 与
  [代码库审查与优化建议](java-admin-framework/docs/CODE-REVIEW-2026-12.md)。

### Fixed

- 用户、角色与字典弹窗提交补异步复核：`UserView`/`RoleView`/`DictView` 在异步表单校验返回后
  复核 `saving` 在途锁与 `unmounted`，成功提示移至卸载复核之后；`UserView.ensureRoles`
  串行加载选项每一步 await 后复核卸载状态，避免连点重复提交及销毁后写状态与弹提示
- CMS 文章与栏目写操作补在途锁及卸载复核：`ArticleView` 新增 `acting` 在途锁覆盖发布/下线/删除，
  保存前复核 `submitting`/`unmounted`；`CategoryView.onSubmit` 异步校验返回后复核在途锁，
  成功提示改在 `unmounted` 复核之后，避免连点重复提交及销毁后弹提示
- 审批记录与消息接收者查询有界化：`WorkflowService.records` 倒序取最近 500 条再反转以保持
  时间正序语义；`ImMessageService.send` 接收者读取上限 2000（与会话成员上限一致），
  避免追加型日志表与大群成员在请求路径无界物化
- 个人中心窄列更新与设备列表有界化：`ProfileService` 资料 / 绑定 / 头像 / 偏好写入改走
  `SqlWriters.updateColumns`，避免默认值回退 `token_version` / `failed_login_count` / `tenant_id`；
  `ProfileDeviceService` 活跃会话读取统一有界（上限 500，按 id 倒序）
- 认证与令牌吊销补丁窄列化防凭证版本回退：`UserAccountDataAdapter.updateById`、
  `ProfilePasswordService.changePassword`、`SqlOAuth2TokenRegistry.revoke` 改走
  `SqlWriters.updateColumns`，避免 POJO 默认值把 `token_version` 重置为 1（旧 JWT 复活）、
  覆盖 `failed_login_count` 与 `tenant_id` / `version`
- 公告写操作改窄列更新防状态与计数回退：`AnnouncementService.update/publish/offline/toggleTop`
  改走 `SqlWriters.updateColumns`，仅写业务列并显式清空 `offline_at`，避免 `new SysAnnouncementDO()`
  的默认值把 `PUBLISHED` 置回 `DRAFT`、清零 `is_top` / `view_count` / `read_count` / `audience_count`
  及污染 `tenant_id` / `version`
- 定时任务窄列更新防执行计数清零：`JobExecutor.recordResult` 与 `JobService.update/start/pause`
  改走 `SqlWriters.updateColumns`，仅写调度/结果列，避免 `new SysJobDO()` 默认值回写把
  `total_runs` / `success_runs` / `failure_runs` 确定性清零及污染 `status` / `tenant_id` / `version`
- 公告已读反连接租户隔离：`AnnouncementReadService.myUnreadConditions` / `unreadUserIds` 的
  `NOT EXISTS` 子查询补齐表名限定的 `tenant_id` 条件，避免跨租户回执串扰（复用
  `TenantEnforcement` 开关口径，关闭时保持兼容）
- 审计链路查询有界化：`AuditLogService.findByTraceId` 改用 `fetchListBounded`（上限 500，
  按发生时间正序），防止异常复用 traceId 时无界拉取审计日志造成堆压力
- 栏目更新改用窄列写入：`CmsCategoryService.update` 通过 `SqlWriters.updateColumns` 仅更新
  业务列并显式置空 `parent_id`，避免整行旧快照覆盖乐观锁 `version` 及并发变更
- IM 成员复活与群主交接窄列化并限制成员读取：`reviveOrReject` / `quitConversation` 改走
  `SqlWriters.updateColumns`，避免整行旧快照回退 `last_read_message_id` 已读游标与 `version`；
  成员列表统一有界读取（上限 2000），群主交接取最早剩余成员改为 `LIMIT 1` 避免大群全量物化
- 用户更新与重置密码窄列化防并发回退：新增 `SqlWriters.updateColumns` 仅写入显式列并刷新
  `updated_at`；`UserService.update` / `resetPassword` 改走窄列更新，避免整行旧快照覆盖并发
  抬高的 `token_version`（旧令牌复活）与 `failed_login_count` / `version`
- IM 消息撤回确认守卫：`ImConversationView.onRecall` 在确认弹窗前后复核 `unmounted` 与
  `recalling` 在途锁，防止重复撤回及组件销毁后继续发请求与弹提示
- 顶栏、授权页与登录页异步守卫补齐：`Topbar` 公告加载/详情/登出补 `disposed` 复核与 `loggingOut`
  / `openingDetail` 在途锁；`ConsentView` 与 `LoginView` 补 `unmounted` 标志，避免组件卸载后
  旧响应仍弹提示、写状态或重复发起授权 / 登出 / 改密 / 登录请求
- 前端加载态卡死修复：`NotificationTemplateView.closePreview` 在关闭预览弹窗时无条件复位
  `previewing`，避免渲染请求代次失效后按钮永久 loading；`OnlineUserView.load` 由最后一次请求
  统一复位 `loading`，避免手动查询在途时被自动刷新的静默请求顶掉代次导致表格永久遮罩
- 改密 / 重置凭证版本单调保护：`UserAccountPatch.tokenVersion` 改为「最低目标版本」语义，
  `UserAccountDataAdapter.updateById` 以条件更新 `token_version < ? OR token_version IS NULL` 单调抬高，
  避免基于读取快照计算的绝对版本覆盖并发登出 / 禁用已抬高的版本而复活旧令牌
- DAG 下游悬挂周期自愈：`JobDagPort.findWaiting` 有界读取 WAITING 任务，
  `JobDagService.reconcileReadyWaiting` 按 CAS 补驱动依赖已满足的下游；
  新增 `JobDagReconcileJob` 周期兜底（默认 60s、异常隔离），覆盖事件丢失或有限重试仍失败的场景
- 在线会话业务唯一键与并发登记兜底：`db/init/ddl.sql` 为 `sys_online_session` 内联
  `uk_online_session_tenant_user_device (tenant_id, user_id, device_id)`，新增存量库升级脚本
  `db/upgrade/V1.1.0__online_session_unique_key.sql`（冲突预检 / 可选去重 / 幂等加键）；
  `OnlineUserService.registerSession` 捕获并发重复键后回读胜者行并按 `offline_reason` CAS 刷新
- IM 会话列表有界化与批量查询：`ImConversationService.listMyConversations` 成员行上限 500
  并按 200 分片，会话 / 成员 / 未读数（CASE/SUM 分组下推）/ 最新消息（MAX(id) + 批量回读）
  由「每会话 4 次查询」收敛为分片批量查询；`toView` 抽出共用视图映射，会话详情行为不变
- 单测契约与桩实现对齐：修正 `SqlWritersPageTest`（count 经 `select` 取单行）、
  `SqlLikeAndNotInTest`（反斜杠转义预期）、`DataScopeConditionsTenantTest`（MyBatis `#{binds[n]}` 占位
  与主查询租户作用域）、`CsvExporterTest`（同行单元格前缀）、`AlertInboxRulesTest`（severity 小写归一）、
  `ReplayNonceServiceTest`（LRU 淘汰方向与断言极性）、`CaptchaServiceTest`（错误答案亦消费 token）、
  `WorkflowDesignThresholdTest`（`0.56 × 50 = 28`）、`WorkflowServiceTenantCheckTest`（`List.of` 禁 null）、
  `DataSourceRegistryTest`（仅校验已注册连接池关闭）；同步对齐 `CaptchaService` 文档描述。
  离线反射运行器全量回归从 178/23 提升至 194/7（剩余 7 例均为运行器不支持 `@TempDir` / MDC 绑定）
- 混沌故障 Ant 路径模式校验：`ChaosRegistry.validatePattern` 增加花括号配对检查，
  拒绝 `/api/{id` 这类 `AntPathMatcher` 静默按字面量处理、永不命中预期请求的畸形模式
- 告警评估陈旧快照防护：`AlertRuleService.evaluateRule` 在触发前回查 `store.findById` 复核规则
  启用状态与有效判定配置，阻断采样期间已落库禁用 / 改阈值 / 删除的在途评估误发告警；
  同步修正 `AlertRuleServiceTest` 中「无启用规则不应采样」的调用次数断言
- 后端单测编译与契约对齐：修复 `scaffold-common`、`scaffold-realtime`、`scaffold-security`、
  `scaffold-system`、`scaffold-admin` 中 12 个测试文件与现行 API 不一致的问题
  （`Result.code()`、`TabularData`、`DynamicStatement.getSql/getBinds`、`RateLimiter` 契约、
  `@DataScope(resourceCode=...)`、`JwtTimestampValidator` 时钟偏移、日志事件 setter 等），
  全框架 `mvn -o test-compile` 16 模块全部通过
- Kafka 投递失败计数编译修复：`OrderedKafkaConsumer` 将 `increment` 从泛型 `BoundedLruMap<K,V>`
  下移至 `deliveryAttempts` 专用的类型安全方法，消除 `int` 无法转换为 `V` 的编译错误
- 表单 Schema 可选 `title` 校验修正：`FormSchemaRules.validateSchema` 先判断键存在再校验类型，
  修复缺失 `title` 被 `MissingNode` 误判为「title 必须为字符串」，导致合法 Schema 下发被拒
- 审计批量写失败降级：`AuditLogService.doInsertBatch` 在批量 INSERT 或单条实体映射失败时
  退化为逐条写入隔离坏数据，避免一条约束冲突导致整个业务事务的合规留痕全部丢失
- 工作流历史列表有界化与委派反查分片：`WorkflowService.myDoneTasks`/`myInstances` 改用
  `fetchListBounded`（上限 500），`loadDelegators` 按 500 分片构造 IN 条件，
  避免长工龄账号一次请求物化数万行或触发超长 SQL
- 工作流催办记录查询下推 LIMIT：`WorkflowMonitorService.lastRemindAt` 改用
  `SqlWriters.fetchTop(..., 1, ...)`，避免为取最新一条而全量物化该任务的催办历史
- IM 未读总数下推 SQL 聚合：`ImMessageService.unreadCount` 有界读取成员行并按 200 分片，
  每片以单条 COUNT + 已读游标 OR 分支聚合求未读，替代「全量成员 + 逐会话 count」的 N+1 放大
- IM 会话删除与创建边界：`ImConversationService.deleteConversationInternal` 改为集合式条件更新，
  不再全量物化成员与消息正文逐行删除；`ConversationCreateRequest.memberIds` 补 `@Size(max = 200)`
  并在服务层同步校验，阻断无界单行 INSERT
- 工作流设计并发发布 CAS：`WorkflowDesignService.publish` 在调用外部引擎部署前以
  `version` 作乐观 CAS 抢占发布代次，再窄列回写发布结果，避免跨实例重复部署与整行覆盖草稿编辑；
  `save`/`unpublish` 同步改为窄列条件更新
- 看板模板浏览计数并发保护：`DashboardTemplateService.update` 改为窄列条件更新，
  不再把读取时的旧 `view_count` 整行回写，避免模板编辑与 `incrementViewCount` 并发时丢失计数
- CMS 文章浏览计数并发保护：`CmsArticleService.update/publish/offline` 改为窄列条件更新，
  不再整行回写读取时的 `view_count` 快照，避免编辑或状态流转覆盖 `incrementViewCount` 的原子自增；
  发布/下线同时补状态条件更新以隔离并发重复流转
- system 模块编译缺陷修复：`FileStorageService` 改用 `LinkOption.NOFOLLOW_LINKS`（`NOFOLLOW_LINKS`
  不属于 `StandardCopyOption`），`NotificationDigestService` 将 `LocalDateTime.plusMillis` 改为
  `plus(1, ChronoUnit.MILLIS)`，`ProfileController` 将 `read` 提升至 `try` 外以便 WebP 头校验使用；
  全框架 `mvn test-compile` 已通过
- 菜单、审批任务与资源管理写操作守卫：`MenuView`、`ApiResourceView` 删除补在途锁与卸载复核，
  `TaskView` 四个审批提交函数补 `unmounted` 屏障与请求载荷快照，
  `MaskStrategyView` 开关/删除/刷新缓存/提交补卸载复核，避免卸载后 toast 残留与重复提交
- 监控与诊断确认操作守卫：`CacheMonitorView`、`ChaosView`、`IdempotencyTab`、
  `NPlusOneTab`、`TraceTab` 的清理/解除/全部清除操作统一补 `unmounted` 卸载复核、
  确认后在途复核与加载锁，避免切走页面后残留成功提示、多余请求及重复提交
- 消息与公告催办按钮加载态修复：`StationMessageView.onRemindUnread` 改用独立 `remindSeq`，
  避免打开回执弹窗推进 `receiptStatsSeq` 后导致 `reminding` 永久卡在 loading；
  `AnnouncementView.onRemindUnread` 的 `finally` 无条件复位 `reminding`（提示仍按目标对象比对）
- 禁用用户会话吊销补偿：`TokenVersionService.currentVersion` 一次查询同时读取 `token_version`
  与 `status`，禁用账号解析为 `DISABLED_VERSION` 哨兵并由 `TokenVersionRules.isValid` 同步拒绝旧凭证，
  不再完全依赖事务提交后异步踢下线事件；`UserDisabledSessionRevoker` 增加 3 次有限重试，
  补纯规则与重试单测
- DAG 下游驱动异常隔离与重试：`JobDagService.onJobSuccess` 逐下游捕获调度异常，
  避免单个下游失败中断其余就绪依赖；`JobExecutor` 对提交后驱动增加 3 次有限重试，
  降低一次性上游成功后下游永久停在 WAITING 的风险，连续失败时输出可操作日志
- 在线会话登记条件更新：`OnlineUserService.registerSession` 更新已有会话时以读取时的
  `offline_reason` 作 CAS 条件并提交 `updated_at`，避免登录短事务与强制下线并发时把
  `OFFLINE` 行复活为 `ONLINE`（不抛异常，保持下线态由 `OnlineSessionFilter` 拦截）
- Vault 密钥引导 fail-fast：`VaultSecretProvider` 区分逻辑键不存在（404/缺值返回 empty）与
  Vault 不可用/鉴权失败/超时（抛 IllegalStateException），`SecretBootstrap` 在 vault 模式下
  校验已解析到真实 `jwt-secret` 否则拒绝启动，避免降级为随机临时密钥导致全站 401 与多实例密钥漂移；补 HTTP 回归单测
- 统计卡环比非有限数护栏：`StatCard` 与 `utils/stat.js` 的 `trendOf` 统一改用
  `Number.isFinite` 判定并校验环比结果有限性，避免上游传入 `Infinity` 时展示 `+Infinity%`
- 会话管理与代码生成守卫：`ConversationView` 补 `unmounted` 屏障、请求代次、写操作参数快照，
  退出/删除加确认前后在途复核，修复卸载后 `load()` 自增代次抵消卸载标记导致的旧响应回写；
  `CodegenView` 为表列表/元数据/预览/下载统一补卸载守卫与代次校验
- 开放平台 scope 校验契约对齐：`OpenApiClientView` 的 scope 解析改为与后端
  `OpenApiClientRules.parseScopes` 同源的逗号/分号/空白分隔与去重计数，
  不再误拦空格或分号分隔、以及含重复项的合法 scope；补纯函数单测
- 站内信一键全部已读限流：`MessageService.markAllRead` 增加 1000 条单次上限与 500 条一批的
  `read_count` CASE 累加，防止大量积压未读时产生无界回执物化、N+1 更新与超长 SQL 语句
- 文件列表导出取数限流：`FileService.listAll` 改用 `fetchListBounded` 下推 `LIMIT maxRows + 1`，
  `FileListExportTask` 传入导出中心配置上限，使超限在物化前即拒绝；共享标记 `IN` 查询按 500 分批，
  防止超长 SQL 报文；补上限透传单测
- OAuth2 活动令牌分页下推：`SqlOAuth2TokenRegistry.listActive` 改用 `SqlWriters.page`
  将 `LIMIT/OFFSET` 下推至 SQL，避免每次翻页全量物化未过期令牌再在堆内存切片
- 在线汇总与登录日志统计下推：`MonitorService.onlineSummary` 活跃会话/在线用户数、
  `LoginLogService.summary` 去重用户数改用 `count(distinct ...)` SQL 聚合，
  不再把全量去重值拉入堆内存再取 `size()`（在线汇总同时被定时采样周期性调用）
- 通知摘要入队跨实例 CAS：`NotificationDigestService.enqueue` 由无条件 `updateById` 改为以
  `id + item_count + last_at` 为条件的乐观更新与有限回读重试，冲突时回读最新行合并本次条目，
  `last_at` 单调前进不回拨刷新器认领标记，消除多实例并发计数/条目丢失；补单调时间戳单测
- 审批目标用户租户归属校验：`WorkflowService` 在发起兜底审批人/主管、转办与委派路径校验目标用户
  是否在当前租户可见（强制隔离开启时生效），阻断把待办派给其他租户用户的越权审批；补纯函数单测
- 表单提交统计下推 SQL 聚合：`FormSubmissionService.stats` 改用两列 `groupBy` 查询并显式追加租户作用域，
  不再把含 `data_json` 的全表记录物化到堆内存；补分组归并与名称映射纯函数单测
- 动态配置读取区分失败与未找到：`ConfigView.onRead` 单独展示 `readError` 错误态，
  不再把 403/500/网络异常统一置为「未找到该配置键」，避免误导排查方向
- 浏览计数失败不虚增本地展示：`ArticleView.openDetail` 与 `DashboardTemplateView.openPreview`
  仅在后端计数请求成功且未卸载时自增 `viewCount`，避免失败或预览关闭后本地展示与后端不一致
- 分页末页删除后页码回退：新增 `clampPage` 纯函数，`FormSubmissionManageView` / `AnnouncementView` /
  `TenantView` 在加载后按总数钳制页码，越界时自动重拉有效页，避免删除末页最后一条后停留在空白页；补纯函数单测
- 报表导出自定义时间范围预校验：`ReportPanel` 查询与导出共用 `customRangeError` 纯函数，
  补齐未选全、起止倒置与超过 366 天跨度校验，与后端 `ReportRange.resolve` 对齐，
  避免导出绕过前端校验后仅显示通用服务端错误；补纯函数单测
- 低代码表单校验契约闭环：`formSchema.js` 对超过 2048 字符的输入不再静默跳过 `pattern` 校验，
  `buildRules` 与 `validateForm` 统一拒绝超长非法输入；`FormDefinitionService.getEnabledByCode`
  补齐注释承诺的下发前 `FormSchemaRules.validate` 复核并逐出非法缓存定义，避免库中遗留非法 Schema
  被渲染面与提交校验消费；补前后端回归单测
- 流程发起基础必填校验：`InstanceView` 将 `processKey/businessType/businessId/title` 纳入
  `missingFields` 统一校验并展示内联错误，与后端 `StartProcessRequest` 的 `@NotBlank` 对齐，
  避免无动态字段时空表单直达后端才报 400
- 监控清空与毒消息操作防重：`AlertTab.onClear` 补确认后在途复核、卸载守卫与空结果提示口径；
  `KafkaTab` 重试/丢弃固定消息快照并在确认后复核统一在途锁，防止状态机并发覆盖与假成功
- 确认弹窗返回后在途复核：`ApiResourceView` 同步与 `IdempotencyRecordView` 清理补入口锁、确认后复核与卸载守卫；
  `CategoryView` 删除在确认后复核在途锁并固定删除目标快照，防止重复写库、重复审计与卸载后提示
- 导入超宽行显式报错：`ImportCenterService` 单段与多段导入均检测数据行列数超过模板表头，
  记为行级失败原因，避免 CSV 未转义逗号或多余单元格被静默丢弃、掩盖列错位；补纯函数单测
- DAG 下游调度失败条件回滚：`JobDagPort` 新增 `rollbackToWaiting`，调度注册失败时仅在
  `status=RUNNING` 且 `scheduler_ref` 仍为本次 `dag-pending-*` 占位时恢复 WAITING 并清空伪引用，
  避免覆盖管理员的暂停/删除操作；补条件回滚单测
- 幂等成功回写容错：`IdempotencyAspect` 对 `markSuccess` 有限重试 3 次，仍失败时调用
  `IdempotencyService.expireProcessing` 将卡在 PROCESSING 的记录置为立即过期，避免同键重试被 409 锁死 24h；补重试与兜底单测
- 表单提交导出 SQL 层限流：`FormSubmissionService.exportList` 改用 `SqlWriters.fetchListBounded`
  下推 `LIMIT maxRows + 1`，超限即在取数阶段拒绝，避免先全表物化再校验导致 OOM；补上限透传单测
- 用户导出改用游标分页：`UserExportTask` 从 OFFSET 分页切至 `UserService.listKeyset`，
  消除匹配行数超过 5200 时必然触发 OFFSET 5000 护栏而导出失败的问题，并保留数据权限与列脱敏；补上限截断单测
- 工作流与审批路径段编码：`workflow.js` / `approvalActions.js` 对全部动态路径段统一 `encodeURIComponent`，
  避免特殊字符改变路由或截断查询参数；补路径编码回归单测
- 系统视图与告警规则在途一致性：`MaskStrategyView` / `MenuView` 加载补请求代次与卸载守卫；
  `RoleView` 修正数据权限默认策略文案与后端 fail-closed 语义一致；
  `UserView` 删除与 `AlertRuleTab` 启停/删除/评估补入口级在途防重与参数快照
- 定时任务状态机防重：`JobListView` 为启动/暂停/删除/触发下游补入口级统一在途锁与卸载后回写拦截，
  操作期间禁用相关按钮；保存弹窗固定目标与模式并在卸载后拦截提示
- 模板中心导入弹窗在途一致性：`TemplateCenterView` 固定导入模板/文件/报告名快照并引入弹窗代次，
  在途禁用关闭与文件选择，避免关闭弹窗后旧响应读取 `null` 报错或结果静默丢失
- 审计日志导出补齐成功/失败筛选：前端 `OperationLogView.onExport` 透传 `success`，
  后端 `AuditLogExportTask` 解析 `success` 并写入 `AuditLogQuery`，使导出结果与页面筛选一致；补参数解析单测
- 低代码表单正则 ReDoS 护栏加固：`formSchema.js` 新增 `hasReDoSRisk` 静态扫描，
  拦截反向引用、环视、连续量词与「变长分组上的量词」（覆盖 `(a|a?)+`、`(a|aa)+` 等歧义交替形态），
  保留常规邮箱/手机号与固定重复模式；补边界与合规模式回归单测
- 文件秒传租户隔离与并发一致性：`FileService.toViewsWithSharedFlag` 补齐原生分组查询的租户作用域，
  使共享标记与统计/删除引用计数同口径；秒传提交后复核物理锚点，若被并发删除则重新落盘并回写存储名，
  避免新上传记录下载 404
- 验证码算术题参数钳制：`ArithmeticRules.draw` 将操作数上界钳制到 `[1, MAX_ADD_OPERAND]` / `[1, MAX_MULTIPLY_OPERAND]`，
  避免零/负配置导致匿名验证码端点 500 或超上界配置引发 `int` 乘积溢出、题目答案失真；补边界与溢出单测
- 改密与忘记密码令牌版本缓存失效：`AuthService` 直写 `token_version` 后同步调用 `TokenVersionService.invalidateUser`
  并挂 `afterCommit` 二次失效，封闭旧 access token 在 30s 缓存窗口内仍有效的风险；补缓存代次单测
- XLSX 导入列号溢出防护：`XlsxDataReader.columnIndex` 改用 `long` 累加并按 Excel 列上限 XFD 拒绝超限引用，
  防止超长 `r` 属性经 `int` 溢出后导致 `putCell` 循环填充 OOM 或静默串列；补边界与 XML 端到端单测
- 审计采样与 Redis 限流观测健壮性：`AuditAspect` 读采样改用 `ThreadLocalRandom` 消除共享随机源锁竞争，
  抽出 `shouldSampleRead` 纯函数拒绝非有限/非正采样率并补边界单测；`RedisRateLimiter.currentCount`
  对非数字 Redis 值回落本地兜底计数，避免观测接口 500
- 个人中心主页、公共组件与租户治理弹窗卸载守卫：`ProfileView` 为资料加载补代次，拦截确认弹窗返回后的会话跳转；
  `ApiDocView` / `DrillDrawer` / `CopyText` 补请求代次、参数快照与卸载后提示拦截；
  `TenantGovernanceDialog` 为总览加载补代次，为存量归位与跨租户迁移补在途防重和参数快照
- 看板模板与低代码表单试点卸载守卫：`DashboardTemplateView` 为列表/编辑/预览加载补请求代次，
  为发布、撤销发布、删除补统一在途防重并固定目标 ID；`FormPilotView` 为表单列表、Schema 与提交记录加载补代次，
  固定提交表单编码与载荷快照并拦截卸载后提示
- 审批工作台与流程实例治理卸载守卫：`PortalView` 为门户/详情加载补卸载代次，为审批、转办/委派、认领与发起补确认后在途复核和载荷快照；
  `InstanceAdminView` 为实例/用户/定义加载补请求代次，为挂起/恢复/改派/迁移补入口防重、确认后复核与目标快照
- 个人中心安全与偏好面板卸载守卫与在途防重：`DevicePanel` 为设备列表加载补请求代次，为下线/退出其他设备补确认后在途复核与目标快照；
  `PasswordPanel` / `ProfileCard` / `ContactPanel` 为改密、头像上传、绑定/解绑补入口防重、载荷快照与卸载后回写拦截；
  `PreferencePanel` / `NotificationPreferencePanel` / `NotificationQuietHoursPanel` 为偏好加载补请求代次，为保存补载荷快照与卸载后提示拦截
- 字段权限与租户隔离视图卸载守卫：`PermissionPolicyView` 为角色/行级/列级/部门树加载补请求代次，
  固定保存目标与字段权限快照；`TenantIsolationView` 为态势与自检加载补请求代次和卸载拦截
- 审计与数据权限视图卸载守卫：`OperationLogView` 为导出补入口防重与参数快照，为留存策略/链路加载补卸载守卫；
  `DataScopeView` 为角色、部门树与规则加载补卸载代次，固定保存目标与权限载荷
- 站内信视图卸载守卫与在途防重：`StationMessageView` 为收件箱/已发/未读数/收件人选项加载补请求代次，
  为标记已读、发送（站内信/邮件/短信）与催办补统一在途检查，并固定发送参数快照、拦截卸载后提示与回写
- 报表面板导出防重与卸载守卫：`ReportPanel`（登录/接口调用/任务执行三类报表共用）为数据加载补卸载标记，
  为导出补入口级在途检查与卸载后回写/下载/提示拦截
- 系统变量视图在途防重与卸载守卫：`ConfigView` 为读取/列表加载补请求代次与卸载标记，
  为刷新缓存/保存/删除补入口级在途检查并固定编辑目标与提交载荷
- 令牌与开放平台视图在途防重与卸载守卫：`TokenManagerView` 为列表加载补请求代次并阻断重复吊销，
  `OpenApiClientView` 为列表加载补请求代次、固定创建/编辑/签发参数，为吊销密钥轮换与令牌签发补统一在途防重，
  避免重复轮换导致展示已失效的明文密钥
- 告警接收端点令牌定长比较：`AlertWebhookController` 改用 `MessageDigest.isEqual` 校验
  `X-Alert-Token`，消除字符串前缀逐字节比较的时序侧信道；补充 `AlertWebhookControllerTest`（2 例）
- 表单提交管理视图在途防重与卸载守卫：`FormSubmissionManageView` 为列表与详情加载补请求代次和卸载标记，
  为删除与导出补入口级在途检查与卸载后提示拦截
- 通知模板视图在途防重与卸载守卫：`NotificationTemplateView` 为列表加载与预览/发送补请求代次和卸载标记，
  固定发送目标与保存目标，为按模板发送、保存及删除补入口级在途检查，避免重复投递
- 系统公告视图卸载守卫与在途防重：`AnnouncementView` 为列表加载、回执与详情补卸载/代次守卫，
  固定发布目标与保存目标，为发布/下线/置顶/删除/催办补入口级在途检查
- 文件管理视图卸载守卫、在途防重与上传参数快照：`FileManagementView` 为列表/统计加载补请求代次，
  固定哈希预检前的来源模块与业务 ID，为上传/下载/单条及批量删除补入口级在途检查与卸载后回写拦截
- 部门与岗位管理视图卸载守卫与在途防重：`DepartmentView` 为树与负责人搜索补请求代次，
  `PostView` 为列表加载补请求代次；两视图均为保存/删除补入口级在途检查与卸载后回写拦截
- 租户管理视图卸载守卫与在途防重：`TenantView` 为列表与运营总览加载补请求代次和卸载标记，
  为开通/保存/启停/删除补入口级在途检查与确认后复核，避免重复开通管理员及卸载后旧响应回写
- 告警收件箱 severity 筛选与汇总口径一致：`AlertInboxRules` 的 `filter` 与 `summarize`
  统一使用 32 字符截断后的归一键，消除超长自由标签导致的筛选漏命中与汇总键无界膨胀；
  补充 `AlertInboxRulesTest`（1 例）
- 告警规则配置变更封闭在途评估窗口：`AlertRuleService` 在 `update`/`delete`/`setEnabled`
  的持久化前后各递增一次配置代次并清除边沿状态，消除「DB 已变更但代次未递增」期间
  旧规则快照仍可触发告警的并发竞态（不将持久化 I/O 纳入锁内）；
  补充 `AlertRuleServiceTest`（1 例）
- 表单长度约束整数化：`FormSchemaRules.integerAttr` 统一拒绝 `3.5` 等小数长度属性
  （消除 `canConvertToInt` 静默截断与前端 `Number.isInteger` 的契约不一致），
  `FormSubmissionRules.validateText` 复用同一解析口径并对历史脏 schema 返回「长度约束非法」；
  扩展 `FormSubmissionRulesTest`（1 例）
- 表单提交值校验加固：`FormSubmissionRules` 对未知/非法字段类型返回校验错误而非 NPE，
  `NUMBER` 字段拒绝 `NaN`/`±Infinity` 等非有限数值，与前端数值有限性口径一致；
  补充 `FormSubmissionRulesTest`（2 例）
- 模板中心在途防重与卸载守卫：`TemplateCenterView` 为导出、模板下载、导入提交补入口级在途检查，
  导出/导入模板列表加载补请求代次，结果回填与提示在卸载后不再执行
- 表单定义视图卸载守卫与删除防重：`FormDefinitionView` 为定义列表加载补请求代次与卸载标记，
  为删除补在途防重与确认后复核，编辑加载、保存与删除在卸载后不再回写或提示
- 运行与安全/通知时间格式化统一区域无关：`RuntimeMetricsCollector`、`AuthService`、
  `OAuth2UserAuthenticator`、`ProfileDeviceService`、`NotificationDigestService` 的
  `DateTimeFormatter.ofPattern` 全部绑定 `Locale.ROOT`，全库日期时间格式不再随默认区域产生本地化数字
- 报表窗口与下钻日期解析区域无关：`ReportService.WINDOW_FMT`/`DETAIL_TIME_FMT` 与
  `ReportDrillRules.resolveDay` 统一绑定 `Locale.ROOT`，避免非 ASCII 数字区域导致导出 CSV 文件名与
  明细时间出现本地化数字、且按 ASCII 时间桶下钻时解析失败回退今日；补充 `ReportDrillRulesLocaleTest`（1 例）
- 头像文件名时间戳区域无关：`ProfileController.FILE_TS` 固定 `Locale.ROOT`，
  避免默认区域为非 ASCII 数字区域时生成含本地化数字的文件名，导致旧头像清理白名单失效与文件累积；
  补充 `ProfileControllerAvatarTimestampTest`（1 例）
- 角色视图加载代次与删除防重：`RoleView` 为角色列表/权限树/数据权限概览加载补请求代次与卸载标记，
  为角色删除补在途防重，编辑与数据权限弹窗、保存与概览刷新在卸载后不再回写或提示
- 在线用户操作在途防重：`OnlineUserView` 为强制下线、解除登录限制补在途检查与确认后复核，
  限制登录提交在二次确认后复核 `saving`，卸载后不再提示或回写状态
- CMS 栏目视图卸载守卫与删除防重：`CategoryView` 为树/列表加载补请求代次与卸载标记，
  为栏目删除补在途防重，提交与删除确认后卸载不再回写或提示
- 字典管理删除防重与异步代次守卫：`DictView` 为字典类型/数据删除补入口级在途检查，
  类型列表加载补请求代次与卸载标记，提交/删除过程固定字典类型编码并卸载后不再重载或提示
- 配置中心热刷新防重与卸载守卫：`ConfigCenterView.onRefresh` 入口检查 `refreshing` 与卸载标记，
  `load` 复用 `loadSeq` 并在卸载时作废在途状态，避免重复触发热刷新和旧快照回写
- 工作流设计器发布防重与加载代次守卫：`WorkflowDesigner` 的保存/发布/取消发布入口统一检查 `saving`/`publishing`
  与卸载标记，确认弹窗返回后复核在途状态；异步加载与 BPMN 预览补请求代次，避免重复发布生成多余版本与旧响应回写
- 工作流定义列表在途防重与异步守卫：`DesignListView` 为创建、发布/取消发布、删除补齐入口级在途检查，
  为列表加载与 BPMN 预览补请求代次与卸载标记，避免重复发布/删除和离开路由后旧响应回写
- 流程实例视图卸载守卫与提交防重：`InstanceView` 为实例列表、流程定义切换、审批记录加载补齐请求代次和卸载标记，
  `submitStart` 增加在途防重与卸载后返回，避免快速切换定义或重复点击发起流程造成旧配置回写与重复提交
- CMS 文章视图卸载守卫：`ArticleView` 为文章列表、栏目加载、编辑/详情请求与表单提交补齐卸载标记和请求代次，
  发布/下线/删除确认后在视图卸载时不再回写状态或提示，避免离开路由后旧响应覆盖表单与详情抽屉
- IM 会话视图卸载守卫：`ImConversationView` 为会话列表与消息加载补齐请求代次和卸载标记，
  异步挂载完成后及已读标记、发送/撤回回调均检查卸载状态，避免离开路由后旧响应回写或误标已读
- 审计摘要身份证/卡号识别收窄：`SensitiveMasker.maskSummary` 为身份证追加出生日期约束、
  为银行卡追加卡组织 IIN 前缀约束，避免 18 位雪花 ID 被误掩码而丢失审计排障线索，
  `maskIdCard`/`maskBankCard` 公共契约不变；补充 `SensitiveMaskerTest`（1 例）
- 下载文件名清洗：`download.parseFileName` 仅保留 `content-disposition` 的基名，
  剔除路径段、引号与控制字符，RFC 5987 非法百分号编码回退默认名；补充 `download.test.js`（5 例）
- 定时任务视图卸载守卫：`JobListView` 在卸载时作废列表/日志代次并停止轮询，
  异步挂载初始化完成后检查卸载标记，避免慢初始化后仍启动轮询定时器与旧响应回写
- 代码生成与混沌控制面异步守卫：`ScaffoldView.onGenerate` 与 `CodegenView.onDownload`
  补在途防重，三视图卸载时作废旧在途代次；`ChaosView.load` 补请求代次与卸载守卫，
  避免快速刷新/操作后旧故障列表回写
- 登录与头像上传在途防重：`LoginView.onSubmit` 在异步表单校验前检查 `loading`，
  `ProfileCard.doUpload` 检查 `uploading`，避免重复点击导致单次验证码并发消费或多次头像上传
- 审批操作在途防重：`TaskView` 的通过/驳回、转办、委派、交还及 `PortalView` 的审批、转办/委派、
  更多操作、发起流程入口统一增加 `acting` 在途检查，避免重复点击生成不同 `operationId`
  并发推进同一审批任务
- 报表时间桶标签区域无关：`ReportStats` 的 `DAY_FMT` 与整点标签格式化统一绑定 `Locale.ROOT`，
  避免默认区域为阿拉伯语/泰语等非 ASCII 数字区域时产生本地化数字与前端图表/CSV 口径不一致；
  补充 `ReportStatsLocaleTest`（1 例）
- 实时推送视图提交防重与代次守卫：`RealtimeView` 为广播/定向推送入口加在途防重，
  为会话加载、模板加载与预览刷新补齐请求代次与卸载守卫，避免重复推送与离开路由后旧响应回写
- 运维大盘与流程监控异步守卫：`OpsDashboardView` 为总览/趋势加载加请求代次与卸载守卫，
  `WorkflowMonitorView` 为统计/实例/超时任务/版本链加载补齐代次、查询快照与卸载守卫，
  避免快速切换条件或离开路由后旧响应覆盖新状态与残留 loading 态
- 追踪路由属性上下文路径归一：`OtlpTracingFilter.safePath` 改用 `ServletPaths.withinApplication`，
  使 span 名称与 `http.route` 与控制器应用内部路径口径一致；补充 `OtlpTracingFilterRouteTest`（2 例）
- 低代码表单数值有限性校验：`formSchema` 的 `makeNumberRangeValidator` 与 `validateForm`
  统一拒绝 `Infinity`/`-Infinity` 与非数字输入，无边界 `NUMBER` 字段也生成校验规则，
  `DynamicForm` 使用 `numericBound` 归一化 `:min`/`:max` 与校验口径一致；补充 `formSchema.test.js`（3 例）
- 数据权限关联子查询租户隔离：`DataScopeConditions` 的 `orgOfUser` 与 `userIdsInOrgs`
  对原生 `sys_user_org` 子查询补齐 `SqlWriters.withTenant`，封堵强制租户隔离下关联表跨租户串数据；
  补充 `DataScopeConditionsTenantTest`（2 例）
- 上下文路径下的禁用特性 404 识别：`GlobalExceptionHandler.handleNotFound` 改用
  `ServletPaths.withinApplication` 剥离部署前缀，确保带 `APP_API_CONTEXT_PATH` 时仍返回
  `FEATURE_DISABLED` 而非通用 `NOT_FOUND`；补充 `GlobalExceptionHandlerTest`（2 例）
- 工作台异步加载代次守卫：`WorkbenchView` 为统计卡与最近动态各自引入请求代次与卸载标记，
  避免重复点「重试」或路由离开后旧响应覆盖新状态与残留 loading 态
- 上下文路径下的路径判定归一化：新增 `ServletPaths.withinApplication` 剥离可配置
  `APP_API_CONTEXT_PATH`，`RateLimitFilter` 与 `ChaosFilter` 统一按应用内部路径匹配，
  修复带部署前缀时登录/验证码/令牌端点认证限流被绕过及混沌控制面护栏失效；
  补充 `ServletPathsTest`（3 例）、`RateLimitFilterContextPathTest`（1 例）与 `ChaosFilterTest` 上下文路径回归
- 机构树缓存租户隔离：`OrgService.orgScopeKey` 在数据权限签名前追加 `T<tenantId>:` / `BYPASS:`
  作用域前缀，封堵强制租户隔离下同权限签名的跨租户机构树串缓存；补充 `OrgScopeKeyTest`（2 例）
- 嵌套数据权限上下文：`DataScopeAspect` 在进入前保存外层 `DataScopeContext`，`finally` 中按栈恢复
  而非直接 `clear`，避免嵌套 `@DataScope` 调用返回后外层因上下文缺失触发 fail-closed 空查询；
  补充 `DataScopeAspectNestingTest`（1 例）
- 无状态语言解析：`I18nConfig` 改用 `RequestParamLocaleResolver` 按 `?lang=` 即时解析语言，
  `setLocale` 不再触发 `SessionLocaleResolver.getSession(true)`，消除 JWT 无状态接口每请求创建
  `HttpSession`/JSESSIONID 的会话堆积；补充 `RequestParamLocaleResolverTest`（1 例）
- JWT 发行方与受众校验：新增 `JwtClaimValidators` 统一装配时间戳/`iss`/`aud` 校验，
  HS256 活跃及上一版本密钥解码器、OAuth2 RS256 资源服务器解码器与 WebSocket 握手解析均核对
  签发方与受众，封堵共享密钥下跨服务令牌误信；补充 `JwtClaimValidatorsTest`（3 例）
- 计数溢出与越界分页：`SqlWriters.count` 改按 `long` 读取，`SqlStatement.fetchCount` 与
  `DSLContext.fetchCount` 对超过 `Integer.MAX_VALUE` 的计数做饱和收敛，避免负总数；
  `SqlWriters.page` 在 `offset >= total` 时提前返回空页，跳过无效 SELECT；
  补充 `SqlWritersPageTest`（3 例）
- 模糊查询与排除集合语义：新增 `SqlLike` 与 `Field.contains/containsIgnoreCase` 统一转义 `\ / % / _`
  通配符并配套 `LIKE ... ESCAPE`，迁移审计、监控、日志、用户、文件、工作流等 20+ 处搜索构造，
  消除输入 `%` 被当作全表通配与反斜杠误解释；`Field.notIn` 空集/全 null 返回恒真并忽略 null 元素，
  避免空排除集误过滤全部行；补充 `SqlLikeAndNotInTest`（4 例）
- 数值转换与比例阈值精度：`Record.convert` 将整数/`BigDecimal`/`BigInteger` 转 `BigDecimal` 时不再经
  `double` 中转，避免 18 位雪花 ID 与高精度金额丢有效位；`WorkflowDesignService.computeThreshold`
  的 RATIO 改为 `BigDecimal` 精确向上取整并钳制到 `[1, size]`，消除整除比例被浮点误差抬高一格的问题；
  补充 `RecordConvertTest`（3 例）与 `WorkflowDesignThresholdTest`（2 例）
- 业务唯一约束补齐：`sys_role_data_scope` 增 `uk_role_resource`、`wf_workflow_design` 增
  `uk_tenant_key`、`sys_mask_strategy` 增 `uk_tenant_code` 并提供增量升级脚本；
  并发创建/改码撞键分别按既有幂等语义返回已有设计或 409，脱敏策略逻辑删除时加墓碑后缀释放唯一键；
  同步修正多处陈旧唯一键名注释
- 通知偏好与免打扰唯一约束：`sys_notification_preference` 补齐
  `uk_pref_tenant_user_channel_type`、`sys_notification_quiet_hours` 补齐 `uk_quiet_tenant_user`，
  新增增量升级脚本；两个服务在并发插入撞唯一键时回查竞争行并转为更新，消除重复配置行与 500
- 前端错误边界与快照容错：401 会话过期路径标记为「HTTP 层已处理」，避免全局错误边界叠加
  「页面渲染出错」；个人偏好三处面板的本地快照 `JSON.parse` 增加异常兜底，快照损坏时不触发页面异常
- 表单缓存租户隔离：`FormDefinitionService.codeCache` 键由 `form_code` 改为 `tenantId:form_code`，
  并在跨租户旁路作用域禁用缓存，避免回源 SQL 已按 tenant_id 过滤但缓存跨租户串扰导致
  表单 Schema 泄漏；补充 `FormDefinitionServiceTest`（1 例）
- 缓存代次竞态：`ConfigService`、`FormDefinitionService`、`MaskStrategyService` 将代次读取与缓存快照
  读取纳入失效锁，封堵「递增代次后、清空/替换缓存前」新代次误命中旧缓存的窗口；回源回填在
  `putIfAbsent` 后复核代次并撤销过期条目，避免与并发失效形成 TOCTOU
- 流程监控越界分页：`WorkflowMonitorService.overdueTasks` 在 `offset >= total` 时直接返回空页，
  避免越界页无效调用引擎分页查询并收敛 `(int) offset` 边界；补充 `WorkflowMonitorServiceTest`（1 例）
- 执行观测覆盖：`SqlStatement.fetchCount` / `fetchExists` 补齐 `fireStart` / `fireEnd` 监听回调，
  使分页计数与存在性查询纳入慢 SQL 与 N+1 探测；`DSLContext.fireStart` 在监听钩子异常时清理
  ThreadLocal 避免上下文残留；补充 `SqlStatementListenerTest`（2 例）
- 前端提交防重：为 39 处设置 `saving`/`submitting`/`loading` 标志的提交入口补齐在途检查，覆盖登录密码修改与
  找回、定时任务、CMS、表单/模板、IM、告警规则、个人偏好与系统管理等视图，避免重复点击或键盘连续触发
  造成并发写库与重复提示
- 轮询指标代次：`RuntimeMonitorView.loadMetrics`、`NoticeView` 未读站内信/公告计数补齐请求代次屏障与
  卸载失效守卫，`NotificationBell` 卸载时作废在途汇总/近期/已读请求，避免旧轮询响应覆盖新状态
- 大小写归一化区域无关：全部协议/枚举值的 `toLowerCase()` / `toUpperCase()` 统一改为
  `Locale.ROOT`（覆盖任务、告警、工作流、报表、幂等、通知、API 资源等 25 处文件），
  避免土耳其语等默认 Locale 将 `info` 转为 `İNFO` 导致枚举解析失败；补充区域切换单测
- 令牌版本缓存回填：`TokenVersionCache.putIfGeneration` 在 `putIfAbsent` 成功后复核代次，
  若并发 `invalidate/clear` 已推进代次则主动撤销回填，封堵「代次检查 → 写入」TOCTOU 窗口；
  补充并发失效与旧代次回填回归单测
- 健康检查视图代次：`HealthView` 为手动刷新与 10s 轮询补齐请求代次屏障与卸载守卫，
  并收口探针请求异常，避免旧响应覆盖新状态与未处理拒绝
- 通知摘要并发双发：`NotificationDigestService` 新增基于 `id + item_count + last_at` 的原子认领
  （毫秒精度对齐 DATETIME(3)，严格前进 1ms）、认领删除与失败释放；阈值刷新与兜底任务统一
  先认领再投递，消除两条刷新路径并发投递同一聚合行的重复通知，同时保留失败重试与新条目保护
- 令牌服务租户边界：`TokenVersionService` 的版本读取/递增与 `RefreshTokenService` 的刷新令牌
  校验、轮换、会话统计与按用户/会话/设备吊销等原生 DSL 条件统一经 `SqlWriters.withTenant`
  装饰，避免鉴权后请求跨租户改写令牌版本或吊销他人会话；未建立租户上下文的登录/刷新流程
  保持原有无主体语义
- 本地总线并发裁剪：`LocalBus.produce` 将追加、环形裁剪与生产计数纳入同一临界区，并对
  `snapshot/reset/close` 同步，避免并发 `remove(0)` 因 `size()` 乐观判空抛
  `IndexOutOfBoundsException`；补充高并发有界性单测
- 告警收件箱并发安全：`AlertReceiverService` 对入箱、环形裁剪与合成告警同 ID 去重统一加临界区，
  消除 `size() > capacity` 与 `pollLast()` 非原子以及「先查重后入箱」竞态导致的容量越界、
  重复告警与最新告警被误裁；补充并发单测
- 敏感摘要脱敏越界：`SensitiveMasker.maskByKey` 跳过已被外层凭证值整体替换覆盖的嵌套键匹配，
  避免 `"password":"{\"token\":\"...\"}"` 等嵌套凭证文本触发 `StringIndexOutOfBoundsException`
  导致审计落库或导出中断；补充嵌套字符串/对象/表单单测
- 待办与监控视图请求代次：`TaskView` 为待办/办理人候选两段异步加载补齐代次屏障与卸载守卫，
  并将 `loading` 释放移至整轮加载结束；`CacheMonitorView` 与 `PoolMonitorView` 为手动刷新与
  10s 轮询补齐代次与卸载失效守卫，避免旧快照覆盖新状态
- 模板导入提交防重：`TemplateCenterView` 在预检/确认导入在途时同时禁用两个按钮，
  `onSubmit` 入口加在途检查且仅按本轮模式复位状态，避免并发重复写库与预检结果覆盖导入结果
- 菜单状态枚举契约：`MenuView` 状态下拉由 `ENABLED` 修正为后端 `RecordStatus` 白名单要求的
  `ACTIVE`，避免选「启用」保存必报 400 与编辑已有菜单时下拉空白；同步修正 `utils/status.js`
  注释以区分菜单与租户/OpenAPI 客户端的状态取值
- 租户治理 ID 精度：`TenantGovernanceDialog` 移除 `v-model.number` 与 `type="number"`，
  归位/迁移的租户 ID 以十进制字符串透传并校验格式，避免 18 位雪花 ID 经 `parseFloat`
  舍入后命中错误租户执行不可回滚的数据改写
- 网关排空超时护栏：`KafkaRecordSender.flush` 改为守护线程执行 `KafkaProducer.flush()`
  并按 `timeoutMs` 限时 join，避免 Kafka broker 不可达时无界阻塞使
  `GatewayNode` 的「超时强制退出」排空步骤失效
- IM 成员唯一约束：`ddl.sql` 为 `im_conversation_member` 补齐主键与
  `uk_im_member_conv_user(tenant_id, conversation_id, user_id)`（与 `addMember` 注释契约对齐）；
  `ImConversationService.addMember` 捕获唯一键冲突并回读胜者行按「已成员/复活」处理，
  避免并发加成员产生重复活跃成员行、会话列表重复与未读数虚高
- 定时任务启动一致性：`JobService.start` 将参数与单次执行时效性校验前移至 `cancelSchedule`
  之前，并在注册/落库失败时撤销新调度且把已有旧调度的任务回落为 `PAUSED`，避免旧触发器
  已删除后校验失败导致任务静默卡死在「运行中」
- 云大模型降级边界：`CloudLlmProvider` 对非法请求配置与空/非法 2xx 响应统一包装为
  `LlmInvocationException`，`AiScaffoldService.resolveSpec` 的降级捕获扩展至运行期异常
  （保留 501 `LlmNotImplementedException` 上抛），避免空响应 NPE 穿透 `fallback-on-failure` 门禁
- CMS 栏目移至根级：`CmsCategoryService.update` 在目标 `parent_id` 为空时改用
  `SqlWriters.updateByIdWithNulls` 显式置空，避免 `updateById` 跳过 null 导致栏目仍挂在原父级下
- 告警指标租户隔离：`MetricSampler.countErrorLogs` 原生计数查询补齐
  `SqlWriters.withTenant`，与异步审计写入的租户作用域保持一致，避免强制隔离下其他租户的
  错误日志触发本租户 `ERROR_LOG_COUNT` 告警
- IM 会话与接口扫描异常收口：`ConversationView.load` 补齐请求代次与卸载守卫，
  创建会话/加成员/退出/删除处理器与 `ApiResourceView.onScan` 补齐 `catch`，
  避免后端业务拒绝产生未处理 Promise 拒绝或旧列表覆盖新状态
- 流程并发重复发起：`ddl.sql` 为 `wf_instance_ext` 补齐主键与条件唯一键
  `uk_wf_active_business`（仅在 `RUNNING` 时按租户+业务类型+业务 ID 生成，完结后释放）；
  `WorkflowService.start` 捕获唯一键冲突转 409 并回滚本事务内的引擎实例与待办扩展行，
  消除「先查后建」在并发双击/重试下产生多份流程的缺陷
- 异步审计租户上下文：`AuditLogService.submit` 在请求线程捕获 `TenantContext` 并通过
  `TenantContext.runWith` 传递至审计线程池与降级同步写入，避免强制租户隔离下异步线程丢失
  作用域、将全部租户操作日志写入平台租户 0 导致本租户不可见
- 审批操作唯一键冲突收敛：`WorkflowService.saveApprovalRecord` 捕获
  `uk_wf_approval_tenant_operation` 的 `DataIntegrityViolationException` 并转抛业务冲突，
  使并发同 `operationId`（不同幂等键）回滚本事务内的引擎写操作并返回 409，避免 500
  与重复审批推进
- 站内信一键已读并发计数：`MessageService.markAllRead` 改为按消息分组 CAS 条件更新，
  仅依据实际 0→1 的回执行数用单条 CASE 累加 `read_count`，与 `markRead` 共用幂等不变量，
  避免 `markRead` / 并发 `markAllRead` 抢占时按旧快照重复累加发件侧已读数
- 前端异步操作异常收口与模板发送校验：`CategoryView.onDelete`、
  `DashboardTemplateView` 发布/撤销/删除、`DesignListView.doDelete` 与
  `NotificationTemplateView.onSend` 补齐 `catch` 避免后端业务拒绝触发未处理 Promise 拒绝；
  按模板发送依据渠道实际校验接收人 ID / 邮箱 / 手机号，避免空投递与 `delivered=0` 误报成功
- 前端雪花 ID 精度与列表请求代次：`ConversationView` 加成员改用字符串输入与十进制正则校验，
  避免 `el-input-number` 将 18 位雪花 ID 舍入为错误用户；`UserView.load` 与
  `ApiResourceView.load` 补齐请求代次屏障、卸载守卫与加载异常收口，`ApiResourceView`
  将页码重置移到请求发起前，避免过期响应覆盖新列表或强行弹回第 1 页
- 站内信回执唯一约束与重复容错：`ddl.sql` 为 `sys_message_receipt` 补齐
  `uk_msg_receipt(tenant_id, message_id, user_id)`；`MessageService.pageMine` 与
  `pageMineKeyset` 的 `Collectors.toMap` 增加已读优先合并函数并按消息 ID 去重保序，
  避免历史重复回执行触发 `Duplicate key` 500 或消息卡片重复渲染
- 密码策略字节与区域边界：`PasswordPolicy` 补齐 UTF-8 字节上限（72 字节，BCrypt 哈希上限）
  校验，避免 CJK 长口令触发哈希异常或截断；弱口令比对改用 `Locale.ROOT`，防止土耳其语等
  区域下字符映射差异绕过拦截；补充 `PasswordPolicyTest` 回归
- 实时 WebSocket 实例隔离：`realtime.js` 的 open/message/close/error 回调绑定到当次
  `WebSocket` 实例并校验 `ws === socket`，防止会话切换或重连后旧连接的迟到事件清空/操作新连接；
  补充 `realtimeSocket.test.js` 回归
- 菜单加载并发去重：`store/auth.js` 对同会话在途 `loadMenus()` 复用同一 Promise，
  避免路由守卫并发导航互相作废旧代次并读到空菜单误跳工作台；`loadMenus` 改为返回本代次
  实际解析的菜单树，补充 `auth.test.js` 并发回归
- 字符串路径段 URL 编码：`workflow.js` 的 `processKey`、`oauth2Token.js` 的 `jti`、
  `import.js` 的导入 `code` 与 `approval.js` 的 `processInstanceId` 统一经
  `encodeURIComponent` 编码，避免特殊字符截断路由或拼接越权路径；补充 `pathEncoding.test.js`
- 安全限流与验证码边界：`CaptchaService.evictOldestIfFull` 按过期时间一次淘汰全部超额条目，
  避免并发生成下仅淘汰一条导致待校验表缓慢突破上限；`InMemoryRateLimiter`/`RedisRateLimiter`
  对非正窗口、非正阈值与空 key 直接拒绝，避免取模除零 500；补充 `InMemoryRateLimiterTest` 回归
- CMS 栏目删除引用守卫：`CmsCategoryService.delete` 除子栏目外同步检查 `cms_article` 未删除文章引用，
  存在关联文章时返回 409，避免逻辑删除栏目后文章指向失效栏目、后续编辑/发布被 `requireCategory` 阻断
- IM 消息发送与已读游标边界：`ImMessageService.send` 将 `msgType` 收敛为 `TEXT/IMAGE/FILE`
  白名单，禁止客户端伪造 `SYSTEM` 或写入任意类型；`recall` 仅允许 `SENT` 态撤回；
  `markRead` 的原生最大消息 ID 查询补齐 `SqlWriters.withTenant`，避免跨租户游标推进
- 告警 Webhook 重试去重：`AlertRuleService` 以「规则 ID + 本轮越限起点」派生确定性合成告警 ID，
  `AlertReceiverService.ingestSynthetic` 按 ID 去重；Webhook 传输失败回退 firing 边沿后
  下轮重试仅重新投递，不再向收件箱与事件流写入重复告警；补充 `AlertRuleServiceTest` 回归
- DAG 依赖等待态编辑恢复：`JobService.update` 原仅对 `RUNNING` 任务重启调度，
  编辑 `WAITING` 下游会将其强制改为 `PAUSED`，导致上游成功事件不再驱动该任务、依赖链卡死；
  现对 `RUNNING`/`WAITING` 一并按新配置恢复（依赖未满足时重新置 `WAITING`）
- 委派待办态转办旁路封堵：`WorkflowService.transfer` 与 `completeTask` 对齐，拒绝处于
  `PENDING` 委派态的任务被转办，强制先走 `resolveDelegate` 交还原审批人；
  `transfer` 与 `WorkflowInstanceAdminService.reassign` 同步清理 `wf_task_ext` 中
  失效的 `delegation_state`/`delegator_user_id`，避免待办视图误判委派关系
- 全局错误边界去重与 IM 跳转 ID 契约：`http.js` 为已由拦截器弹出 `ElMessage.error` 的异常打上
  `HTTP_ERROR_REPORTED` 标记，`main.js` 在 `unhandledrejection` 中跳过重复「页面渲染出错」通知
  （独立无依赖标记模块，不增加首屏包体）；`ImConversationView` 从路由 query 定位会话改为
  十进制字符串比较，避免 18 位雪花 ID 经 `Number()` 舍入错配；补充 `http.test.js` 回归
- 系统模块原生 DSL 租户作用域补齐：`MessageService.pageMine` 收件明细查询与
  `SqlWriters.count` 对齐同一租户条件，消除总数与明细错位；消息/公告阅读人关键字子查询、
  用户角色与部门子查询、通知渠道总开关与地址反查、在线会话心跳/登出/强制下线、
  角色字段权限与数据权限原生删除均补齐 `SqlWriters.withTenant`，避免跨租户读写
- 数据权限默认范围与排序白名单：`RoleView` 新建/切换未配置资源的数据权限默认 `SELF`
  （与后端 fail-closed 策略一致，避免误授 `ALL`）；`DashboardTemplateService`、`AuditLogService`、
  `CmsArticleService` 排序白名单补齐 `updatedAt`/`operatorName` 及下划线列，使前端排序列真实生效
- IM 雪花 ID 字符串透传：`ConversationView.parseMemberIds` 不再经 `Number()` 转换，
  `ImConversationView.isMine` 改字符串比较，避免 18 位雪花 ID 精度丢失导致成员丢失或消息错归属
- 异步加载异常收口：`DataScopeView`/`PermissionPolicyView` 的 `loadRoles`、`ArticleView.loadCategories`、
  `ConfigView.load`、`ImConversationView.loadConversations` 补齐 `catch`，避免请求失败触发
  全局 `unhandledrejection` 误报「页面渲染出错」
- 菜单状态与配置默认值契约：`MenuView` 状态由 `ENABLED` 修正为后端 `RecordStatus.ACTIVE`；
  `ConfigView` 编辑回填 `defaultValue`/`editable`，`ConfigService.update` 对 null 默认值保留原值，
  避免编辑配置时清空工厂默认值
- 看板模板状态机守卫：`DashboardTemplateService` 新建强制 DRAFT、更新校验状态白名单且禁止绕过发布接口；
  `publish`/`unpublish` 改为带前置状态条件的原子更新，拒绝重复发布与非法状态流转
- 告警 Webhook 失败重试：`AlertDispatchService` 对网络/HTTP 传输失败向上抛出，使
  `AlertRuleService.evaluateRule` 的 firing 边沿回退生效并在下周期重试；非法/内网地址仍直接拒绝
- 流程催办并发限流：`WorkflowMonitorService.remind` 按最小间隔分桶生成确定性 `operation_id`，
  借助 `uk_wf_approval_tenant_operation` 唯一键裁决并发请求，冲突映射 429，避免重复推送提醒
- 监控分页与报表导出参数边界：`KafkaMonitorService.listPoison` 按 `PageQuery` 钳制 page/size，
  避免负数 size 触发 `subList` 越界 500；`ReportExportTask` 对 `CUSTOM` 时间范围回退默认 `LAST_7D`，
  消除导出模板必然校验失败
- 代码生成与 AI 脚手架契约：模块名自动推导归一化为 `[a-z][a-z0-9-]*`；`classLiteral` 补齐
  `Float`/`Double`/`byte[]`；排序字段按真实主键列生成，非 Long/无主键表直接拒绝并给出明确 400，
  避免产出无法编译的 CRUD 骨架；补充 `AiScaffoldServiceFallbackTest` 回归
- 流程设计发布快照：`WorkflowDesigner` 发布时直接采用接口返回的完整 `WorkflowDesignView`
  并回填 `def.processKey`，消除 `/published/undefined` 导致的已发布态被清空
- 前端时间与雪花 ID 契约：`JobListView` 单次执行时间选择器对齐后端 `yyyy-MM-dd HH:mm:ss`
  且 `dependsOn` 以字符串透传；`RealtimeView`/`PortalView`/`NotificationTemplateView` 手工输入
  用户 ID 不再经 JS `Number()` 转换，避免 18 位雪花 ID 精度丢失
- 审计留存清理失败可观测：`AuditLogService.purgeBefore` 不再吞异常返回 0，
  `AuditRetentionJob` 以 ERROR 区分清理失败与「无过期记录」，避免审计表膨胀被静默掩盖
- Kafka 毒消息死信留痕一致性：`OrderedKafkaConsumer` 死信 LRU 淘汰时同步清理对应位点失败计数，
  `discardPoison` 同样清理位点计数，保证重投不会仅凭旧计数静默跳过并提交位移；补充淘汰回归单测
- 内置周期任务注册与失败语义：`QuartzConfig.register` 失败时撤销 `BuiltinJobTasks` 条目并快速失败启动，
  避免内置任务静默缺失；`AnnouncementExpiryJob` 不再吞异常，交由 `BuiltinQuartzJob` 记录失败并触发重试
- DAG 下游触发原子化：`JobDagPort.claimRunning` 以 `WHERE status='WAITING'` 原子 CAS 抢占
  下游触发权，仅胜出者注册 Quartz；调度或落库失败时恢复 WAITING 并撤销已注册触发器，
  消除并发上游重复注册孤儿触发器与覆盖 PAUSED 状态的竞态
- 多 Sheet XLSX 规范修复：`XlsxDataExporter` 补齐 `xl/_rels/workbook.xml.rels` 中指向
  `styles.xml` 的关系声明，避免 Excel 打开带表头样式的导出文件时提示内容损坏；补充单测
- 混沌工程自锁防护：`ChaosService.arm` 预校验 Ant 路径模式，非法模式直接 400；
  `ChaosRegistry.match` 跳过历史坏规则，`ChaosFilter` 对 `/api/system/chaos` 控制面免注入，
  保证 `disarm` 接口始终可达；补充 `ChaosFilterTest` 回归
- 实时会话与导入报告边界：`store/auth` 与 `api/realtime` 引入会话代次，迟到的动态 import 复位
  不再关闭新登录会话的 WebSocket；`TemplateCenterView` 导入失败报告下载前校验非空与 CSV 表头，
  避免把异常响应误当成「0 条失败明细」报告
- 特性禁用识别与重复提交防护：新增 `isFeatureDisabled` 统一识别 403 与 404 `COMMON_470`，
  `ChaosView`/`ConfigCenterView` 不再把功能禁用误显示为「暂无数据」；`FileManagementView`
  在哈希预检前即置上传锁，`ImConversationView` 阻止 Enter 连按重复发消息并捕获失败；
  `MaskStrategyView`/`NotificationTemplateView` 捕获业务提交拒绝避免全局崩溃提示
- 流程发起防重：`WorkflowService.start` 补 `@Idempotent` 并在引擎启动前按业务类型/业务单据号
  校验运行中实例，阻断双击与网络重试产生重复流程、扩展行与待办推送
- 内容状态、文件类型与插件生命周期：`CmsStatus` 补齐文章/栏目状态白名单校验并统一归一化；
  上传文件媒体类型改由服务端按扩展名推导、下载侧对历史非法值回退 `application/octet-stream`；
  `FileValidator` WebP 魔数补校验偏移 8..11 的 `WEBP` 标识；`PluginManager` 增加 `@PreDestroy`
  在容器关闭时卸载插件并释放类加载器
- 数据库唯一约束与并发开通幂等：`sys_user` 补齐 `uk_username`/`uk_mobile`、`sys_role` 补齐
  `uk_role_code`、`sys_announcement_read` 补齐 `uk_ann_user`；`RoleService`/`UserService`/
  `TenantProvisioningService` 捕获唯一键冲突映射 409，租户开通端点补 `@Idempotent`
- 表单校验收口与路由标题字典：`ArticleView` / `CategoryView` / `DashboardTemplateView` /
  `ConversationView` 共 5 处回调式 `validate` 统一改为 `validateOrWarn`，校验失败给出明确文字提示；
  补齐 `route.workflowMonitor` / `route.maskStrategy` 两个缺失的面包屑标题键
- 路由守卫与 API 契约加固：`routeAccess` 前缀放行不再以公共路径 `/dashboard` 作跳板，
  且目标路由声明 `permission` 时须命中同资源前缀的已授权菜单权限，封堵独立子菜单旁路；
  `request` 改为完整透传 axios 配置（与 `requestRaw` 一致）；`getConfigByKey` 与表单编码相关 API
  统一对路径段 `encodeURIComponent`，配置键与 `formCode` 前后端补齐格式白名单校验
- 配置缓存、批量删除、头像与审批幂等：`ConfigService.forceRefresh` 与写失效共用锁并校验代次，
  避免整表替换把新配置冲回旧值；`FileService.batchDelete` 仅捕获业务异常，避免吞掉
  `DataAccessException` 触发 UnexpectedRollbackException；`ProfileController` 补全 WebP 的 RIFF/WEBP
  双魔数校验并在更新成功后清理旧头像文件；`wf_approval_record` 增加 `(tenant_id, operation_id)`
  唯一键作为并发审批操作最终仲裁
- 看板趋势与定时任务/站内信事务一致性：`DashboardService.trend` 在 6 次聚合查询前先钳制 `days` 至
  `[1,90]`，避免超大天数触发全历史扫描与 DATETIME 溢出；`JobService.update` 先落库 PAUSED 中间态再取消旧调度，
  消除 DB 失败时的「假运行中」；`JobExecutor.recordResult` 将计数自增、状态刷新与执行日志纳入同一短事务，
  并在提交后触发下游 DAG；`MessageService.doSend` 延迟到事务提交后推送未读提醒，杜绝幽灵角标
- 可观测中心子组件代次与卸载守卫：`AlertTab`、`AlertRuleTab`、`TraceTab`、`KafkaTab`、
  `IdempotencyTab`、`NPlusOneTab`、`TenantMetricsTab` 的列表/统计加载统一引入 `loadSeq`
  （`TraceTab` 指标加载另设 `metricSeq`），并在 `onBeforeUnmount` 作废旧在途响应，
  防止连续查询或切换 Tab 时旧响应覆盖新状态/误改权限拒绝态
- 日志与监控页面请求代次：`LoginLogView` / `SmsLogView` / `NotificationRecordView` /
  `IdempotencyRecordView` 的明细+摘要并行加载、`OnlineUserView` 的自动刷新/手动查询与限制列表、
  `RuntimeMonitorView` 的在线统计/会话/异常日志均引入请求代次，并在组件卸载时作废旧在途响应，
  防止筛选/翻页时旧响应交叉覆盖新状态或误关新请求 loading
- 前端契约与分页逻辑：`PostView` 新建态隐藏后端不支持的 `status` 字段并仅编辑态提交；
  `CategoryView` 父栏目候选仅排除当前节点及其后代，恢复合法的上级/祖级/兄弟候选；
  `OnlineUserView`/`PostView`/`UserView`/`TenantView` 切换每页条数时重置页码至 1，
  防止落到越界空页；`ApiDocView` 过滤 OpenAPI path 下的 null 操作对象避免 computed 崩溃
- 异步投递与调度补偿可靠性：`NotificationService.flushDigestRows` 将摘要删行异常纳入容错，
  避免已投递摘要的清理失败穿透原通知请求并中断后续聚合行；`JobDagService.triggerReady`
  在下游状态落库失败时撤销已注册的 Quartz 调度，消除脱离 DAG 依赖的孤儿触发器；
  `AlertRuleService.evaluateRule` 在收件箱注入/分发失败时回退 `firing` 边沿，
  使下个采样周期可重试，避免持续越限期间告警永久丢失
- 原生统计与登录限制写入租户隔离：`FileService.stats`、`IdempotencyRecordService.summary` 的
  `lastCreatedAt`、`NotificationDigestService.deleteIfUnchanged` 与 `LoginRestrictionService`
  限制/下线/解除写条件统一经 `SqlWriters.withTenant` 装饰，解除前另按当前租户校验目标用户存在性，
  封堵跨租户统计泄漏与跨租户解除登录限制
- 前端验证码竞态与定时器生命周期：`LoginView.fetchCaptcha` 引入请求代次并在卸载时作废在途响应，
  防止旧验证码覆盖新验证码；`MenuView` 50ms 滚动补试与 `Sidebar` 210ms 折叠滚动定时器
  纳入句柄管理并在组件卸载时清理
- 前端流程、待办与用户表单状态：`WorkflowDesigner` 发布后同步拉取已发布设计快照、取消发布后清空，
  修复受让人预览与按钮态滞后；`TaskView.load` 隔离可选的用户候选加载失败，避免主待办列表空白；
  `UserView` 监听已选角色/部门变化并同步收紧主角色/主部门，防止提交旧 ID 或缺失主值
- OAuth2 同意回跳与日志脱敏：`OAuth2ConsentEndpoint` 复核客户端有效性及 `redirect_uri` 白名单，
  允许/拒绝响应均回传服务端验签后的 `redirect_uri`/`state`，`ConsentView` 仅据此跳转，
  封堵未验签 `consent_token` 引发的开放重定向；`utils/logger.js` 统一脱敏 Bearer/JWT/敏感键值，
  避免 AxiosError 将访问令牌打印至控制台，并补充 `logger.test.js`
- 监控与通知/短信统计摘要租户隔离：`MonitorService.onlineSummary/errorSummary`、
  `NotificationRecordService.summary`、`SmsRecordService.summary` 的原生统计查询统一经
  `SqlWriters.withTenant` 装饰 WHERE，与对应分页查询保持同一租户作用域
- 登录日志与审批受让人解析租户隔离：`LoginLogService.summary/listForExport` 的原生统计/导出查询
  与 `AssigneeResolver` 全部角色/部门/用户关联查询统一经 `SqlWriters.withTenant` 装饰，
  封堵强制多租户下跨租户读取登录日志或错派审批受让人；跨全租户的日志留存清理保持平台口径
- 实时网关握手容量原子化：`GatewayNode.onHandshake` 将单节点连接上限判定移入 `handshakeLock`
  并与注册同锁执行，消除并发握手同时通过锁外检查突破 `maxConnectionsPerNode` 的竞态；
  满容时仍允许同用户重连顶替旧会话
- JWT 密钥引导顺序与 WebSocket 握手撤销语义：`JwtProvider` 移除构造期缓存的临时密钥并补齐
  `@DependsOn("secretBootstrap")`（`RsaKeyProvider` 同步补齐），避免 vault 模式下签发密钥与
  解码密钥不一致；`JwtHandshakeAuthenticator` 校验 `token_use` 与 `tokenVersion`，
  登出/改密/权限变更后旧 JWT 无法再建立实时连接
- OAuth2 令牌用途隔离与同意重放加固：访问令牌、授权码与 `consent_token` 均写入
  `token_use` 声明，RS256 资源服务器解码器与 `JwtAuthConverter` 仅接受 `access_token`，
  封堵授权码/同意令牌冒充 Bearer 访问令牌；OAuth2 用户令牌与授权码补齐 `tid` 租户声明，
  避免统一回落平台租户 0；`OAuth2ConsentEndpoint.consumeJti` 达上限时撤回占位并 fail-closed，
  不再删除本次占位导致一次性约束失效
- 运营总览趋势竞态：`OpsDashboardView.loadTrend` 按请求代次与 `days` 快照回填，
  快速切换 7/14/30 天窗口时旧响应不得覆盖图表与错误态
- 系统配置与监控前端代次：`RealtimeView.refreshPreview` 按表单实例隔离预览代次，
  `ConfigView.onRead`、`ConfigCenterView.load`、`RuntimeMonitorView.loadSamples`
  按请求代次与目标键/前缀/时间范围校验后回填
- 工作流前端请求代次：`InstanceView.onProcessChange` 校验目标 `processKey` 与代次，防止旧流程设计覆盖新表单；
  `WorkflowMonitorView.loadVersions` 与 `InstanceAdminView.load` 丢弃过期版本链/列表响应
- 通知摘要并发与丢消息治理：`NotificationDigestService.enqueue` 捕获多实例并发首插的
  `DuplicateKeyException` 后回读胜者行合并条目，避免 500 与消息丢失；
  新增 `deleteIfUnchanged(id, itemCount)`，阈值刷新与兜底 Job 仅在条目数未增长时删行，
  投递期间新入队条目保留至下一轮
- 告警评估与配置变更竞态：`AlertRuleService` 引入配置代次与共用状态锁，
  `update/delete/setEnabled` 递增代次并重置边沿状态；采样期间规则被变更时评估线程丢弃旧配置结果，
  不再 `putIfAbsent` 重建已移除状态而按废弃阈值误触发
- 报表统计租户口径统一：`ReportService.statCondition` 与 `baseCondition` 移除硬编码 `tenant_id=0L`，
  改由 `SqlWriters.withTenant` 按当前租户作用域生成条件，使原生聚合查询与 `SqlWriters.count` 口径一致
- 定时任务读写租户口径统一：`JobExecutor.incrementRunCounters`、`SqlJobDagAdapter.setRunning/setStatus`
  经 `SqlWriters.withTenant` 装饰；`JobService.logs/buildCondition` 移除硬编码 `tenant_id=0L`，
  改由 `SqlWriters.page` 统一注入当前租户过滤，修复非 0 租户读不到本租户任务与日志
- 工作流扩展表原生更新租户隔离：`WorkflowService` 的转办/委派/办结委派/认领/任务完结/实例状态刷新
  与 `WorkflowInstanceAdminService` 的改派/迁移共 9 处 `dsl.update` 统一经
  `SqlWriters.withTenant` 装饰，封堵强制多租户下凭 Flowable 全局 taskId 跨租户改写审批状态
- 看板模板与 IM 已读游标写入隔离：`DashboardTemplateService.view` 与 `ImMessageService`
  已读游标更新补齐 `SqlWriters.withTenant`（含 `notDeleted`）装饰，
  与文章/公告/文件/站内信计数写入保持同一隔离口径
- 计数与已读写入的租户隔离加固：`FileService.download`、`AnnouncementService.get`、
  `AnnouncementReadService.markRead`、`MessageService.markRead/markAllRead` 的原生 `dsl.update`
  统一经 `SqlWriters.withTenant`（并按表追加 `notDeleted`）装饰 WHERE，消除原生更新绕过
  `tenant_id` 过滤跨租户改写计数/回执状态的隐患
- 审计日志查询竞态治理：`OperationLogView.load` 引入请求代次并贯穿 offset/keyset 两路分页，
  过期响应不得改写 `rows`/`summary`/`loadError`/`cursorStack` 或触发游标模式切换；
  `openTrace` 丢弃过期链路详情响应
- 模板/表单/字典竞态治理：`NotificationTemplateView` 的预览变量、渲染预览与发送变量按目标模板代次回填；
  `FormSubmissionManageView.openDetail` 丢弃过期的提交详情；`DictView.loadData` 校验
  `dictTypeCode === selectedType.dictCode`，防止旧字典项覆盖新类型并误写入别的类型
- 审批与回执竞态治理：`PortalView` 的门户汇总与审批详情、`AnnouncementView` / `StationMessageView`
  的详情与已读回执统计/列表/催办补请求代次及目标对象一致性校验，
  避免连续切换行或筛选/翻页时旧响应覆盖当前弹窗内容
- 权限配置竞态治理：`RoleView` 的角色编辑与数据权限弹窗、`PermissionPolicyView` 的数据范围与字段权限列表、
  `DataScopeView` 的角色数据范围列表在请求回填前校验代次与目标 `roleId`，
  封堵快速切换角色导致旧响应覆盖新表单并把 A 角色权限写入 B 角色的越权风险
- 前端请求代次与竞态治理：`CodegenView` 为选表元信息与生成预览加请求代次；
  `ArticleView` 为列表/编辑/详情加代次隔离；`DashboardTemplateView` 为列表/编辑/预览加代次并清理陈旧预览；
  `JobListView` 为列表与日志抽屉加代次，消除筛选、翻页与自动刷新竞态；
  `ScaffoldView` 支持重置作废在途生成；`NotificationBell` 为汇总/近期列表/全部已读加代次，
  避免旧响应覆盖新状态与误报角标
- 代码生成与 AI 建表健壮性：`CodeTemplates` 为生成的 `*Query` / `*Controller` / `*Service` /
  `*ServiceImpl` 补齐 `BigDecimal` 与 `java.time` 按需 import（修复含小数/日期列的生成源码无法编译）；
  `DdlRenderer` 对列注释做 MySQL 字符串字面量转义，防止模型输出含单引号时截断或注入 DDL；
  `ChaosService.arm` 与 `ChaosFault.shouldTrigger` 拒绝/忽略 `NaN`/`Infinity` 概率，
  封堵非有限概率绕过 0~1 校验
- 租户隔离边界：`TenantOverviewController.overview` 补齐 `@TenantIgnorable` 旁路声明，
  修复强制租户隔离开启时跨租户运营总览（每租户数据量/用户数/存量自检）恒为 0 的问题；
  `CmsArticleService.incrementViewCount` 改经 `SqlWriters.withTenant` + `notDeleted`
  装饰 WHERE 条件，封堵浏览计数绕过隔离跨租户写入与更新已删除文章
- 报表按日下钻窗口收敛：`ReportService.drill` 在 `TIME_DAY` 下钻时把基础时间过滤条件
  与序列分桶一并收敛至所选日期，修复此前「小时序列」实际为整段窗口按小时号合计、
  且返回窗口与明细范围不一致的问题
- 机构与流程催办一致性：`OrgService.create` 补齐父机构存在性校验（与 `update` 同口径），
  拒绝非 0 且不存在的 `parentId` 产生悬空引用与错误 `ancestors`；
  `WorkflowMonitorService.remind` 将推送延至事务提交后（回滚不再产生幽灵提醒），
  `operation_id` 追加随机短码避免同毫秒并发催办冲突
- 工作流扩展表与摘要兜底：`WorkflowService` 在 `completeTask/resolveDelegate` 流转后同步补建
  新活跃任务的 `wf_task_ext` 行（`saveTaskExt` 改为幂等），修复多节点流程后续节点在待办/已办/
  监控/改派视图全面失真；`NotificationDigestJob` 仅在摘要投递成功时删行，
  渠道异常时保留聚合行待下轮重试，与阈值刷新路径一致，防止通知永久丢失
- 表单/脱敏缓存一致性：`FormDefinitionService` 写操作改为事务提交后失效并增加缓存失效代次屏障，
  杜绝提交前清空被并发回源旧定义回填（停用表单仍被渲染/接受提交）；`MaskStrategyService`
  在 `activeStrategies` 回源回填前校验 `cacheVersion` 且 `refreshCache` 先递增代次再清空，
  防止脱敏策略变更被旧读覆盖
- 文件去重与异步通知一致性：`FileService.deleteOne` 在提交后回调中复核最新引用数再删物理文件，
  封堵秒传并发插入与删除的事务竞态导致新记录指向已删文件，并吞掉清理异常避免影响主流程；
  `NotificationService.dispatchAsync` 超时时显式中断后台投递线程并标记超时，使退避等待尽快退出、
  排队任务不再启动投递，避免调用方重试造成重复发送
- 缓存回填与心跳内存边界：`TokenVersionCache` / `ConfigService` 增加失效代次屏障，
  拒绝「回源旧读」在 bump/写失效后回填覆盖新值；`HeartbeatThrottle` 在 2 周期陈旧清理
  后仍超 `MAX_ENTRIES` 时按最早心跳时间强制淘汰，封堵突发新 deviceId 的内存无界增长；
  扩充 `HeartbeatThrottleTest`（1 例）并新增 `TokenVersionCacheTest`（1 例）
- 出站安全边界与 OAuth2 防滥用：抽出 `common.net.OutboundUrlRules`（静态协议/主机/私网 IP 校验 +
  DNS 全记录公网校验），告警分发与通知机器人适配器（Webhook/钉钉/企微）复用并禁用 HTTP 重定向，
  封堵消息自带 `webhookUrl` 的 SSRF；`RateLimitFilter` 的 `/oauth2/token` 限流键移除客户端可控
  `client_id` 防配额放大；`OAuth2ConsentEndpoint` 按 `jti` 一次性消费 consent_token 防有效期内重放；
  新增 `OutboundUrlRulesTest`（2 例）
- 定时任务并发与终态一致性：`JobService` 的 `update/start/pause/delete` 串行化，
  消除并发启动 ONE_TIME 任务生成随机引用导致旧触发器成为孤儿、重复执行的问题；
  `JobExecutor` 在 ONE_TIME 成功置 `COMPLETED` 时同步清空过期 `scheduler_ref`
  （此前仅失败分支清空），避免后续暂停/重启引用已销毁触发器
- 有序 Kafka 消费内存边界：`OrderedKafkaConsumer` 的版本去重表（10 万）、位点失败计数表（2 万）
  与内存死信表（500）由无界 `ConcurrentHashMap` 改为有界访问序 LRU 淘汰，
  复合读写在同一锁内完成，避免长跑 key 基数或毒消息堆积引发 OOM；
  新增 `OrderedKafkaConsumerTest`（1 例）
- 告警评估引擎：`MetricSampler` 新增 `sampleAll()` 供一轮规则评估复用单次 CPU 快照
  （含 200ms 睡眠）与错误日志聚合查询，消除 R 条规则串行阻塞 200ms×R；
  `AlertRuleService` 一轮评估只采样一次并将 `BreachState` 改为不可变 record + `compute`
  原子迁移，清理已删除规则状态防止内存无界增长，规避调度线程与规则 CRUD 并发字段撕裂；
  新增 `AlertRuleServiceTest`（1 例）
- 监控安全边界：`AlertRuleRules` 新增 WEBHOOK URL 静态校验（仅允许无凭据公网 http/https，
  拒绝 localhost/内网后缀与私网/环回/链路本地 IP 字面量）并在 `validate` 中强制生效；
  `AlertDispatchService` 出站前解析全部 DNS 记录校验公网 IP、禁用自动跟随 302 重定向，
  封堵告警渠道配置触发的 SSRF 与 DNS 重绑定；新增 `AlertRuleRulesTest`（4 例）
- 监控写权限分离：`MonitorController` 手动采样/清缓存、`NPlusOneController` 清空留存、
  `AlertInboxController` 清空收件箱改由独立 `system:monitor:operate` 保护，
  不再与 `system:monitor:read` 共用；同步修正 `dml.sql` 对应接口资源权限码
- 实时网关序号空间：`GatewayNode.onFrame` 的上行 DATA 帧改用 `Session.nextUplinkSeq()` 独立序号空间，
  不再消耗下行 `nextSeq`，避免客户端按 `EnvelopeRules.gapAfter(lastAcked, seq)` 判定虚假空洞、
  反复触发补洞/重传与 ACK 水位错乱；新增 `SessionTest`（1 例）
- 自定义工作流：`BpmnWorkflowBuilder` 的 SERVICE/CC 节点由 `IMPLEMENTATION_TYPE_CLASS` + FQCN
  改为 `IMPLEMENTATION_TYPE_DELEGATEEXPRESSION` + `${genericStepDelegate}` / `${ccStepDelegate}`，
  修复 Spring 管理的带参构造委托在 Flowable 反射无参构造时必然实例化失败、流程卡死的问题；
  新增 `BpmnWorkflowBuilderTest`（1 例）
- 前端组件数据流与异步竞态：`FormDesigner` 深度同步监听 `fields`/`title`，修复属性面板修改
  标签/必填/正则/选项/显示条件不 emit `update:modelValue` 导致 Schema 静默丢失；
  `DynamicForm` 改用本地响应式模型副本 + 深监听 emit 新对象，消除原地改写 prop 与
  `resetFields` 遗漏条件隐藏字段；`ReportPanel` / `DrillDrawer` 增加请求代次锁防旧响应覆盖；
  `Topbar` 公告滚动暂停时停止 RAF、改用组件 ref 测量并同步清理
- 前端安全与状态隔离：`notificationLink.parseNotificationLink` 拒绝反斜杠与控制字符，
  封堵 `/\evil.example.com` 经 WHATWG URL 归一化形成的开放重定向；`setAuth`/`clearAuth`
  动态复位实时通道单例并清理 `stateListeners`，防止旧 JWT 的 WebSocket 存活与新会话串台；
  `formSchema` 数值条件比较前判空、正则拒绝嵌套量词与超长模式（ReDoS 防护）并限制校验输入长度；
  `MenuTree` 目录 index 改为路径唯一值、递归传递祖先集合与深度上限防环防重复；
  扩充 `notificationLink.test.js` 与 `formSchema.test.js`（4 例）
- 可观测性与并发安全：`OtlpSpanExporter` 改为有界队列（512 批）+ 单一守护线程异步导出，
  消除 Collector 故障时每个请求在过滤器 finally 中同步等待至超时打满 Tomcat 线程池的风险；
  队列满计数丢弃、连续失败指数退避（上限 5s）、`@PreDestroy` 中断线程；
  `JwtProperties.resolveSigningKey/resolvePreviousSigningKey` 加 `synchronized` 与 volatile 双检，
  消除首次并发调用生成两把不同随机临时密钥导致 token 校验失败的竞态；
  `RedisRateLimiter` 记录各 key 实际窗口长度供 `currentCount` 观测，修复硬编码 60s 窗口；
  新增 `OtlpSpanExporterTest`（1 例）
- 前端异步与生命周期：`http.js` 401 处理改为单次幂等守卫，避免并发 401 造成
  `/login?redirect=/login?...` 嵌套跳转与重复清理会话，登录接口 401 不触发会话过期流程；
  `requestRaw` 改为透传完整 axios 配置（signal/timeout/validateStatus/onUploadProgress）；
  `FormDefinitionView` 与 `ImConversationView` 增加请求代次防旧响应错配，撤回失败不产生未处理拒绝；
  `MaskStrategyView` 预览加代次锁与卸载失效；`BaseChart` 增加 disposed 守卫与 ResizeObserver 可用性检查；
  `RuntimeMonitorView` 手动采样后刷新趋势图；`CodegenView` 复用 `saveBlobFromResponse` 统一下载；
  新增 `http.test.js`（3 例）
- 文件存储与日志/路由安全：`FileStorageService.resolve` 增加符号链接真实路径校验、
  `store` 使用 `NOFOLLOW_LINKS` 防越界读写；`FileService.deleteOne` 将物理删除延至事务提交后，
  避免回滚/秒传竞态删除仍被引用的文件；`MultiRegionRouter` 切换租户时保留
  `platformAdmin`/`bypass` 作用域标记；`JsonLogEncoder` 兜底路径改用 Jackson 序列化，
  统一 `\n` 行尾，消除非法 JSON 与换行日志注入；新增 `MultiRegionRouterTest` / `JsonLogEncoderTest`（2 例）
- 数据权限与缓存一致性：`UserService.listKeyset` 补齐 `@DataScope`（此前无条件追加
  `DataScopeConditions.of`，无数据权限上下文时恒假导致游标分页恒空）；`ConfigService`
  写操作改为 `afterCommit` 失效缓存、`forceRefresh` 构造完整 Map 后整体替换引用消除半重建视图；
  `MaskStrategyService` 写操作在提交后全量失效各租户缓存（此前仅失效租户 0，非 0 租户策略变更不生效）；
  `EventPublishers` 新增 `runAfterCommit(Runnable)` 并补回归单测（共 1 例）
- 前端门禁脚本：新增共享词法工具 `gate-js-lib.mjs`（等长空白替换、字符串感知的
  `stripJsComments` / 分块 `stripVueComments`），修复 `i18n-leak-scan.mjs` 与 `check-sfc.mjs`
  因字符串内 `//`、`/*` 提前截断注释状态而静默放行、注释文案误报的问题；
  `i18n-leak-scan.mjs` 校验目标目录存在性；`check-bundle-budget.mjs` 对 index.html
  引用但缺失的首屏 JS 产物直接失败（原按 0 字节计入导致静默通过），并对引用去重；
  修正 `check-java-hygiene.py` 文档字符串转义告警与 `check-all.py` H10–H15 说明
- 前端分页查询：`FileManagementView` / `IdempotencyRecordView` / `LoginLogView` /
  `NotificationRecordView` / `NotificationTemplateView` / `SmsLogView` 的筛选框回车事件由
  `load` 改为已有的 `onSearch`（重置 `page=1`）；`UserView` / `PostView` / `TenantView` /
  `OnlineUserView` / `AnnouncementView` / `StationMessageView` / `RuntimeMonitorView`
  补齐 `onSearch*` 包装并替换筛选/查询入口，避免在第 N 页改条件后查询空页；
  `OnlineUserView.load` 严格按 `silent === true` 判定静默刷新，消除分页参数被误当作 silent；
  `InstanceAdminView` 改派/迁移成功后刷新实例列表；`check-sfc.mjs` 新增 S5 门禁防回归
- 框架资源与故障注入：`DataSourceRegistry.destroy` 补 `@PreDestroy`（此前 destroy 无任何调用方，
  Hikari 连接池在容器关闭时泄漏），构造中途失败时关闭已创建的连接池；`ChaosFilter` ERROR 响应
  对 `description` 做 JSON 字符串转义，避免引号/反斜杠/控制字符生成非法 JSON；
  `ChaosService.arm` 限制 `latencyMillis` 0~60000 与 `errorStatus` 400~599；
  新增 `DataSourceRegistryTest` / `ChaosFilterTest`（4 例）
- 安全限流与内存边界：`HeartbeatThrottle.tryAcquire` 改用 `ConcurrentHashMap.compute` 原子判定与
  更新，消除 check-then-act 并发重复心跳写库；`InMemoryRateLimiter` 增加 `MAX_BUCKETS=20000`
  桶数上限与过期窗口/最旧桶淘汰（保护当前 key），防止随机 IP 请求造成无界增长；
  `ReplayNonceService` 在 TTL 内突发时按最早过期时间强制淘汰并保护本次 nonce，保证规模不超 `maxSize`；
  新增 `HeartbeatThrottleTest` / `InMemoryRateLimiterTest` / `ReplayNonceServiceTest`（8 例）
- 多租户隔离：`JwtProvider.generateAccessToken` 补签 `tid` 声明（与 `TenantProperties.claimName`
  对齐），`JwtAuthConverter` 按数值/数字字符串解析 `tid` 写入 `CurrentPrincipal.tenantId`
  （旧令牌缺失回落 0），修复租户隔离开启时所有 JWT 均落入平台租户 0 的问题；新增 3 例单测
- 编译与门禁：`SqlStatement.seek` 的 `"(?i)\s+(ASC|DESC)$"` 单反斜杠非法 Java 转义修正为
  `"\\s+"`（否则 `scaffold-common` 无法 javac 编译）；`check-java-hygiene.py` 新增 H15
  静态检查拦截同类字符串非法正则转义
- 通知异步投递：`NotificationService.dispatchAsync` 超时后同步取消底层 `supplyAsync` 任务
  （`orTimeout` 原本只结束外层 future），减少调用方超时重试与后台继续投递叠加导致的重复发送
- 通知聚合并发：`ddl.sql` 补齐 `sys_notification_digest` 的 `uk_user_channel_type(user_id, channel, msg_type)`
  唯一键（代码注释早已声明但 DDL 缺失），新增 `db/upgrade/V1.1.0__notification_digest_unique_key.sql`
  存量库幂等升级脚本；`NotificationDigestService.enqueue` 增加 64 条按聚合键分条锁防止同 JVM
  并发「先查后插」重复建行；同步更新 `db/init/README.md`
- 调度一致性：`JobService.start` 在 Quartz 注册成功但数据库状态落库失败时撤销本次调度注册，
  避免残留仍会触发的孤儿任务；抽出 `cancelRegisteredRef` 复用取消逻辑
- 并发安全：`OrderedKafkaConsumer.start/stop` 加实例锁消除重复 worker 与仅中断最后一个 worker 的泄漏；
  `GatewayNode` 握手注册以 `handshakeLock` 序列化 `registry.register`、旧会话摘除与 `sessions.put`，
  消除同用户并发重连产生幽灵会话与通道泄漏
- 事务事件一致性：新增 `common.event.EventPublishers.publishAfterCommit`，`UserService` 禁用事件
  调整至角色/部门校验之后且事务提交后发布，`CmsArticleService` 发布事件改为提交后广播，
  消除回滚后仍踢下线或下游消费未落库文章的问题；新增 `EventPublishersTest`（2 例）
- CI 与版本门禁：CI 的 SFC 扫描改用 `find -print0 | xargs -0`，消除含空格路径分词；
  `check-version.py` V2 按 `<dependency>` 块独立提取字段（与元素顺序无关），
  V5  jar 版本扫描扩展至 `docs/*.md` 全量文档
- 质量门禁：`check-cluster-layout.py` 移除 36 簇硬编码快照，改为实时解析
  `docs/DIRECTORY.md` §4 六张簇表并校验 6 模块 56 簇的磁盘一致性；同步修正文档说明
- 质量门禁：`check-java-hygiene.py` 将 H12/H13 由文件级放行改为逐处构造点校验
  （URLClassLoader 创建后须 close、压缩/文件流/Reader/ZipFile 须位于 try-with-resources），
  H10 豁免 docstring 推荐的 `ThreadLocal<SimpleDateFormat>`
- 质量门禁：`check-directory.py` 收紧 D2/D3（按一级模块归属、剥离注释、校验启动类存在）、
  D4（views 前缀带尾斜杠）、D5（动态 import 解析至真实文件且限于 views/layout、支持反引号）、
  D6（根 CHANGELOG.md 纳入死链扫描）
- 质量门禁：`check-permission.py` 剥离注释/文本块、限定主源码并支持 `hasAnyAuthority` 多值；
  `check-naming.py` N4 覆盖双引号与 `hasAnyAuthority`，`_line_of` 修正末行无换行时的截断
- 质量门禁：`check-api-contract.py` 补齐反引号模板字符串 URL（前端引用 184→273 条）与
  `request({method,url})` 对象式调用的 HTTP 方法推断，frontend_only 判定由「路径命中」收紧为
  「逐方法核对」，消除 GET/POST 同路径假阴性；同步更新脚本口径文案
- 路由鉴权：路由守卫改为 async，在菜单未加载时先 `await loadMenus()` 再判定，
  `isRouteAuthorized` 对未加载状态亦 fail-closed（公共页除外），消除硬刷新/直达深链
  在 AppLayout 挂载前绕过菜单鉴权；同步更新 `routeAccess.test.js`
- 前端并发与生命周期：`FormPilotView` 表单 Schema/提交列表增加当前 code 校验，
  `MicroFrontendHost` 增加挂载代次锁与过期子应用卸载；`MaskStrategyView` 预览防抖定时器在卸载时清理；
  `Topbar` 公告滚动 rAF 仅在有溢出公告时运行并在卸载时取消；`IconPicker` 补齐中文关键字搜索
  （抽出 `utils/iconSearch.js`）；新增 `iconSearch.test.js`（2 例）
- 前端契约与状态：`tenantGovernance.js` / `tenant.js` 对后端裸 List/Map 响应改用 `requestRaw`，
  修复总览恒空与已执行的跨租户归位/迁移被误报失败；`ReportPanel.vue` 补上已绑定但未定义的
  `onFilterChange`，恢复时间范围筛选即时刷新；`auth.loadMenus` 引入请求代次与 token 校验，
  防止旧会话在途菜单覆盖新会话；新增 `auth.test.js`（2 例）
- 审计事务：`AuditLogService` 将线程级审计缓冲升级为按事务同步器归属的缓冲栈，
  修复 `REQUIRES_NEW` 内层已提交审计并入外层缓冲、外层回滚时一并丢失的问题；
  新增 `AuditLogServiceTest` 嵌套事务回归
- 可观测性：`TenantInterceptor` 将租户 ID 写入请求属性，`OtlpTracingFilter` 在
  `TenantContext` 被 afterCompletion 清空后仍可读取，修复 HTTP span / 租户指标恒无租户维度；
  `SpanRecorder` 将缓冲与状态计数纳入同一锁，消除 `clear` 与并发 `record` 的计数不一致；
  新增 `SpanRecorderTest`（1 例并发回归）
- 实时协议：`FrameCodec.decode` 将 `Envelope` 构造期字段校验异常与空帧统一转为
  `CorruptFrameException`，避免非法 timestamp / 空白 msgId / 空白 key 穿透
  `GatewayNode.onFrame` 的 4003 协议拒绝与会话清理；新增 `FrameCodecTest`（1 例）
- 导入安全：`XlsxDataReader.unzip` 增加压缩输入 16 MiB / 单条目解压 32 MiB / 累计解压 64 MiB /
  2000 条目上限，消除 ZIP 炸弹堆 OOM；`parseSheet` 修正内联富文本多个 `<r><t>` 仅保留末段的问题
  （与共享字符串拼接语义对齐）；新增 `XlsxDataReaderTest`（2 例）
- OAuth2 安全：`OpenApiClientRules.isValidRedirectUri` 改用 `URI` 严格解析（拒绝 userinfo、fragment、
  非层次 URI），`isRedirectUriAllowed` 对存量空白名单亦先校验语法，修复
  `http://127.0.0.1:8080@evil.com/cb` 主机混淆绕过；前端抽出 `utils/oauth2Redirect.js` 同步校验
  并修正同意页 `onDeny` 未通知后端、未验证展示用回调地址即跳转；新增前后端回归单测（3 + 3 例）
- 认证安全：匿名验证码端点纳入按 IP 限流（`RateLimitFilter`），`CaptchaService` 增加过期条目定期清理与
  `auth.captcha.max-pending`（默认 10000）内存容量上限，消除无限请求导致 OOM；新增 `CaptchaServiceTest`（3 例）
- 后端：`CsvExporter` 公式注入防护补齐「前导空白 + 公式前缀」与「无数字的 -./+. 视为非数值」边界，新增 `CsvExporterTest`（2 例）回归
- 前端：`formatStat` 拦截空白串/非有限数值并钳制小数位，`color.js` 非法十六进制回落黑色，
  `routeAccess` 菜单树成环守卫，通知中心 link 抽出 `parseNotificationLink` 容错解析（非法 percent 编码与协议相对链接）；
  新增 3 个测试文件与 1 例回归，前端单测 46→57。
- 质量门禁：`gate_lib` 剥离器支持字符字面量（`'\"'` 不再误开字符串状态）；`check-all.py` 校验未知步骤名并恢复脚本行为回归；
  `check-version.py` 消除缺失 `package.json` 崩溃与版本前缀误命中；`check-directory.py` 将根 `CHANGELOG.md` 纳入死链扫描；
  文档与 CI 注释统一为 8 步门禁口径。
- 安全：租户覆盖头仅平台管理员可生效、写请求强制当前租户；数据权限/字段脱敏 fail-closed；
  幂等唯一键与并发抢占；OAuth2 授权码/刷新令牌原子兑换、自省鉴权与账号状态守卫；登录失败计数原子化。
- 基础能力：脱敏正则分组与嵌套 JSON 容器、XFF 末端错误校验、XLSX 非法字符/非 BMP 字符、
  配置快照白名单绕过、缓存 loader 重入、树成环、LIKE 通配符、非法 keyset 游标 500、
  BigDecimal 精度、熔断半开并发探针。
- 业务：工作流归属校验/委派/迁移约束、任务 DAG 空 ID 与一次任务失败状态、CMS 栏目环、
  IM 已读游标与提交后发事件、告警规则重置边沿、Kafka 毒消息回滚水位、实时网关限流/熔断、
  导出/导入大小上限、通知摘要失败保留、租户归位租户状态校验。
- 前端：9 处模板字符串误用、图表 option 污染、Topbar 响应式偏移、详情路由越权、表单设计器字段丢失、
  Profile hash 切换、权限策略默认 ALL、空数值边界单测预期。
- CI：backend job 显式启用 `-Pcoverage verify` 生成 JaCoCo XML；coverage-gate 按聚合口径校验并输出
  弱模块清单，修复此前下载不到覆盖率制品而失败的问题。
- 文档：同步模块数 15、当前测试/初始化脚本口径、已落地扩展模块与演进状态。
- 配置中心：快照敏感键脱敏升级为可配置正则（`app.config-center.sensitive-key-pattern`），
  覆盖 `pwd`/`accessKeyId`/`privateKey`/`authorization`/`license` 等键名，正则非法时 fail-closed 全量脱敏；
  补充自定义键与非法正则回归单测。
- 插件运行时：增加 jar ≤64 MiB、清单 ≤1 MiB、单插件扩展条目 ≤200 的资源上限；
  `Class.forName` 关闭初始化，避免未通过 `ExtensionPoint` 校验的类提前执行静态块；
  补充清单超限回归单测。
- 质量门禁：重写 `check-api-contract.py`，扫描全部 `@RestController`（含 `*/api/`）、
  按 HTTP method 区分重复注册、解析路径常量与代码生成器模板排除、剥离前端注释并归一化
  `${id}` 与动态拼接路径；后端识别路由 56→370 条、frontend_only 140→0、duplicate 8→0；
  `check-all.py` 将契约步升级为第 8 步硬性 strict 门禁，同步更新现行文档口径。
- 存量库升级：新增 `db/upgrade/V1.1.0__idempotency_unique_key.sql`，提供冲突预检、
  可选去重与 `information_schema` 幂等守卫，补齐 `sys_idempotency_record` 唯一键；
  同步更新 `db/init/README.md` 升级说明。
- 异常处理：`GlobalExceptionHandler` 增补 `IllegalArgumentException → 400 VALIDATION_ERROR`
  映射，避免游标非法、上传文件结构损坏等调用方错误被兜底为 500；异常明细仅写日志。
- 前端工程治理：`.eslintrc.cjs` 将 10 条纯格式化规则明确交由 Prettier 处理，
  ESLint 仅保留质量/正确性规则；告警由 6998 条降至 23 条真实质量问题。
- 前端缺陷修复：`AlertRuleTab` 表单误把规则表格数组 `rules` 绑定为校验规则，改用
  `rulesValidator` 恢复必填与 Webhook 地址校验；`connectivity.js` 接入
  `OFFLINE_AFTER_FAILS` 连续失败计数，避免偶发抖动导致状态闪断，并补 3 例单测。
  `ReportPanel.vue` 移除无指令的孤立 `<template>` 包裹；清理 14 处未用导入/变量，
  8 处直接 `console` 收敛到 `src/utils/logger.js`；`npm run lint` 启用 `--max-warnings 0`。
- 性能回归防护：新增 `scripts/check-bundle-budget.mjs` 与 `npm run budget`，
  对首屏 JS（≤1.5 MiB）、最大单 chunk（≤1.0 MiB）、全量 JS（≤3.5 MiB）设预算，
  并在 CI 前端生产构建后执行；当前实测 1201.0 KiB / 942.7 KiB / 2.53 MiB。
- 插件完整性与审计：`PluginManager` 计算并记录 jar SHA-256，新增
  `loadPlugin(jar, expectedSha256)` 在加载前做常量时间摘要校验；加载/失败/卸载发布
  `PluginLifecycleEvent`（缺省 no-op，不破坏现有装配），补充生命周期回归单测并更新 `EXTENDING.md`。
- 质量门禁：新增 `check-java-hygiene.py`（H10–H14，扫描 1021 个主源码文件），
  守护 static SimpleDateFormat、printStackTrace/System.out、URLClassLoader 未关闭、
  压缩/文件流未使用 try-with-resources 与安全模块弱随机源；`check-all.py` 升级为 8 步全硬性门禁。
- 前端路由鉴权：`authState` 增加 `menusLoaded` 区分「未加载」与「已加载无授权」，修复菜单为空时
  fail-open；抽出 `utils/routeAccess.js` 按同模块菜单权限前缀放行 `/workflow/designer/:id`，
  修正设计器死路由并补 4 例单测。
- 前端数据与导出：`csv.js` 中和 `=+-@` 与前导控制字符的 Excel 公式注入；`connectivity.js`
  对齐后端 `Locale.toLanguageTag()`（`zh-CN`/`zh_CN`）消除恒为 degraded 的误判；
  抽出 `utils/httpError.js` 解析 blob 型错误响应中的 `Result.message`，补 10 例单测。

### Changed

- 父 POM 覆盖率 profile 改为只生成报告，聚合阈值判定统一收敛到 CI coverage-gate；
  逐模块硬阈值留待安全模块补测后恢复。
- `scaffold-extension` 纳入模块白名单/DAG；`plugin.*` 包从 common 迁移到独立模块，
  `PluginAutoConfiguration` 迁移到 `com.acme.scaffold.plugin.config`。

## [1.1.0] - 2026-11-18

主题：**工程可信度恢复**（部署制品出库、质量门禁与 CI 重建、测试覆盖重建立项、版本治理统一）。

### Removed（移出交付范围）

- `java-admin-framework/monitoring/`（Prometheus 抓取/告警规则、Grafana 看板与数据源配置）移出版本控制，
  由部署仓库/运维平台托管；`.gitignore` 增加 deploy/monitoring/Dockerfile/systemd 等防误提交规则
  （V1.0.9 已移除 `deploy/`：Dockerfile、docker-compose、systemd、启停/回滚脚本）。

### Added（新增）

- 重建质量门禁脚本套件 `java-admin-framework/scripts/`：
  `check-all.py`（统一编排）+ `check-version.py` / `check-conventions.py` / `check-naming.py` /
  `check-directory.py` / `check-cluster-layout.py` / `check-permission.py` / `check-api-contract.py`
  + 前端 `check-sfc.mjs` / `i18n-leak-scan.mjs`；配套 `dependency-check-suppressions.xml` 与 `gate_lib.py`。
- 重建 CI：`.github/workflows/ci.yml`（门禁、后端构建+测试、前端构建+测试、覆盖率门禁，
  全部必经且失败阻断）与 `.github/workflows/security-scan-scheduled.yml`（每周 SCA）。
- 版本一致性门禁（check-version.py）：根 POM ≡ 14 模块 parent ≡ package.json ≡ CHANGELOG 条目 ≡ 文档 jar 引用。
- 关键模块单测重建立项：scaffold-common（Result/SensitiveMasker/CircuitBreaker）、
  scaffold-security（PasswordPolicy）等，详见 `docs/TEST-COVERAGE-PLAN.md`。
- **补全云大模型接入（此前为占位）**：`CloudLlmProvider` 实现 OpenAI 兼容 chat/completions
  真实调用（JDK HttpClient + Jackson，零新依赖），含 Markdown 围栏剥离、JSON 平衡提取、
  表名/列名 snake_case 校验、JDBC 类型白名单归一与 `JavaTypeMapper` 映射；
  运行期失败（网络/协议/解析）经 `ai.llm.fallback-on-failure=true`（默认）降级回退启发式提供者，
  审计字段如实标记实际来源；未配置端点仍抛 `LlmNotImplementedException`（501）；
  编排层与解析逻辑配套 12 例离线单测；`application.yml` 新增 `ai.llm.*` 配置段
  （端点/密钥经 `AI_LLM_*` 环境变量注入，不入库）。
- 测试覆盖计划文档 `docs/TEST-COVERAGE-PLAN.md`（阈值演进：起步线 0.10/0.05 → 1.3.0 目标 0.70/0.60）。
- 平台化演进方案 `docs/PLATFORM-EVOLUTION-PLAN.md`：独立组件库包（P1）/ 网关层（P2）/
  多区域一致性（P3），含改动项、需变更文件、配置项、接口影响与验收标准。

### Changed（变更）

- 版本号统一：根 POM 与 14 个模块 parent 1.0.0 → **1.1.0**；前端 package.json 1.0.0 → **1.1.0**；
  文档中 `scaffold-admin-1.0.0.jar` 引用同步更新。
- 文档漂移修复：前端 README 死链（docs/manual/、docs/index.md）改为指向 docs/USAGE.md 与 docs/README.md。
- **前端构建修复（遗留语法错误，此前生产构建无法通过）**：修复 4 个 `.vue` 文件中
  双反引号模板字符串（`` `` `` 非法 JS）与 `:placeholder` 属性内未转义引号
  （JobListView / TemplateCenterView / DesignListView / WorkflowDesigner）；
  修复后 `npm run build` 与 vitest（9/9）全部通过。
- Topbar 用户菜单 else 分支为死代码（菜单仅含 profile/settings/logout），
  "演示环境暂未实现该页面"文案改为未知命令防御提示。
- ESLint 全量治理：清零 6 处 error，含 3 处运行时 bug——`openApiClient.js` `requestRaw`
  未导入（OAuth2 客户端令牌签发调用即崩）、`ArticleView.vue` `viewArticle` 幽灵调用
  （前后端均无浏览计数端点，改为本地乐观计数）、`DynamicForm.vue` i18n 残留 `t`；
  `formSchema.js` 校验器移除未使用的 `t` 形参；`realtime.js`/`tree.js` 风格修正。
- 前端单测扩容：新增 `tree.test.js`（9 例，成环守卫/自定义键）与 `formSchema.test.js`
  （13 例，默认值/条件可见性/校验规则/离线校验），前端用例 9 → 31。

### Known Issues

- 后端全量测试覆盖恢复与 JaCoCo 阈值收紧（0.10/0.05 起步线 → 0.70/0.60）按
  `docs/TEST-COVERAGE-PLAN.md` 分批推进。
- 契约步（check-api-contract.py）当前为信息性；backend_only 与 duplicate 输出待治理后
  可升级 `--strict` 阻断。

## [1.0.9] - 2026-11-11

主题：工程治理与规范化（无功能新增）。

- 若依规范对齐（RUOYI-ALIGNMENT）：业务模块收敛为 56 个子域簇、V83/V84/V85 前向迁移、
  6 个 Controller `{旧,新}` 双挂别名过渡。
- 门禁体系升级：D12–D14 目录门禁、P1 权限码一致性门禁、N1–N4 命名门禁、行为回归扩充至 100 例、
  `check-all.py` 7 步编排（注：门禁脚本本体在后续 `c9d248e` 提交中被删除，1.1.0 已重建）。
- 代码规范基线：editorconfig / checkstyle / eslint / prettier。
- 前端移除自研 i18n：静态文案内联中文、动态键改用静态字典（tx）。
- 数据库初始化改造：运行时移除 Flyway，改用 `db/init/ddl.sql` + `dml.sql` 手工初始化；
  删除 migration 历史版本迁移脚本（V32–V85）。
- 大量重构归一：`@Slf4j` 统一、remove→delete 归一、import 清理与排序。

## [1.0.7] - 2026-11-08（口径日期，以文档基线为准）

主题：上线就绪整改 + 能力扩容（R1–R16 全线落地）。

- 上线就绪评估整改 16 项（P0×3 + P1×9 + P2×4）：数据权限 fail-closed、Webhook 令牌校验、
  通知异步化+熔断、keyset 分页、限流 fail-closed、JSON 日志等。
- 扩容：插件 SPI、领域事件总线、AI 脚手架（启发式）、多区域数据源路由、CMS、IM、审批门户、
  看板模板、移动端自适应、低代码深化、组件库沉淀、微前端宿主、OTel 追踪、APM 大盘、
  混沌注入、配置中心。

## [1.0.6] - 2026-11-08

- 抽出 `scaffold-security` 独立安全域模块；docs/ 体系重建
  （ARCHITECTURE / MODULES / KEY-FLOWS / USAGE / DIRECTORY / NAMING / ROADMAP）。
- 模块结构整合：17 → 14 模块（plugin→common、approval→workflow、ai→codegen，包路径不变）。

## [1.0.3] - 2026-11-08

- 按 RuoYi-Vue 思路完成模块化单体拆分，建立 14 模块结构与依赖 DAG。
