# Changelog

本文件记录 pc-admin-backend（java-admin-framework + pc-admin-vue3-vite）的版本演进。
版本号以仓库根 `CHANGELOG.md` 为准，与后端根 POM、前端 package.json 强制一致
（由门禁 `scripts/check-version.py` 守护）。格式参考 Keep a Changelog。

### 测试覆盖批次：通知聚合摘要服务回归（E21 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进——本批选中 system
  模块 V45 聚合中心 NotificationDigestService（低价值高频通知先聚合、按阈值或最大等待
  时长合并为一条摘要再投递；发送挂点预检 + 合并写入 + 定时兜底刷新 + 摘要消息构造），
  此前该服务仅规则层（NotificationDigestRules）有测试。
- **实现**（纯测试，1 个测试类 / 16 例，无生产代码改动）：`NotificationDigestServiceTest`：
  - shouldDigest 纯预检：开关关闭/消息为 null 不聚合；类型白名单（默认 NOTICE）未命中
    不聚合；IN_APP/WEBSOCKET 广播（无 receiverIds）不聚合；WEBHOOK 外部地址不聚合；
    EMAIL 有收件地址 / SMS 有手机号可聚合。
  - enqueue 合并写入：新行插入（userId/channel/msgType/itemCount=1/itemsJson 含条目、
    firstAt/lastAt 落值）；命中现存行走更新（item_count 全量累加、items_json 追加、
    last_at 前推），达阈值（threshold=2）的聚合行随结果返回待刷新且含更新后计数；
    maxItems 上限保留最近条目（丢弃最旧，计数仍全量）；空条目（标题/正文均空）不计入
    items_json 但计数仍累加；接收人保序去重（[5,5,7] → 2 行）。
  - 全映射才聚合：EMAIL 收件地址经偏好服务反查 sys_user，任一地址无法归属注册用户
    （外部收件人）即整体放弃聚合、零写库（防「部分进摘要、部分直发」丢消息）；全部
    映射成功时逐用户插入（地址大小写归一匹配）。
  - findDue：fetchTop 透传（oldest-first，limit 单批上限）。
  - buildDigestMessage：IN_APP 行渲染 count/items/date 模板变量（items 含「…共N条」
    全量补偿）；EMAIL/SMS 地址投递时现查 sys_user（不沿用入队快照），用户已删/地址
    缺失返回 null（调用方删行）；null 行/null userId/未知渠道/机器人渠道防御性 null；
    损坏 items_json 按空列表处理、仍按 item_count 刷新不阻断投递。
  - delete：null id no-op；物理删除（logical=false，一次性投递语义）。
- **测试**：后端 1528 → 1544 例全过（新增 16 例）；前端 165 例不变。定向命令见验收
  手册 §3.6fe。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：聚合写入「查现存 → 更新」非原子（并发同用户可能丢一次计数），唯一键
  `uk_user_channel_type` 仅兜底插入并发——文档化已接受的范式，测试不覆盖竞态；
  EMAIL 地址匹配键为 `trim().toLowerCase()`（mock 偏好服务返回映射时须用小写键）；
  `SqlWriters.fetchTop` 的排序参数为 varargs，静态桩以 any() 通配尾参。

### 测试覆盖批次：工作流设计主链路回归（E20 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进——本批选中
  workflow 模块自定义工作流设计服务 WorkflowDesignService（草稿 → 发布 → 取消发布 →
  再编辑全生命周期、BPMN 编译部署、发起变量构建），此前该服务仅并发同 key 冲突
  路径有测试（WorkflowDesignServiceKeyConflictTest，本批不重复覆盖）。
- **实现**（纯测试，1 个测试类 / 15 例，无生产代码改动）：`WorkflowDesignServiceChainTest`：
  - 草稿骨架与幂等创建：insert 捕获断言初始 DRAFT / version 0 / 空节点边 JSON；
    查重命中未删除行时直接返回既有设计且不触达 insert。
  - 状态机守卫：已发布保存 400「仅草稿态可编辑」、草稿取消发布 400「该设计未发布」、
    不存在 404。
  - 删除墓碑语义：key 加 `_del_<id>` 后缀释放唯一键后逻辑删除；超长 key（130 字符）
    截断拼接，总长不超过 128（uk_tenant_key 列宽）。
  - 发布链路（真实 BPMN 编译）：节点/边 JSON 经真实 ObjectMapper 序列化与解析；
    发布前逐审批节点 `AssigneeResolver.validateConfig` 预检；`BpmnWorkflowBuilder.build`
    真实编译 BPMN XML（断言含 processKey / userTask / 节点 id）；引擎 deploy 与
    latestProcessDefinitionId 回写 deploymentId / processDefinitionId；version 递增
    （null 起始 → 1）、status=PUBLISHED、publishedBy 取自安全上下文、publishedAt 落值；
    损坏节点 JSON 400「节点 JSON 解析失败」且不触达引擎部署。
  - 发起变量构建：表单字段合并；APPROVAL 节点注入 `node_<id>_assignees`（字符串化）、
    `node_<id>_threshold`（ANY 默认 1 / ALL=人数 / RATIO=ceil(人数×比例)，如
    ceil(3×0.5)=2）、`rejected_<id>=false`；CC 节点仅注入受让人；START/GATEWAY/END
    不解析受让人；审批节点空受让人 400 拦截（提示节点名与配置指引）。
- **测试**：后端 1513 → 1528 例全过（新增 15 例）；前端 165 例不变。定向命令见验收
  手册 §3.6fd。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：`argThat` 匹配器在匹配其它调用时会收到 null 入参，lambda 必须 null 安全
  （`n != null && ...`）否则 NPE；静态 mock 的 `SqlWriters.updateById` 泛型 T 无法推断，
  捕获断言须用类型化 ArgumentCaptor 而非 `argThat(d -> d.getStatus())`；发布用例走真实
  `BpmnWorkflowBuilder`（含 `WorkflowDesignValidator.validate` 预检），节点图须为
  START→APPROVAL→END 连通最小图。

### 测试覆盖批次：公告服务主链路回归（E19 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进——本批选中 system
  模块公告服务 AnnouncementService（发布/编辑/定时生效/下线/置顶/检索的状态机编排），
  此前该模块仅已读规则与回执关键词条件有测试，服务级状态机无覆盖。
- **实现**（纯测试，1 个测试类 / 16 例，无生产代码改动）：`AnnouncementServiceTest`
  （mockStatic(SqlWriters) + DSLContext 深桩，零新增依赖）：
  - 状态机守卫：已发布编辑 409「请先下线后再编辑」、重复发布 409、非已发布下线 409。
  - 创建语义：初始一律 DRAFT、标题 trim、isTop 归一 0/1、发布人取自安全上下文
    （`SecurityContextFacade.getCurrentPrincipal`）、insert 返回生成 id。
  - 有效期校验：create/update/publish 三入口统一拒绝「截止不晚于生效」400 且零写库。
  - 编辑覆盖语义：title/content/isTop 请求为 null 时不进入更新对象（配合 updateById
    NOT_NULL 策略 = 不清空），publishAt/expireAt 无条件覆盖（编辑是调整生效期的入口）。
  - 发布编排：publishAt/expireAt 未提供时经 `MergeFields.orKeep` 保留原值、publishedAt
    落当前时间、offlineAt 显式置空（走 `updateByIdWithNulls` 并断言置空列集合
    `Set.of("offline_at")`）、受众快照 audienceCount = 活跃用户数（V40 已读率分母，
    count 桩 25）、发布人刷新。
  - 下线/置顶/删除：下线落 offlineAt、置顶双向翻转（1→0 / 0→1）、删除不存在 404
    「公告不存在」、存在时逻辑删除（logical=true）。
  - 查询：get 浏览计数 +1 且不影响 effective 判定、list 分页参数透传与 effective
    可见性映射（已发布在有效期内 true / 已过期 false / 草稿 false）、排序白名单
    解析（isTop → is_top）、onlyValid 分支可解析执行。
  - 定时任务：offlineExpired DSL 链（update→set→set→where→and→execute）深桩执行无异常。
- **测试**：后端 1497 → 1513 例全过（新增 16 例）；前端 165 例不变。定向命令见验收
  手册 §3.6fc。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：`SysAnnouncement.isTop/viewCount` 等字段有 DO 默认值（0），更新对象的
  「null = 未设置」断言须以 DO 默认值为基线而非字面 null；`SqlWriters.page` 的排序
  参数为 `OrderField<?>...` varargs，静态桩须用 `any(OrderField[].class)` 通配；
  `Condition` 渲染仅含 `?` 占位符，onlyValid 窗口条件无法按值断言，以分支可执行性
  覆盖；公告浏览计数 `get()` 的 `dsl.update` 链走 DSLContext 深桩（RETURNS_DEEP_STUBS）
  无需显式 stub。

### 测试覆盖批次：导入中心运行时回归（E18 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进——本批选中 system
  模块导入中心运行时 ImportCenterService（模板注册/查找、格式识别 → 解析 → 表头校验 →
  逐行校验/导入，单段/多段双模式），此前该服务无任何测试。
- **实现**（1 个测试类 / 15 例）：`ImportCenterServiceTest`——真实 CSV 字节经
  `CsvDataReader` 解析，多段用例以 `XlsxDataExporter.exportWorkbook` 构造真实工作簿再经
  `XlsxDataReader.readWorkbook` 读回（验证「导出 → 编辑 → 回导」闭环）：
  - 模板契约：tasks() 注册列表透出、task(未知编码) 抛 404「未知的导入模板」。
  - 上传守卫：非 CSV/XLSX 后缀 400、空内容 400、表头列数不匹配 400（提示模板列）、
    表头列名不匹配 400（定位到第 N 列）、行数超上限 400（含真实行数与上限值）且零落库。
  - 逐行独立语义：4 行混合（成功/校验失败/多字段校验失败/落库异常）——校验失败行不触达
    importRow、多字段错误以「；」连接、RuntimeException 转「导入失败：」前缀行错误且
    不中断其余行、失败报告行（FailedRow）保留原始单元格值与来源段名、单段结果以展示名
    命名。
  - dryRun 只校验不落库；全空行跳过且不计入统计；错误明细受 maxErrors 上限约束而
    failureCount 始终为真实值；BusinessException 落库异常原文透传（不加前缀）。
  - 多段模板：CSV 上传 400 拒收；XLSX 工作表名忽略大小写匹配、逐段独立统计且与段定义
    同序、失败行来源段名为段定义名。
- **测试驱动的缺陷修复**（多段导入「半截导入」）：
  - `ImportCenterService.importMultiSegment` 原实现按段顺序「落库一段再检查下一段」，
    后续段缺失工作表/表头不符时抛 400，但**前面的段已经落库**，与 Javadoc
    「缺失工作表或表头不符即整体拒绝」自相矛盾。修复为先预检全部段（存在性 + 表头）再
    统一逐段落库；新增 2 例锁定「缺失工作表 / 后续段表头不符 → 拒绝且零落库」。
- **测试**：后端 1482 → 1497 例全过（新增 15 例，含修复回归）；前端 165 例不变。
  定向命令见验收手册 §3.6fb。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：多段导入逐行独立落库（无整体事务），「整体拒绝」仅保证守卫类异常
  （缺段/表头不符/超行数）发生在任何落库之前；逐行业务异常仍按「逐行独立」语义处理。
  测试用真实格式编解码（CSV/XLSX 字节往返）而非 mock 解析器，锁定「导出 → 回导」兼容。

### 测试覆盖批次：实时推送主链路回归（E17 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进——本批选中
  scaffold-realtime 模块的 RealtimePushService 下行推送编排（业务事件 → RealtimeMessage
  JSON → Envelope → GatewayNode.deliver/broadcast），此前该服务无任何测试。
- **实现**（纯测试，1 个测试类 / 9 例，无生产代码改动）：`RealtimePushServiceChainTest`：
  - 网关未启用降级：`GatewayNode` 不装配（`getIfAvailable` 返回 null）时 sendToUser /
    broadcast 一律返回 0，且不触达投递调用（与离线用户语义一致，前端进页面经 REST 拉全量）。
  - 序列化失败放弃：ObjectMapper 抛 `JsonProcessingException` 时 sendToUser / sendToUsers
    返回 0，且不进行网关查找（`getIfAvailable` 不被调用）、不触达 deliver——锁定
    「先序列化 → 失败即放弃 → 不虚增触达计数」契约。
  - 定向推送：命中 DELIVERED 计 1，ArgumentCaptor 断言 Envelope 构造契约——
    key=`String.valueOf(userId)`、type=DATA、seq=`SEQ_UNASSIGNED`、traceId 空串、
    payload JSON 含 `"type":"UNREAD_MESSAGE"` 与业务负载（真实 ObjectMapper 序列化）。
  - 非 DELIVERED 不计：NOT_LOCAL / SESSION_CLOSED 均返回 0。
  - 批量推送：四用户混合结果（DELIVERED/NOT_LOCAL/DELIVERED/DROPPED_OLDEST）仅计 2，
    逐用户路由 key 顺序断言（"1","2","3","4"）；空集合计 0 且不触达 deliver。
  - 广播：仅调用一次 `GatewayNode.broadcast`（扇出由节点逐连接下发，服务层不重复构造
    信封），2 DELIVERED + 1 DROPPED_OLDEST + 1 SESSION_CLOSED 计 2，key=`"broadcast"` 断言。
- **测试**：后端 1473 → 1482 例全过（新增 9 例）；前端 165 例不变。定向命令见验收
  手册 §3.6fa。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：`GatewayNode` 为 final 类，Mockito 5 inline mock maker 默认支持直接 mock；
  `ObjectMapper.writeValueAsBytes` 声明受检异常 `JsonProcessingException`，其 mock 桩的
  `when(...)` 所在测试方法须声明 throws；`JsonProcessingException` 构造器为 protected，
  以匿名子类 `new JsonProcessingException("boom") {}` 实例化。

### 测试覆盖批次：流程实例治理与审批门户回归（E16 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进——本批选中 workflow
  模块此前无服务级测试的两个面：管理员实例治理（WorkflowInstanceAdminService，
  此前仅规则层有测试）与审批门户薄编排层（ApprovalPortalService）。
- **实现**（纯测试，2 个测试类 / 10 例，无生产代码改动）：
  - `WorkflowInstanceAdminServiceChainTest`（7 例）：重新指派四类守卫（目标为空 400 /
    实例不存在 404 / 已结束 409 / 无活跃任务 409）、逐任务改派 + 回写任务扩展表 +
    REASSIGN 审计（operationId 可读前缀、操作人/from/to 字段）、事务提交后推送新办理人
    （无事务上下文即时推送；有事务经 TransactionSynchronizationManager 真实状态验证
    「事务内不推送、afterCommit 后推送」——回滚不误推）、挂起/恢复幂等拒绝（已挂起 /
    未挂起 409）与 SUSPEND/RESUME 审计、跨版本迁移三类守卫（目标为空 400 / 与当前
    一致 400 / 目标定义不存在 404）与迁移成功回写实例扩展表 + MIGRATE 审计（opinion
    含 to=目标定义）。
  - `ApprovalPortalServiceTest`（3 例）：可发起列表仅含 PUBLISHED 定义、首页统计四口径
    聚合（待办/已办/我发起/可发起）、详情与列表查询直通委托。
- **测试**：后端 1463 → 1473 例全过（新增 10 例）；前端 165 例不变。定向命令见验收
  手册 §3.6ez。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：`SqlStatement.set(Field,T)/set(Field,Field)` 与 `where(Condition...)/
  where(Collection)` 存在重载歧义，泛型 matcher 须显式类型化；事务推送语义依赖
  `TransactionSynchronizationManager.isSynchronizationActive()`，测试用真实状态切换
  （initSynchronization / clearSynchronization）而非 mock static。workflow 模块服务级
  覆盖至此收口（WorkflowService / 设计 / 监控 / 审批动作 / 实例治理 / 门户）。

### 测试覆盖批次：代码生成主链路回归（E15 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进——本批选中 codegen
  模块此前无测试的服务层：表结构读取（TableSchemaService，information_schema 原生查询）
  与代码生成编排（CodeGenService，预览/打包下载，模板渲染此前仅注入防护有测试）。
- **实现**（纯测试，2 个测试类 / 8 例，无生产代码改动）：
  - `TableSchemaServiceTest`（4 例）：空白表名不触库直接返回 null（上层转 404）、
    表不存在（注释查询空）返回 null、字段元信息映射（bigint→Long 主键/自增标志、
    varchar→String 驼峰字段名、tinyint(1)→Boolean 布尔语义列、可空标志）、表名推导
    类名（sys_user→User）、业务表清单（排除视图按表名排序）。行数据用真实 Record
    （Map 构造），原生查询按 SQL 特征路由桩（varargs binds 用 any(Object[].class) 通配）。
  - `CodeGenServiceTest`（4 例）：表不存在 404「表不存在」与空字段 400「表无字段」
    守卫；预览清单——后端六层恒定（DO/VO/Query/Controller/Service/ServiceImpl）、
    前端两文件由 withFrontend 控制（UserView.vue + api/user.js）、路径含模块包段、
    内容含基包与类名、功能名缺省回落表注释、作者缺省回落配置默认值；zip 打包
    entry 与预览路径一一对应且内容字节一致（ZipInputStream 逐条断言）；zip 文件名
    含裁剪后的表名。
- **测试**：后端 1455 → 1463 例全过（新增 8 例）；前端 165 例不变。定向命令见验收
  手册 §3.6ey。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：模板文件名契约由测试锁定（DO/VO/Query/Controller/Service/ServiceImpl、
  `XxxView.vue`、`api/<module>.js`）；生成结果为文本预览不落盘（zip 仅内存流）；
  TableSchemaService 的字段消费用 `forEach(Consumer)` 而非 `fetch(mapper)`，桩须
  对应方法。codegen 服务层至此收口（模板注入防护/类型映射此前已覆盖）。

### 测试覆盖批次：CMS 栏目守卫与版本/预览令牌回归（E14 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进——本批收口 cms
  剩余未测服务：栏目 CRUD 守卫（编码冲突/父栏目存在性/删除守卫，树构建与状态校验
  已有专项不重复覆盖）、文章版本历史（C4 快照/回滚）、草稿预览令牌（C6 生成/校验）；
  沿用「纯单测 + mockStatic(SqlWriters)」口径，零新增依赖。
- **实现**（纯测试，3 个测试类 / 18 例 + 1 处生产缺陷修复）：
  - `CmsCategoryServiceChainTest`（5 例）：编码租户内唯一（更新排除自身不误报冲突）、
    父栏目存在性 404、缺省归一（parentId 0 → null、sortNo 0、状态缺省 ACTIVE、操作人
    回落）、删除守卫（子栏目/关联文章存在时拒绝，文案与计数对齐前端）、清零后放行
    逻辑删除、404 查询。
  - `CmsArticleVersionServiceChainTest`（7 例）：内容未变跳过重复快照、版本号取
    max+1 分配（含 null 元素容错）、版本列表升序映射、回滚三类拒绝（文章不存在 /
    目标版本不存在 / 回滚到当前版本）、回滚写回主表显式清排期（快照不含排期字段）、
    目标非 OFFLINE 时同时清下线时间（OFFLINE 目标保留）、回滚动作固化新版本
    （versionNo=3、remark「回滚自 v1」，内容与最新版本不同不被去重跳过）。
  - `CmsPreviewTokenServiceChainTest`（6 例）：生成令牌（文章须存在、无连字符 32 位
    十六进制、TTL 缺省 24h、非法 TTL 钳默认）、校验统一 404 语义（格式非法 / 令牌
    不存在 / 已过期 / 文章已删除均同一文案，不泄露令牌有效性）、有效令牌返回文章视图。
  - **测试驱动修复**：`CmsPreviewTokenRules.expiryAfter` 参数由 `int` 改为 `Integer` 并
    对 null 回落默认 24h——控制器 `@RequestParam(required = false) Integer ttlHours`
    允许省略，历史实现拆箱 NPE 导致「生成预览令牌不传 TTL 即 500」（既有规则测试
    的 int 字面量调用向后兼容，全部通过）。
- **测试**：后端 1437 → 1455 例全过（新增 18 例）；前端 165 例不变。定向命令见验收
  手册 §3.6ex。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：`SqlWriters` 条件 `toString` 仅渲染占位符 `?`，静态桩无法按参数值路由；
  版本回滚的「回滚动作固化新版本」依赖内容差异（与最新版本同内容时被 sameContent
  去重跳过——如回滚后内容恰好与当前一致），该边界语义由测试锁定。cms 模块至此
  主链路收口（规则层/树/状态校验/浏览计数口径/文章 CRUD/版本/预览令牌/删除守卫）。

### 测试覆盖批次：CMS 文章服务主链路回归（E13 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进——本批选中 cms
  模块的核心服务 CmsArticleService（创建/更新/发布态流转/定时发布/浏览计数/批量移动
  与排序/回收站恢复与彻底删除；该模块此前仅规则层与树构建/状态校验/浏览计数口径有
  局部测试，文章管理主链路无覆盖——E13 条目初稿「零测试」表述失实，E14 批次核实
  修正）；沿用「纯单测 + mockStatic(SqlWriters)」口径，零新增依赖。
- **实现**（纯测试，1 个测试类 / 15 例，无生产代码改动）：
  - `CmsArticleServiceChainTest`（15 例）：创建默认 DRAFT、作者缺省回落当前操作人
    displayName、浏览计数清零起步；直接以 PUBLISHED 创建补登发布时间并广播一次
    ArticlePublishedEvent（字段逐一断言）；未来排期 + DRAFT 归入 SCHEDULED 不广播；
    栏目缺失两类拒绝（null → 不能为空 / 不存在 → 404）；更新前固化版本快照（C4）
    且置空列显式声明（全量更新取消排期 + 转出 OFFLINE 清下线时间）、DRAFT→PUBLISHED
    转换广播事件；发布/下线幂等（已 PUBLISHED/OFFLINE 不刷时间戳、不重复广播、
    不触碰存储）；重新发布显式清下线时间与排期；浏览计数失败仅告警不阻塞（异常不
    向调用方传播）；定时发布逐条容错（命中走 publish 语义、缺失文章跳过计数）、
    批量移动/排序/恢复的归一去重（重复 id 保留首现）与缺失跳过回报、批量移动的
    目标栏目校验、回收站恢复的悬挂栏目守卫（栏目已删除拒绝恢复）、彻底删除级联
    物理清理版本快照与预览令牌（delete logical=false）。
- **测试**：后端 1422 → 1437 例全过（新增 15 例）；前端 165 例不变。定向命令见验收
  手册 §3.6ew。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：`SqlWriters` 条件的 `toString` 仅渲染占位符 `?`（如 `id = ?`），无法按
  参数值路由静态桩——批量恢复用例按「归一保序 + 调用次序」桩定（首调命中、次调
  未命中）；`updateById` 跳过 null 字段，置空列（取消排期 / 清下线时间）必须显式
  声明 nullColumns，该契约由测试锁定。cms 剩余服务（栏目树、版本、公共查询、预览
  令牌）与 system 模块大服务（通知/租户/导入导出）按 E 口径后续批次继续。

### 测试覆盖批次：N+1 检测链路与就绪探针回归（E12 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进——本批选中 E 口径
  最后两个候选：framework 检测层 N+1 探测链路（NPlusOneProbe / NPlusOneListener /
  NPlusOneSuspectRegistry / NPlusOneResetFilter，此前零测试）与 monitor 运维侧
  （NPlusOneService 聚合查询、ReadinessService 就绪探针）；沿用「纯单测 + 真实组件/
  端口桩」口径，零 Spring 上下文、零新增依赖。
- **实现**（纯测试，3 个测试类 / 17 例，无生产代码改动）：
  - `NPlusOneDetectionChainTest`（11 例，scaffold-framework）：同构指纹归一化
    （字面量/数字折叠占位符、空白折叠、小写、`=` 两侧紧缩——仅参数不同的 SQL 聚合
    计数）；跨阈值仅越限一次上报（防刷屏）与阈值下限钳 2；请求级 reset 清理线程
    局部计数（线程池复用不串台）；监听器仅越限点登记留存（fingerprint/count/线程名/
    时间戳）与 fail 模式抛 NPlusOneThresholdExceededException（CI/IT 门禁阻断）、
    登记失败静默吞掉不中断执行链；请求过滤器先清理再放行；留存环形淘汰（容量 2 存
    3 条挤出最旧）与倒序检索（limit<=0 空、超量全量、不可变列表）；防御性登记
    （空指纹忽略、计数下限 1、超长 SQL 截断 `...[truncated]`）与清空仅清列表而
    累计口径单调（total/lastBreachAt 不清零）。
  - `NPlusOneServiceTest`（4 例，scaffold-monitor）：limit 校验（1~200 之外 400
    文案）、留存事件倒序映射视图（字段逐一断言）、状态视图装配（阈值/容量/条数/
    累计/最近登记时间）、清空留列表保累计。
  - `ReadinessServiceTest`（2 例，scaffold-monitor）：数据库可用 → UP（ok/up）；
    不可用 → DOWN（database unavailable/down）；可降级依赖不参与就绪判定。
- **测试**：后端 1405 → 1422 例全过（新增 17 例）；前端 165 例不变。定向命令见验收
  手册 §3.6ev。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：N+1 检测为常驻只读观测（零成本同构计数 + 有界留存），fail 模式默认关闭
  仅在测试/IT profile 开启；就绪探针只看数据库（缓存故障不摘实例，《方案》§10.3
  口径）。至此 E 口径候选业务主链路（告警收件箱、工作台报表、工作流门面、角色/菜单/
  接口资源、OAuth2 回调、用户创建、IM 会话、job DAG 编排、N+1 检测/就绪探针）全部
  收口，后续批次转向环境受限项或按需补强。

### 测试覆盖批次：任务 DAG 调度编排主链路回归（E11 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进业务模块——本批选中
  job 模块的 DAG 编排服务（JobDagService），此前该模块仅规则层（JobDagRules/JobValidator）、
  执行器（JobExecutor）、调度恢复（JobScheduleRecovery）等有测试，编排服务主链路无覆盖；
  沿用「纯单测 + 端口 Mock」口径（零静态桩、零 Spring、零新增依赖）。
- **实现**（纯测试，1 个测试类 / 13 例，无生产代码改动）：
  - `JobDagServiceChainTest`（13 例）：上游成功事件驱动——仅对 WAITING 且依赖全部满足的
    下游即时触发（RUNNING/PAUSED 幂等跳过、未就绪不触发），悬空上游（已删除）视为已满足
    不永久阻塞；手动触发返回实际触发数；调度引擎不可用降级为不注册不改状态；三种触发
    类型注册分支（CRON→scheduleCron+setRunning、SIMPLE→scheduleInterval、ONE_TIME→
    固定 now+2s 一次性，落窗断言）；SIMPLE 间隔非法（0/null/未知单位）与未知触发类型
    拒绝触发；删除守卫「该任务被其他任务依赖」文案与空下游放行；WAITING 精确写委托；
    下游查询委托（dependentsOf/dependentsMap）；就绪判定（任务缺失 false / 无依赖 true /
    COMPLETED 或 success_runs>0 均「至少成功一次」）；依赖编辑校验（自依赖、依赖不存在、
    环「依赖配置存在环，无法保存」）与无环/空依赖放行。
- **测试**：后端 1392 → 1405 例全过（新增 13 例）；前端 165 例不变。定向命令见验收
  手册 §3.6eu。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：就绪判定中 `dagPort.findById` 未命中（悬空边）按「视为已满足」处理，测试
  编排「未就绪下游」须让其依赖一个真实存在且未成功的任务，而非省略打桩（否则悬空语义
  反而使其就绪）；WAITING 任务的触发配置由 JobValidator 在创建/编辑时守门，DAG 即时
  触发复用同一套解析（JobService.triggerTypeOrNull / JobNextFire.compute），非法配置
  在入口即被拦截。业务模块剩余主链路（NPlusOne/Readiness 等）按 E 口径后续批次继续。

### 测试覆盖批次：IM 会话主链路回归（E10 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进业务模块——本批选中
  im 模块会话服务主链路（ImConversationService），此前仅规则层（ImRules）与消息服务
  有测试；沿用「纯单测 + Mock（mockStatic(SqlWriters)）」口径，零新增依赖。
- **实现**（纯测试，1 个测试类 / 12 例，无生产代码改动）：
  - `ImConversationServiceChainTest`（12 例）：创建校验四类拒绝（类型白名单 / 成员为空 /
    P2P 成员数 / 成员含本人）与拒绝顺序；P2P 不落标题、GROUP 保留标题；创建者去重并入
    （LinkedHashSet 语义）且自动 OWNER 入会、对方 MEMBER；群成员增删——P2P 拒绝、
    唯一键「复活已删除行」（deleted=1 行 updateById 复活而非 insert）、无历史行才新建、
    群主不可被移除、成员不存在 404、群主移除他人走逻辑删除；退出链路——非成员拒绝、
    最后一名成员退群整体逻辑删除（会话 + 成员 + 消息）、群主退出且仍有成员时按成员行
    id 升序交接最早成员（memberRole 置 OWNER + 会话 ownerId 同步 + 自身逻辑删除）；
    删除会话仅群主且级联逻辑删除全部成员与消息。
- **测试**：后端 1380 → 1392 例全过（新增 12 例；「累计口径」自本轮起按 surefire
  模块汇总实测——复跑 HEAD 基线为 1380 例，此前条目所记 1389 系统计口径偏差，予以
  修正）；前端 165 例不变。定向命令见验收手册 §3.6et。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：群主交接桩须匹配 `fetchList` 的 5 参重载（Condition + OrderField 变长参数），
  4 参重载桩不会命中带排序的调用——Mockito 单 `any()` 只匹配恰好一个 vararg 元素；
  级联删除桩返回的实体须带 id，否则 `any(Long.class)` 不匹配 null 导致 verify 报错。
  业务模块剩余主链路（job 调度编排、NPlusOne/Readiness 等）按 E 口径后续批次继续。

### 测试覆盖批次：告警接收环形收件箱与运维查询链路（E9 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进业务模块——本批选中
  monitor 模块告警链路的两个此前无测试的服务：Alertmanager webhook 接收入箱
  （AlertReceiverService）与收件箱运维查询（AlertInboxService）；沿用「纯单测 + Mock」
  口径，零新增依赖。
- **实现**（纯测试，2 个测试类 / 13 例，无生产代码改动）：
  - `AlertReceiverServiceTest`（8 例）：webhook 入箱字段映射（labels.alertname/
    severity/instance、annotations.summary，最新在前）与事件发布（AlertReceivedEvent
    携带本次入箱条目）；null/空 payload 返回 0 不发事件；null 元素防御跳过（伪造请求
    不致 500）；环形裁剪（容量 2 收 3 条挤出最旧）；容量下限钳 1（配置误填 0 时裁剪
    循环会 CPU 空转——历史注释锁定的语义）；合成告警 ingestSynthetic 与 webhook 共用
    收件箱与事件流（null 不入箱不发事件）；一键清空返回条数且不影响后续接收；
    inbox() 快照副本不暴露内部队列。
  - `AlertInboxServiceTest`（5 例）：条件筛选（状态白名单 firing、severity 大小写不
    敏感）与 limit 按容量自适应钳制（null 默认 100 → min(100, capacity)）；空收件箱
    返回空列表而非 null；汇总口径（总数 = firing + resolved = severity 各桶之和，缺
    severity 归入 unknown 桶；最新/最旧留存时间）；清空委托返回条数。
- **测试**：后端 1376 → 1389 例全过（新增 13 例）；前端 165 例不变。定向命令见验收
  手册 §3.6es。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：`AlertProperties.setInboxCapacity` 语义为「容量下限钳 1」，测试构造时
  显式 set 以覆盖默认 200；收件箱为进程本地有界窗口（多实例部署跨实例汇总走指标/
  日志侧），查询服务只提供整体清空不提供单条删除——窗口语义取舍已锁定。业务模块
  剩余主链路（im 会话、job 调度编排、NPlusOne/Readiness 等）按 E 口径后续批次继续。

### 测试覆盖批次：工作台统计聚合与报表导出规则链路（E8 目标线预研）

- **背景**：按 TEST-COVERAGE-PLAN §3.5「目标线预研」E 口径继续推进业务模块——本批选中
  workbench 模块的报表规则三件套（ReportStats / ReportCsvWriter / ReportSheets，纯函数）
  与工作台统计聚合（WorkbenchService），此前均无测试；沿用「纯单测 + Mock」口径，零新增依赖。
- **实现**（纯测试，3 个测试类 / 18 例，无生产代码改动）：
  - `ReportStatsTest`（6 例）：耗时分布分桶标签与 SQL 聚合顺序严格一致（NULL 桶「无耗时
    记录」优先——历史缺陷锁定，曾按「<100ms」打头导致标签整体错位一位）、占比保留
    1 位小数且总量为 0 时全记 0.0、P95 最近秩估算（null 样本忽略、空/全 null 返回 0）、
    小时 0–23 整点补零连续序列（失败数取第三元素缺省 0）、日期 [from, to] 含首尾跨月
    连续补零。
  - `ReportCsvWriterSheetsTest`（10 例）：CSV 多段结构（标题段 / 关键字仅在有值时透出 /
    汇总 / 类别+状态分布 / 明细 / 趋势）、统计视角主/次指标按类型切换（执行次数·涉及
    任务数 / 登录次数·活跃登录用户 / 调用量·涉及端点数）、明细行缺失 key 归一空串
    （与迁移前 escapeCsv(null)→"" 一致）、文件名约定、CSV 字节 BOM+CRLF、isStatView
    分类口径；多 Sheet 模型与 CSV 同源同口径（使用视角 4 页含类别/状态分布、统计视角
    汇总无「涉及模块数」行、明细页仅在有列时存在、趋势页表头按类型切换）。
  - `WorkbenchServiceTest`（2 例）：周期型卡片真实环比（3 vs 5 → -40.0% DOWN；previous
    为 0 时记 100% UP）、快照型卡片趋势恒持平不伪造涨跌、卡片五件套装配顺序与单位、
    未登录视角「我的待办」恒为 0 且不触发任务表计数查询。
- **测试**：后端 1358 → 1376 例全过（新增 18 例）；前端 165 例不变。定向命令见验收
  手册 §3.6er。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：`WorkbenchService.stats()` 对 `SqlWriters.count` 的调用按表分组顺序敏感
  （USER×2 → WF_INSTANCE_EXT×3 → WF_TASK_EXT → SYS_API_RESOURCE），桩须按各表调用序
  依次返回；`ReportQuery` 构造器对 rangeType 强校验（null 即 VALIDATION_ERROR）。
  业务模块剩余主链路（monitor 告警收件箱、im 会话、job 调度编排等）按 E 口径后续批次继续。

### 测试覆盖批次：工作流审批动作门面与流程监控链路（TEST-COVERAGE-PLAN 目标线预研 E7）

- **背景**：TEST-COVERAGE-PLAN 第二批（1/2/3 项）已全部收口，按 §3.5「目标线预研」口径
  继续以「关键业务链路纯逻辑测试覆盖」推进业务模块——本批选中 workflow 模块两个此前
  无测试的服务层写/读链路：审批中心动作门面（ApprovalActionService）与流程监控
  （WorkflowMonitorService）；沿用「纯单测 + Mock 端口」口径，零新增依赖。
- **实现**（纯测试，2 个测试类 / 29 例，无生产代码改动）：
  - `ApprovalActionServiceTest`（16 例）：发起仅限门户「已发布（PUBLISHED）」流程——
    参数四项按序前置校验、空数据兜底放行、未知 processKey 与同名草稿设计均由门面自行
    守门拒绝（不信任上游聚合层过滤）；TRANSFER 不得混入审批动作（直达 complete 会被
    当作普通通过的静默业务语义错误，须指路转办端点）；APPROVE/REJECT 委托
    completeTask；转办/委派目标用户前置校验、办结委派与认领委托编排。
  - `WorkflowMonitorServiceTest`（13 例）：定义挂起/激活守卫（不存在 404、重复操作
    幂等拒绝 409）；催办守卫链（任务不存在/已完成 404 → 未认领 409 → 距上次催办不足
    最小间隔 429 且文案透出间隔分钟数）；催办成功 = 实时提醒推送（TYPE_TODO_REMINDER、
    指向当前办理人）+ 复用审批记录表落 REMIND 记录（opinion 记录最小间隔供审计、
    operationId 前缀 remind-<taskId>-）；统计摘要五计数器装配（顺序敏感）；超期任务
    读面（扩展表回填实例标题/业务单号与办理人姓名、扩展缺失降级为 null 不丢行、
    超期分钟数计算）；定义版本链视图映射。
- **测试**：后端 1329 → 1358 例全过（新增 29 例）；前端 165 例不变。定向命令见验收
  手册 §3.6eq。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：`WorkflowMonitorService.stats()` 对 `SqlWriters.count` 的四次调用顺序敏感
  （running → pending → todayStarted → todayFinished），桩须按序返回；
  `CompleteTaskRequest` 字段顺序为 (taskId, action, opinion, operationId)，action 显式
  @NotNull 但门面在引擎层之前先行拦截 null 与 TRANSFER。业务模块剩余主链路
  （cms/im/job/kafka/monitor 等）按 E 口径后续批次继续。

### 测试覆盖批次：角色/菜单/接口资源服务主链路（TEST-COVERAGE-PLAN system 收口）

- **背景**：TEST-COVERAGE-PLAN 第二批第 3 项（scaffold-system）收口——用户服务主链路已于
  上批覆盖，本批补齐「角色/菜单/接口资源服务」三个核心主数据的写路径语义；
  沿用「纯单测 + mockStatic(SqlWriters)」口径，零新增依赖。
- **实现**（纯测试，3 个测试类 / 26 例，无生产代码改动）：
  - `RoleServiceChainTest`（8 例）：创建缺省语义（roleType 回落 BUSINESS / status 归一 /
    sortNo 回落 0）与菜单/接口逐条绑定、编码查重与唯一键并发冲突统一 409、更新绑定
    二义契约（null=不改动授权且不触发令牌失效 / 空集合=清空全部绑定且 bumpRoleHolders）、
    角色缺失 fail-fast、删除级联（先失效旧令牌 → 清 user_role → 软删角色 → 清
    role_menu/role_api → CUSTOM 数据权限先清机构关联再清规则）。
  - `MenuServiceChainTest`（11 例）：创建缺省值与 V83 审计列（created_by）、menuType
    白名单拦截（预校验顺序：编码查重先于类型校验）、删除子菜单守卫与角色关联清理、
    更新防环（拒挂自身/拒移到子孙之下）、version/tenant_id 原值保持与 visible/sortNo
    缺省回退、排序复制语义（仅覆盖 sortNo、任一缺失整体失败）、用户动态菜单树
    （可见性+状态过滤、祖先链补全防悬空、sort_no+id 确定性排序）、无角色返回空。
  - `ApiResourceServiceChainTest`（7 例）：创建方法大写归一与 authMode/riskLevel 缺省、
    物理删除语义（sys_api_resource 无 deleted 列）、扫描预览差异分类（新增/更新/失效/
    无变化，免鉴权与无权限码接口不参与比对）、同步契约（仅同步三字段、人工
    status/riskLevel 显式置 null 防 NOT_NULL 策略误覆盖、新增自动授予 SUPER_ADMIN 且
    幂等不重复授权、无 SUPER_ADMIN 角色静默跳过、失效记录仅报告不删除）。
- **测试**：后端 1303 → 1329 例全过（新增 26 例）；前端 165 例不变。定向命令见验收
  手册 §3.6ep。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：动态菜单列表（`menusForCurrentUser`）测试桩须返回可变列表——生产代码对
  fetchList 结果原地 `sort`，`List.of()` 不可变列表会抛 UnsupportedOperationException；
  `isOutdated` 按 permissionCode/resourceName/authMode 三字段比较，扫描桩与库存桩的
  资源名须对齐，否则差异分类与预期漂移。TEST-COVERAGE-PLAN 第二批（1/2/3 项）至此
  全部收口；余下为环境受限项（JaCoCo 阈值、@vue/test-utils、网关、外部 SDK 等）。

### 测试覆盖批次：OAuth2 授权/同意回调与在线会话链路（TEST-COVERAGE-PLAN security 收口）

- **背景**：TEST-COVERAGE-PLAN 第二批第 1 项（scaffold-security）最后两个未覆盖块——
  OAuth2 授权码流程的授权/同意端点与在线会话管理（强制下线过滤器、禁用踢下线事件、
  登录限制到期自动解除）；至此该项（TokenService / 数据权限 / 限流器 / OAuth2 回调 /
  在线会话）全部收口，沿用「纯单测 + Mock 端口」口径，零新增依赖。
- **实现**（纯测试，5 个测试类 / 35 例，无生产代码改动）：
  - `OAuth2AuthorizeEndpointTest`（11 例）：协议校验顺序、未同意分流签发 RS256
    consent_token（跨请求唯一、claims 可解码断言）、已同意直接签发授权码、scope 缺省
    回落客户端全量 scope（保序）。
  - `OAuth2ConsentEndpointTest`（8 例）：consent_token 签名校验（畸形/异钥 →
    invalid_grant）、跨用户授权防护（subject 不匹配拒绝）、deny 不签发码、allow 缺省
    remember=true 落库、remember=false 由 service 内部跳过落库、多值 scope 解析。
  - `OnlineSessionFilterTest`（8 例）：未认证/无设备头跳过、OFFLINE 会话下一请求即
    401（AUTH_005）终止链路、无会话行/查询异常 fail-open、心跳节流与心跳失败不阻断。
  - `UserDisabledSessionRevokerTest`（3 例）：DISABLED 原因全量踢下线、异常自愈。
  - `LoginRestrictionAutoReleaseTest`（5 例）：定时任务/启动补偿调用 releaseExpired
    且异常自愈。
- **测试**：后端 1268 → 1303 例全过（新增 35 例）；前端 165 例不变。定向命令见验收
  手册 §3.6eo。
- **验证**：Lint、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：手工构造 ObjectMapper 须注册 JavaTimeModule（Result.timestamp 为 Instant），
  否则过滤器 401 序列化抛异常被 fail-open 吞掉放行；FilterChain 验证须用
  `ArgumentMatchers.any()`（anyString 不匹配 ServletRequest）。security 第二批至此收口，
  system 剩余项（角色/菜单/接口资源链）依计划后续批次推进。

### 测试覆盖批次：刷新令牌全生命周期与用户创建主链路（TEST-COVERAGE-PLAN 第二批推进）

- **背景**：待办清单 1.2/1.3 落地——按 TEST-COVERAGE-PLAN 优先级推进 scaffold-security
  「TokenService（签发/刷新/吊销轮换）」（计划标注优先级最高，本批收口）与
  scaffold-system「用户服务主链路」两个未覆盖项；沿用既定「纯单测 + 内存 fake」口径，零新增依赖。
- **实现**（纯测试，无生产代码改动）：
  - `RefreshTokenServiceLifecycleTest`（scaffold-security，14 例，FakeMapper 假持久层，
    按语句绑定值特征路由语义）：签发——SHA-256 哈希落库而明文令牌绝不入绑定、UA 截断
    500、过期时间 = 签发时刻 + 配置 TTL；校验——有效令牌刷新 last_used_at、已吊销令牌
    触发家族连带吊销（重放检测）、过期令牌拒绝但**不**连带家族、未知令牌拒绝；轮换——
    历史数据 family_id 为空时兼容签发、过期拒绝不占用；吊销——LOGOUT / 会话 /
    客户端 / 空设备标识回落全量吊销并返回 -1；会话挤占——最早登录淘汰交由
    SessionLimitRules 纯函数裁决（保留 N 个、其余按 SESSION_LIMIT 标记）。
  - `UserServiceCreateChainTest`（scaffold-system，7 例，mockStatic(SqlWriters)）：
    预校验顺序——用户名查重先于插入且失败不落库、角色/部门绑定必填先于密码策略、
    弱口令拒绝先于实体存在性、角色实体缺失 fail-fast、手机占用可读 409；数据库唯一键
    DataIntegrityViolation 冲突回查映射回「用户名已存在」且不写密码历史、不绑定关系；
    创建成功全链——哈希落库非明文、password_expired=1 首登强制改密、初始口令入密码
    历史、岗位可选兼任透传。
- **测试**：后端 1247 → 1268 例全过（新增 21 例；两个新测试类 14 + 7）；前端 165 例不变。
  定向命令见验收手册 §3.6en。
- **验证**：Lint（0 errors / 22 warnings）、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：本批为「计划内分批推进」的又一批次，非一次性收口——security 剩余项
  （OAuth2 回调端点、在线会话服务编排）与 system 剩余项（角色/菜单/接口资源服务链）
  依计划后续批次继续；JaCoCo 离线不可用，CI 阈值维持起步线（Q3 决策不变）。

### 门禁契约别名归组、前端格式收敛与 APM 大盘参考件（一次性多项收尾）

- **背景**：对待办清单一次性盘点时发现——门禁 api-contract 报告的多条 `backend_only`
  （message-reads/announcement-reads 统计、告警收件箱、租户隔离审计、CMS 预览、任务认领等）
  实为**双路径别名伪缺口**：控制器以 `@RequestMapping({"/api/a", "/api/b"})` 注册别名，
  前端消费其一，另一条别名永远落进 backend_only，误导契约审计产生「缺前端视图」的误判
  （逐项核实：上述功能均已在 StationMessageView/AnnouncementView/AlertInbox 相关视图/
  TenantIsolationView/ArticleView/approvalActions 中实现）。
- **实现**：
  - `check-api-contract.py` 别名归组：新增 `backend_alias_groups()`（同一控制器同一方法级
    子路径经多个类级 base 展开的别名组）与纯函数 `filter_backend_only()`——任一别名被前端
    消费即整组视为已消费；INFO 汇总新增「backend_only N（别名归组抑制 M 条）」。实测
    backend_only 36 → 22，抑制 14 条伪缺口；剩余为 OAuth2/探针/工作流实例详情等真实
    未接入端点。
  - 前端 `eslint --fix` 全量收敛：warnings 7325 → 22（0 errors），diff 为纯格式化
    （`vue/max-attributes-per-line` 等自动修复项，96 文件 +15.5k/-3.3k 行，无逻辑变更），
    残留 22 条为 no-console 等不可自动修复项。
  - 新增 `scripts/grafana/app-overview.json`：Grafana 大盘参考件（R14 可选交付），基于
    Micrometer→Prometheus 规范指标 7 面板（CPU/JVM 内存/HTTP QPS/5xx 错误率/p95·p99
    时延/HikariCP/GC 暂停），导入即用；租户维度指标经应用内 REST（前端 TenantMetricsTab
    消费）不进本盘，JSON 内注释已注明。
  - `docs/USAGE.md` 新增 §8「Kafka 有序消费的自研 handler 约定」：worker 线程无
    TenantContext，业务方 handler 涉租户表读写须显式设置作用域/旁路（R71 查证结论文档化）。
- **测试**：`test_check_api_contract.py` 增 3 例（别名组抑制纯函数 ×2、真实仓库别名组识别
  与收敛效果），11 → 17 例全过；后端 1247 例不变全过，前端 165 例不变全过。
- **验证**：Lint（0 errors / 22 warnings）、前端 Vitest、Vite 生产构建、门禁 `--strict`
  全绿（契约检查输出含别名归组抑制数）。
- **注意**：同轮核实未改代码的裁决——① `/api/workflow/instances/{id}` 实例详情未被前端
  直连，但审批门户 `/api/approval/portal/detail` 已完整覆盖同等信息（同源委托
  `workflowService.detail`），作为 REST 层能力保留；② 审计导出豁免明文按「隐私优先」
  默认维持视图级掩码（放行仅指策略中心显式配置，且导出文件不出现原始 IP 的兜底边界
  不变）；③ 测试覆盖率批次推进（TokenService/系统主链路）、组件挂载测试（缺
  `@vue/test-utils`）、网关模块（离线仓库无 Spring Cloud Gateway）、远端配置中心适配、
  小程序壳、AI 评测等项受离线仓库/外部环境限制，保持计划态未纳入本轮。

### 无作用域租户告警由一次性改为时间窗节流（TenantEnforcement.shouldWarnNoScope）

- **背景**：`shouldEnforce` 位于每次数据访问的裁决热路径，其无作用域告警（enforce=true
  且线程无 TenantContext 时收紧到默认租户）原为全局一次性（AtomicBoolean compareAndSet）：
  首个瞬态命中（如启动期探测）即永久静音——异步任务真正漏设作用域时运维反而无从感知，
  告警失去持续守护能力。此为候选池遗留的节流改进项。
- **实现**：
  - 改为时间窗节流（`NO_SCOPE_WARN_INTERVAL_MILLIS=60s`）：窗口内重复命中仅累计抑制
    计数，不再逐条刷日志；告警正文携带「窗口内已抑制 N 次同类告警」，与既有节流先例
    （`OrderedKafkaConsumer` 提交失败「10s 内仅告警一次，累计 N 次」）同型，按热路径
    频率放宽到 60s。
  - 节流裁决抽为包级可见纯函数 `shouldWarnNoScope(nowMillis)`（时刻由调用方传入，
    离线可测）；并发 CAS 失败视为「他线程刚告警」，同样计入抑制，告警频率严格受限。
  - 新增公开观测口 `noScopeWarnSuppressedCount()`；窗口过期后告警放行并保留累计抑制数。
  - 裁决行为零变化：`shouldEnforce`/`currentTenantId` 的收紧语义与既有用例全部兼容。
- **测试**：`TenantEnforcementTest` 增 3 例：窗口内抑制并累计计数（含窗口边界 59_999/
  60_000ms）、并发 CAS 失败同计入抑制、enforce 无作用域走节流路径且裁决不变。
  后端 1244 → 1247 例全过，前端 165 例不变。
- **验证**：Lint（0 errors）、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：60s 窗口为常量（非配置项），节流仅影响日志频率、不影响任何数据访问裁决；
  抑制计数随进程生命周期累计，重启清零。同时完成候选池遗留的 Kafka `OrderedKafkaConsumer`
  租户口径查证：框架内置 handler 仅日志无 DB 访问，死信表 `sys_kafka_poison` 无 tenant_id
  列且 `withTenant` 对无列表原样放行——该线程无租户作用域需求，业务自研 handler 的
  作用域设置属业务方职责，记录为排除项、无需改动。

### 审计日志导出脱敏策略按当前发起人解析（AuditLogExportTask）

- **背景**：R69 注意事项中明确的独立事项——`AuditLogExportTask` 以硬编码
  `EXPORT_TENANT=0L` + 空 `roles` 解析 `audit.ip` 脱敏策略：策略中心按租户隔离，
  租户级 `audit.ip` 策略被忽略、`ROLE_EXEMPT` 角色豁免永不生效，与该类自述的
  「管理员在脱敏策略中心集中管控 IP 脱敏算法与角色豁免」设计意图矛盾。而导出中心
  `downloadAsync` 早已向导出线程传播 SecurityContext（R53-54 先例），同步导出本就在
  请求线程上——主体信息一直可用，只是解析入口未接线。
- **实现**：
  - 改用既有但全仓无调用方的 `MaskStrategyResolver.resolveForCurrentUser(facade, ...)`
    入口：按当前导出发起人主体解析租户与豁免角色——租户级策略生效（平台默认策略仍被
    继承，租户侧可覆盖）、策略中心配置的角色豁免生效。
  - 无主体的系统级场景（如测试直调、未来定时归档）回落平台租户(0)且无豁免角色，
    与旧 `EXPORT_TENANT=0L + Set.of()` 行为完全兼容；删除 `EXPORT_TENANT` 常量。
  - 数据面不变：仍以 `sensitiveVisible=false` 查询（摘要与 IP 视图级脱敏），
    放行语义仅指策略中心显式配置的豁免，与「即便持有 system:audit:sensitive 也不放行
    原文」的查询面收敛互不冲突。
- **测试**：新增 `AuditLogExportTaskTenantMaskTest` 5 例：租户策略 + 豁免角色生效
  （旧实现下必失败的有效回归）、非豁免角色仍脱敏、租户无策略继承平台默认、无主体
  回落平台租户且无豁免（兼容性）、无策略回落默认 IP 掩码。后端 1239 → 1244 例全过，
  前端 165 例不变。
- **验证**：Lint（0 errors）、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：豁免放行的是视图级已掩码值（`AuditLogView` 的 IP 一律先经 `maskIp`），
  不改变「导出文件不出现原始 IP」的兜底边界；租户管理员导出的数据行本身仍按
  TenantContext 作用域过滤，跨租户行不可见。

### 审计日志租户归属捕获侧定格（AuditAspect / AuditRecord / AuditLogService）

- **背景**：裸查询审计收官后复核写路径归属发现——`AuditRecord` 不携带租户字段，
  `AuditLogService.toEntity` 硬编码 `entity.setTenantId(0L)`；而审计落库在
  `auditExecutor` 线程（无租户上下文）异步执行，且落库表 `sys_operation_log` 为租户
  隔离表——强隔离开启后租户管理员的一切操作留痕全部归属平台租户，租户作用域读
  （SqlWriters 自动装饰）看不到自己的审计记录，审计可追责性对租户侧失效。
- **实现**：
  - `AuditRecord` 新增 `tenantId` 字段与 fluent `tenant(Long)`：租户归属必须在捕获侧
    （调用方线程）定格，异步落库线程无上下文无法回溯。
  - `AuditAspect.build` 捕获口径与读路径无作用域语义一致：已设置 `TenantContext` 取
    `requireTenantId()`；未设置但 `TenantEnforcement.isEnabled()` 时收紧到配置默认
    租户（`currentTenantId()`）；隔离未开启且无作用域记 null（系统级操作）。
  - `AuditLogService.toEntity` 改取 `record.getTenantId()`，null 回落 `0L` 平台租户，
    与旧行为兼容（`build`/`toEntity` 改包级可见供测试，沿用先例模式）。
- **测试**：新增 `AuditTenantAttributionTest` 5 例：捕获当前作用域、enforce 无作用域
  回落默认租户、无上下文且隔离关闭记 null、toEntity 映射（42 与 null→0）、fluent
  字段与 getter 列保留。后端 1234 → 1239 例全过，前端 165 例不变。
- **验证**：Lint（0 errors）、前端 Vitest、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：读路径无需改动——`sys_operation_log` 查询（query/keysetPage/
  findByTraceId/recentActivities）均经 SqlWriters 自动装饰，归属修复后租户侧即可见；
  `AuditLogExportTask.EXPORT_TENANT=0L` 仅用于脱敏策略解析（非行过滤），租户管理员
  导出暂按平台脱敏策略处理，如需按租户精化属后续独立事项。

### platformTables 配置漂移启动期校验强化（TenantEnforcement.validateConfiguration）

- **背景**：R62 复核中确认的配置漂移风险——`app.tenant.platform-tables` 是自由列表，
  原启动护栏仅校验「非空」：①若运维将某张共享维表（如 `sys_dict_data`）移出豁免列表，
  强隔离开启后该表查询会被错误追加 `tenant_id` 过滤，而其读取路径与缓存键均按
  「无租户过滤」实现——平台数据不可见、缓存键与查询口径分裂（R62 曾据此排除
  DictDataService 缓存缺陷，其成立前提正是本漂移）；②列表中的拼写错误（如
  `sys_dict_typ`）静默失效，不会匹配任何实际豁免判断，无人察觉。
- **实现**：
  - `validateConfiguration` 新增两项校验（仅 `enforce=true` 时生效，由 framework 模块
    `TenantEnforcementValidator` 启动期调用，既有链路不变）：
    ① 平台共享维表基线（`sys_tenant`/`sys_menu`/`sys_dict_type`/`sys_dict_data`/
    `sys_config`/`sys_api_resource`，与默认列表一致）缺失任一即 `IllegalStateException`
    fail-fast，错误信息含缺失表名与可操作修正建议（明确「确需行级隔离须先同步调整
    查询与缓存键实现」）；② 列表中出现 `SqlTables` 目录外的表名仅 warn 告警不阻断
    （目录外表名不影响既有查询，目录经反射扫描静态 `TableRef` 常量并缓存，随目录
    演进自动同步）。
  - 纯启动期守卫，无运行时行为变化、无前端改动、无 API 变更。
- **测试**：`TenantEnforcementTest` 增 4 例：缺失共享维表 fail-fast（错误含表名）、
  六表齐全通过、含拼写漂移条目仍通过（告警路径实测输出）、`enforce=false` 不校验。
  后端 1230 → 1234 例全过，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：fail-fast 的六表基线与 `TenantProperties` 默认列表、既有错误提示文案保持
  同源；若未来架构演进（如字典数据改为行级隔离），应同步修改 `REQUIRED_SHARED_TABLES`
  与相应查询/缓存实现，本护栏正是为防「只改配置不改代码」的半截迁移而设。

### 浏览计数自增补租户装饰（CmsArticleService / DashboardTemplateService.incrementViewCount）

- **背景**：全仓裸查询扫描（R65 起系统性复核）收官阶段发现两处同构缺陷——文章浏览
  计数与看板模板浏览计数的自增均为裸 update 直改租户隔离表（`cms_article` /
  `sys_dashboard_template`），且 id 来自 `POST /{id}/view` 路径参数、无前置装饰读取：
  强隔离开启时可直接误增跨租户文章/模板的浏览计数（对照：`FileService.download` 的
  下载计数已带 `withTenant`，本两处为漏网点）。
- **实现**：
  - 两服务各抽出 `viewCountCondition(id)`（id 边界外包 `SqlWriters.withTenant`，
    测试与查询体共用）；跨租户 id 命中 0 行、静默无副作用，与「失败仅告警不阻塞」
    的既有语义一致。无前端改动、无 API 变更，计数行为仅收紧租户边界。
- **测试**：新增 `CmsArticleViewCountTenantScopeTest` 2 例 +
  `DashboardTemplateViewCountTenantScopeTest` 2 例（mockStatic(TenantEnforcement)
  模式）：enforce=true 条件含 `tenant_id` 且绑定当前租户 42、id 边界保留；
  enforce=false 不追加租户条件。后端 1226 → 1230 例全过，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：同轮复核并排除收官清单——`IdempotencyService` 全部读/写经 `keyCondition`
  单点装饰（`purgeExpired` 全局清理为设计语义）、IM 会话批量预载（R61）与安全域
  （R66 已裁决）以全局唯一 id 为访问边界、`MonitorService`/`LoginLogService` 统计
  聚合已自带租户口径——全仓裸查询审计至此无已知残留。

### 审批受让人解析补租户装饰（workflow AssigneeResolver）

- **背景**：全仓裸查询扫描（R65 起的系统性复核）发现 workflow 受让人解析全链路为
  裸 select 直查租户隔离表——`sys_role`（按 role_code 查角色，3 处）、`sys_org`
  （发布期存在性校验）、`sys_user`（USER 直查 + 活跃用户子查询）、`sys_user_role` /
  `sys_user_org`（多对多解析，5 处）共 7 类查询点均无租户装饰。强隔离开启时租户 A
  的流程可按相同 `role_code`/`org_id`/用户 ID 解析到租户 B 的审批人——跨租户受让人
  泄露（USER/INITIATOR 直传 ID 亦可在其他租户存活）。
- **实现**：
  - 抽出 `roleByCodeCondition` / `orgExistsCondition` / `activeUserCondition` 三个
    「已装饰」条件产出点（`SqlWriters.withTenant` 外包原边界条件，测试与查询体共用）；
    `resolveByUserIds` 的 USER 直查、`primaryOrgOf`、`userIdsByRole` / `userIdsByOrg` /
    `userIdsByRoleInOrg`（含内层部门子查询）逐点补装饰；`deleted=0`/`is_primary=1`
    等原过滤语义不变。
  - 同轮复核并排除：security 域（`TokenVersionService` / `RefreshTokenService` /
    `SessionCleanupService`）裸读/写以全局唯一 id/token_hash 为访问边界，且运行在
    认证链路中租户上下文时序无保证（装饰反而可能破坏鉴权）——`markRead` 先例语义；
    `OnlineUserService` 心跳/下线写以 user_id+device_id 为边界、空闲回收为全局系统
    语义；`AuditLogService.purgeBefore` 按时间全局留存清理为设计语义。
  - 无前端改动、无 API 变更；解析行为除「候选集限定当前租户」外完全一致。
- **测试**：新增 `AssigneeResolverTenantScopeTest` 4 例（mockStatic(TenantEnforcement)
  模式）：enforce=true 三个条件产出点均含 `tenant_id` 且绑定当前租户 42、原边界
  （role_code/部门 id/deleted）保留；enforce=false 不追加租户条件。后端
  1222 → 1226 例全过，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：workflow 引擎若由无租户上下文的线程触发（如未来增加的超时升级作业），
  装饰读将按 fail-closed 返回空候选（发起被「受让人为空」拦截），与隔离哲学一致；
  届时应为该作业显式恢复租户作用域（R64 `callWith` 快照模式）。`sys_role` 含
  `tenant_id` 列但**不在** `platformTables` 默认豁免列表，属租户隔离表——角色解析
  此前按 role_code 全局匹配正是本次泄露根因。

### 已读回执关键字子查询补未删除过滤、租户装饰与 LIKE 转义（MessageReadService / AnnouncementReadService）

- **背景**：全仓裸查询扫描发现两处同构缺陷——站内信回执分页与公告已读回执分页的
  「阅读人关键字」子查询均为裸 select 直查 `sys_user`（租户隔离表），三重问题：
  ① 无 `notDeleted` 过滤（已删除用户命中关键字，回执名单混入幽灵用户）；② 无租户
  装饰（强隔离开启时子查询逃逸租户作用域，与主分页 `SqlWriters.page` 自动隔离口径
  分裂）；③ LIKE 通配符未转义（`%/_` 被当作通配符——R59 全仓 LIKE 收敛的漏网调用点，
  与 `listStats` 等已修复点同文件并存）。
- **实现**：
  - 两服务各抽出 `readerKeywordCondition(keyword)`：`notDeleted + withTenant +
    likePattern/ESCAPE` 三合一的条件单一产出点，display_name/username 双列 OR 匹配
    语义不变；子查询 where 直接使用。测试与查询体共用。
  - 同轮扫描复核其余裸查询：`MessageService.resolveReceivers` 的 USER_ROLE/USER_ORG
    子查询虽无装饰，但外层 USER 查询（fetchList）自动隔离，跨租户 user_id 被外层
    过滤排除，无泄露；`markRead`/`markAllRead` 裸更新以 user_id/已装饰读取所得 id
    为访问边界（ImMessageService 先例语义）；统计聚合（R57/R60 已修复点）均自带
    租户口径——均不构成本轮缺陷。
  - 无前端改动、无 API 变更，关键字匹配行为除「排除已删除用户」外保持一致。
- **测试**：新增 `MessageReceiptKeywordConditionTest` 3 例 +
  `AnnouncementReceiptKeywordConditionTest` 3 例（mockStatic(TenantEnforcement) 模式）：
  强隔离开启时条件含 `tenant_id` 且绑定当前租户 42、未删除过滤保留、双列匹配保留；
  隔离关闭不追加租户条件；`a%b_c` 关键字转义为 `%a\%b\_c%` 且带 ESCAPE 子句。
  后端 1216 → 1222 例全过，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：回执行在投递时已锁定 user_id，子查询装饰不影响既有回执的展示，仅收紧
  「关键字 → user_id 候选集」的口径（排除已删除/跨租户/含通配符误匹配）；如前端存在
  以 `*` 等字符进行的模糊搜索引导文案，无需变更（通配符语义从未承诺）。

### 异步通知派发传播租户上下文（NotificationService.dispatchAsync）

- **背景**：R63 注意项确认的遗留缺陷——`dispatchAsync` 在 `notificationExecutor`
  线程池执行且未传递租户上下文：强隔离开启时异步线程无作用域，偏好行/免打扰/渠道
  总开关/地址反查等自动装饰读按默认租户过滤无行，M13/M14 两道接收侧过滤链路在异步
  派发下整体降级为默认放行（退订与免打扰失效）。同步派发不受影响；重试退避在调用
  线程内等待，无需额外传播。
- **实现**：
  - `TenantContext` 新增 `callWith(scope, Supplier<T>)`：与 `runWith` 同语义的有返回值
    重载（独立命名避免 lambda 在 Runnable/Supplier 间的编译歧义）——进入快照作用域、
    结束后恢复线程原作用域（无原作用域则清除），支持嵌套与异常路径恢复。
  - `dispatchAsync` 提交前在调用线程快照 `TenantContext.current()`，异步线程内经
    `callWith` 恢复后执行完整 `dispatch` 链路；调用线程无作用域（系统级触发）时保持
    既有行为不变（不伪造作用域）。无前端改动、无 API 变更。
- **测试**：新增 `NotificationDispatchContextPropagationTest` 4 例（先例
  `ExportContextPropagationTest`）：异步投递继承调用线程租户作用域（含平台管理员
  标记）；旁路作用域经 `runWithBypass` 提交后随快照传播且不回写调用线程；无作用域
  提交保持既有行为；单线程池复用场景下 `callWith` 结束后无作用域残留。
  `TenantContextTest` 增 2 例（callWith 返回值/作用域切换/平台管理员标记生效、
  无原作用域清除与异常路径恢复）。后端 1210 → 1216 例全过，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：快照语义为「提交时刻的调用线程作用域」——提交后调用线程切换作用域不影响
  在途任务；认证主体（SecurityContext）不随本传播走，异步派发内的审计留痕仍以消息
  载体为准（与既有 M12 语义一致）。若其他 `@Async`/线程池路径存在同类缺省，可复用
  `callWith` 快照模式（导出任务、通知派发两处先例）。

### 通知偏好与地址反查裸 USER 读取补租户装饰（NotificationPreferenceService / NotificationSupport）

- **背景**：审计候选复核中确认两处裸投影查询逃逸租户作用域——①
  `NotificationPreferenceService.fetchChannelMaster`（渠道总开关，`dsl.select` 直查
  `sys_user`）；② `NotificationSupport.fetchUserIdsByAddress`（地址 → userId 反查，
  同为裸 `dsl.select`）。二者均为租户隔离表（`sys_user`）上的未装饰读取，而同一偏好
  过滤链路中偏好行走 `SqlWriters.fetchList`（自动装饰）——强隔离开启时同路径两段读取
  口径分裂。地址反查被偏好过滤、免打扰过滤与 M15 退订链接注入三处共用。
- **实现**：
  - 抽出 `channelMasterCondition(column, userIds)` 与 `addressUserCondition(column, distinct)`：
    原 user_id/地址 IN + 未删除条件外包 `SqlWriters.withTenant` 租户装饰，作为查询体与
    测试共用的单一产出点；两个裸查询的 where 直接使用。
  - 同轮复核排除 `TenantGovernanceService`：其治理统计经 `@TenantIgnorable` 旁路作用域
    （`TenantEnforcement.shouldEnforce` 对 bypass 返回 false），`SqlWriters.count` 与裸
    update 均不会被装饰，跨租户全量可见是设计语义，非缺陷。
  - 无前端改动、无 API 变更，过滤行为语义完全一致（仅条件追加租户谓词）。
- **测试**：新增 `NotificationPreferenceTenantScopeTest` 2 例 + `NotificationSupportTenantScopeTest`
  2 例（mockStatic(TenantEnforcement) 模式，先例 R57）：强隔离开启时条件含 `tenant_id`
  且绑定当前租户 42、原有边界保留；隔离关闭不追加租户条件。后端 1206 → 1210 例全过，
  前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：`dispatchAsync` 在 `notificationExecutor` 上执行且未传递租户上下文——异步
  派发下本就处于「默认租户 → 自动装饰读无行 → 默认放行」的一致降级态，本轮装饰不改变
  该行为（总开关/地址反查与偏好行同步降级）；若需异步路径完整偏好过滤，后续可将
  `TenantContext` 快照传递接入 `dispatchAsync`（可参考导出任务的上下文传播先例）。
  免登录退订端点（`unsubscribe`）以令牌承载 userId、无登录主体，租户上下文依赖请求头
  缺省回落，如遇跨租户退订异常需优先排查该回落口径。

### 站内信收件箱偏移分页补租户装饰（MessageService.pageMine）

- **背景**：审计发现 `pageMine`（我的消息偏移分页）的计数与明细口径分裂——计数走
  `SqlWriters.count`（内部自动经 `withTenant` 注入租户过滤），而分页明细为裸投影查询
  （`dsl.select(...).from(sys_message_receipt)` 无装饰）。`sys_message_receipt` 为租户
  隔离表（含 `tenant_id`，不在平台维表豁免列表），强隔离开启（`app.tenant.enforce=true`）
  时明细逃逸租户作用域，且可能与 total 口径不一致。游标分页（`pageMineKeyset`）已在
  R58 经 `KeysetPager` 内部装饰，无此问题。
- **实现**：
  - 抽出 `mineCondition(userId, onlyUnread)`：user_id 边界 + 可选未读过滤 + `withTenant`
    租户装饰，作为收件箱筛选条件的单一产出点；分页明细 select 直接使用。
  - 计数改走 `SqlWriters.countGlobal` 承接「已装饰」条件——`countGlobal` 为显式全局口径
    （不再自动装饰），既保证计数与明细共用同一条件、口径严格一致，又避免
    `SqlWriters.count` 二次装饰导致 `tenant_id` 谓词重复追加。
  - 发送路径（`doSend` / `resolveReceivers`）与未读数、已读标记等其余收件路径本就经
    `SqlWriters` 自动装饰，未改动；`markRead` / `markAllRead` 的裸更新以 user_id /
    已装饰读取所得 id 为访问边界，维持既有语义。无前端改动、无 API 变更。
- **测试**：新增 `MessageMineConditionTest` 3 例（mockStatic(TenantEnforcement) 模式，
  先例 R57）：强隔离开启时条件含 `tenant_id` 且绑定当前租户 42、user_id 边界保留；
  隔离关闭不追加租户条件；`onlyUnread=true` 时未读过滤与租户过滤共存。
  后端 1203 → 1206 例全过，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：`sys_message_receipt` 行在发送事务内以投递时租户落库（insert 自动填充
  tenant_id），消息与回执租户恒一致；如未来出现「平台广播跨租户投递」需求，需同步
  评估本条件的租户口径与 `buildMineViews` 中消息批量装载（自动装饰）的匹配关系。

### 会话列表 N+1 批量预载（ImConversationService.listMyConversations）

- **背景**：IM 最热读路径 `listMyConversations` 为逐会话子查询形态——每个会话 4 次查询
  （fetchById 会话、成员列表、未读计数、最近消息），无分页全量返回：用户有 N 个会话即
  约 4N+1 条 SQL，往返次数与会话数线性增长，会话多时列表页显著变慢。
- **实现**：
  - 批量预载改为固定 5 条 SQL（与会话数无关）：①我的成员行 ②会话 `id IN (...)` ③
    全体成员 `conversation_id IN (...)` ④最近消息（按会话聚合 `max(id)` 后按 id 批量取，
    两查替代 N 查）⑤未读分组计数（单查询按会话分组：他人发送、未撤回、id 大于各自
    已读游标，游标为空视为全部未读——与 `computeUnread` 逐条口径一致）。
  - 视图装配抽出共享入口：列表路径消费预载数据，详情路径（`getConversation`）保持
    既有单查形态；成员口径（仅过滤逻辑删除）、排序（最近消息时间倒序）与原实现一致。
  - 无前端改动、无 API 变更，响应字段与语义完全一致。
- **测试**：新增 `ImConversationListBatchTest` 2 例（mockStatic(SqlWriters) 依调用序
  打桩 + SqlStatement RETURNS_SELF 链 mock：双会话装配断言排序/未读/成员/预览、
  并验证 2 次 raw 聚合查询；无成员时返回空列表）。后端 1201 → 1203 例全过，
  前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：未读分组查询按会话构造 OR 谓词后 GROUP BY，会话数极大时 OR 子句变长，
  如出现超长 SQL 可演进为游标快照表（当前规模无必要）；最近消息取各会话 `max(id)` 的
  未删除行，与原 `fetchTop` 单查口径一致。

### 去重计数下推 SQL 消除内存无界聚合（MonitorService / LoginLogService）

- **背景**：审计发现两处以 `selectDistinct(...).fetch().size()` 形态在应用内存计数：
  `MonitorService.onlineSummary`（活跃会话数 / 在线用户数）与
  `LoginLogService.summary`（去重登录用户数）——把**全量**去重结果拉进堆内再取 size，
  活跃会话量大或登录日志长期累积时内存无界（与项目此前「fetchTop 下推 LIMIT 防 OOM」
  的整改方向相悖）。同模式全仓已无其他残留。
- **实现**：
  - 两处改为 `DSL.countDistinct(field)` 单行 SQL 聚合（`COUNT(DISTINCT ...)`)，计数在
    数据库侧完成，返回单行单值；空结果置 0（与既有 null 防护一致）。
  - 租户口径不变（R58 已使条件自带 withTenant）。无前端改动、无 API 变更，
    响应字段与语义完全一致。
- **测试**：新增 `CountDistinctRenderTest`（渲染为 `count(distinct col)`、不引入绑定
  参数），并以注释锁定该口径禁止回退为内存计数。后端 1200 → 1201 例全过，
  前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：`COUNT(DISTINCT)` 与 `selectDistinct().size()` 语义一致（均不计 NULL 值），
  计数结果不变；大表场景数据库侧聚合性能亦优于全量拉取。

### LIKE 模式全仓统一通配符转义（SqlWriters.likePattern + 12 处调用点收敛）

- **背景**：R57/R58 修复登录/通知/短信日志时确立了「关键字 LIKE 必须转义通配符 +
  `ESCAPE '\\'`」的口径（与 `ReportService.keywordCondition` 一致），但全仓仍有
  12 个文件约 16 处筛选条件以 `"%" + 输入 + "%"` 原样拼接模式——用户输入中的
  `%` / `_` 充当通配符改变匹配语义（如输入 `a%` 意外匹配任意后缀），且与已修复
  模块口径漂移。
- **实现**：
  - `SqlWriters` 新增共享纯函数 `likePattern(raw)`（trim + 通配符转义，null 原样返回），
    作为全仓统一 LIKE 模式构造入口；`Field` 补 `likeIgnoreCase(value, escape)` 带
    ESCAPE 子句重载。
  - 收敛 12 处调用点：看板模板名、审计日志操作人、工作流实例关键字、监控异常日志
    关键字、定时任务名（likeIgnoreCase）、通知模板关键字、公告标题、用户名/姓名、
    表单提交人/数据关键字、开放平台 client_id、在线用户名/IP、登录限制用户名、
    文件上传人/原名（page/listAll/keysetPage 三路径）。
  - `CmsArticleRules.likePattern`（既有规则函数）就地补转义，CMS 3 处标题筛选调用点
    补 ESCAPE 子句。无前端改动、无 API 变更。
- **测试**：新增 `SqlWritersLikePatternTest` 4 例（likePattern 转义 + trim + null、
  like / likeIgnoreCase 的 ESCAPE 渲染与绑定值、与 Report 口径的端到端组合）；
  `CmsArticleRulesTest` 期望同步为转义后模式（`%a%b%` → `%a\%b%`，并补 `_` 用例）。
  后端 1196 → 1200 例全过，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：行为修正——含字面 `%` / `_` 的筛选输入此后按字面匹配（此前充当通配符）；
  转义字符为反斜杠，MySQL LIKE 默认转义符即反斜杠，显式 ESCAPE 子句保证方言明确性；
  后续新增筛选条件应一律走 `SqlWriters.likePattern`，不再手拼模式。

### Keyset 分页读取入口租户隔离与登录日志/在线统计口径补齐（KeysetPager / LoginLogService / MonitorService）

- **背景**：租户口径审计第三轮发现框架级缺口——`KeysetPager`（keyset 游标分页引擎）为
  直连 DSL 读取入口，**不做** `SqlWriters.withTenant` 租户装饰，6 个调用方
  （`UserService.listKeyset` / `MessageService` 收件与消息列表 / `LoginLogService.page` /
  `FileService` 文件列表 / `AuditLogService.keysetPage`）的查询条件均无租户过滤：
  强隔离开启时用户列表、文件列表、审计日志等跨租户泄露（比 R57 的摘要统计更直接）。
  另两处同类残留：`LoginLogService` 三条读路径（page / summary / listForExport）与
  `MonitorService.onlineSummary`（裸 selectCount / selectDistinct，与 onlineSessions
  列表路径口径漂移）。
- **实现**：
  - `KeysetPager.query` 单点接入 `SqlWriters.withTenant`（新增包级 `tenantScoped` 装饰
    入口，与 `SqlWriters.scopedSelect` 同口径）：6 个调用方一次修复；enforce 关闭或表无
    `tenant_id` 列时原样返回，单租户部署零回归。
  - `LoginLogService.buildCondition` 统一套 withTenant（覆盖 page / summary /
    listForExport 三条读路径），方法改静态包级可见；用户名 / IP / 关键字 LIKE 补通配符
    转义 + `ESCAPE '\\'` 子句（与 `ReportService.keywordCondition` 口径一致）。
  - `MonitorService.onlineSummary` 抽取 `onlineActiveCond` 并套 withTenant，与
    `onlineSessions` 列表路径口径对齐。无前端改动、无 API 变更。
- **测试**：新增 3 个测试类共 9 例——`KeysetPagerTenantScopeTest` 4 例（enforce 下绑定
  当前租户、隔离关闭零回归、跨租户旁路放行、无 tenant_id 列的平台维表原样返回）、
  `LoginLogConditionTest` 3 例（enforce 绑定当前租户、隔离关闭、用户名与关键字通配符
  转义）、`MonitorOnlineCondTest` 2 例（enforce 绑定当前租户、隔离关闭）。
  后端 1187 → 1196 例全过，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：与 R56/R57 同一模式——调用方经 `SqlWriters.count/page` 的路径会出现重复
  租户谓词（语义幂等）；`MetricSampler`（告警指标采样）按设计保持平台级跨租户全局口径
  （告警规则面向全平台阈值），不在本轮范围；`KeysetPager` 为框架公共入口，后续新增
  keyset 调用方自动获得租户装饰。

### 通知/短信记录摘要租户口径与关键字通配符转义（NotificationRecordService / SmsRecordService）

- **背景**：system 模块审计发现两处裸 DSL 聚合缺租户口径——`summary()` 直接
  `dsl.selectCount` / `dsl.select(max(sent_at))`，筛选条件未套 `SqlWriters.withTenant`：
  强隔离开启时统计摘要（总数/成功率/最近发送时间）跨租户汇总，与同页分页列表
  （经 `SqlWriters.page` 自动隔离）口径漂移，租户管理员看到其他租户的发送量。
  另两处 `buildCondition` 的关键字模糊匹配未转义 LIKE 通配符（`%` / `_` 原样拼入
  模式），用户输入可改变匹配语义——与 `ReportService.keywordCondition`（有转义 +
  ESCAPE 子句）口径不一致。
- **实现**：
  - 两服务 `buildCondition` 末尾统一套 `SqlWriters.withTenant(table, cond)`：summary 的
    裸聚合自带租户过滤；page 经 `SqlWriters.page` 重复施加同义谓词（幂等、无正确性影响）。
    隔离关闭时不追加条件，单租户部署行为不变。
  - 关键字改用转义模式 `%kw%`（`%` / `_` → `\%` / `\_`）并带 `ESCAPE '\\'` 子句，
    两个服务口径对齐。
  - 方法改静态包级可见以便直接单测。无前端改动、无 API 变更。
- **测试**：新增 `NotificationRecordConditionTest` / `SmsRecordConditionTest` 各 3 例
  （强隔离下绑定当前租户且时间窗保留、隔离关闭不追加条件、关键字 `%a%b_c` 转义为
  `%a\%b\_c%` 且 LIKE 带 ESCAPE）。scaffold-system 270 例、后端 1181 → 1187 例全过，
  前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：与 R56 报表修复同一模式——租户口径在条件构造处统一施加，`SqlWriters.count/page`
  调用方会出现重复租户谓词（语义幂等）；通配符转义后含字面 `%` / `_` 的关键字将按字面
  匹配（此前会充当通配符），属行为修正而非回归。

### 报表聚合租户口径修复：条件构建统一走 withTenant（ReportService）

- **背景**：workbench 模块审计发现报表聚合与 R55 修复的 `JobService.buildCondition` 同类
  问题——`statCondition` / `baseCondition` 硬编码 `tenant_id = 0`：①强隔离开启时，经
  `SqlWriters.count` 聚合的口径与内部 `withTenant` 自动条件叠加为
  `tenant_id=0 AND tenant_id=<当前租户>` 矛盾条件，汇总/趋势/分布/明细整体恒为空；
  ②裸 `dsl.select` 聚合（活跃数、耗时分布、P95、Top 接口等十余处直连查询）唯一的租户
  过滤就是该硬编码，租户用户会被错误收敛到平台租户 0 的日志，看不到自己租户的数据。
- **实现**：
  - 两处条件构建器改为 `SqlWriters.withTenant(t, null)` 按当前租户作用域施加过滤（与
    `IdempotencyService` / `FileService` 直连 DSL 查询的既定模式一致，也与日志写入时的
    租户归属同源）：enforce 开启 → 绑定当前租户 ID；隔离关闭 → 不追加条件，单租户
    部署（全量数据本就在租户 0）聚合结果不变。
  - 覆盖主报表与下钻全链路（两构建器为同源入口，drill 复用）；方法/类注释同步修正
    过时的「单租户口径」说明。无前端改动、无 API 变更。
- **测试**：新增 `ReportServiceTenantScopeTest` 3 例——baseCondition 强隔离下绑定当前
  租户（42）、statCondition 强隔离下绑定任务日志租户口径（7）且时间窗过滤保留、隔离
  关闭时不追加租户条件（单租户行为不变）。workbench 模块 24 例、后端 1178 → 1181 例
  全过，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：`SqlWriters.count` 场景下租户条件会出现于 cond 与 withTenant 两处（谓词重复、
  语义幂等、无正确性影响）；裸 DSL 聚合在隔离关闭时不再显式过滤 `tenant_id=0`，多租户
  数据混存且未开启强隔离的部署需自行开启 enforce 才能获得租户隔离（与写入侧
  `fillAutoColumns` 的口径完全对称）。

### 定时任务域租户口径修复：查询条件、恢复与执行三大作用域（JobService / JobScheduleRecovery / JobExecutor）

- **背景**：job 模块审计发现三处与 `TenantEnforcement` 交互的租户口径问题：
  ①`JobService.buildCondition` 硬编码 `tenant_id=0`——强隔离开启时与 `SqlWriters.page/count`
  内部 `withTenant` 自动条件叠加为 `tenant_id=0 AND tenant_id=<当前租户>`，任何租户（含
  平台侧）任务列表恒为空；②`JobScheduleRecovery` 启动恢复无租户作用域——enforce 开启时
  `fetchList` 被自动收紧到默认租户，其他租户 RUNNING/WAITING 任务重启后漏恢复（调度
  静默丢失）；③`JobExecutor` 同样无作用域——加载 job 受 enforce 收紧影响且执行链
  （handler / recordResult / onJobSuccess 写库）落到错误租户口径。
- **实现**：
  - `buildCondition` 移除硬编码 `tenant_id=0`，仅保留 `notDeleted`；租户口径交由
    `SqlWriters.page/count` 的 `withTenant` 统一施加。
  - `JobScheduleRecovery.run` 整体包 `TenantContext.runWith(new TenantScope(0L, true, true),
    this::recoverAll)`：恢复是平台级运维动作，以 bypass 作用域跨租户取数，结束后上下文还原。
  - `JobExecutor.run` 重构为两段作用域：外层 bypass 加载 job 并复核 status；内层按任务
    自身租户 `TenantScope(job.getTenantId(), false)` 执行 `execute`（handler 执行、
    recordResult、onJobSuccess），执行期间 `TenantContext` 断言为任务租户、结束后还原。
  - 无前端改动、无 API 变更（单租户默认行为不变；仅修复强隔离/多租户场景的查询与后台链路）。
- **测试**：新增 3 例——`JobServicePageConditionTest`（捕获 page 的 Condition，断言查询
  条件不含硬编码 `tenant_id`）、`JobExecutorTest.handlerShouldRunUnderJobTenantScopeAnd
  RestoreAfterwards`（doAnswer 断言 handler 执行期间租户上下文 = 任务租户、结束后为空）、
  `JobScheduleRecoveryTest.recoveryShouldRunInBypassScopeAndRestoreAfterwards`（断言恢复
  取数在 bypass 作用域内执行、结束后上下文为空）。既有 JobExecutorTest 6 例、
  JobScheduleRecoveryTest 10 例无回归。后端 1175 → 1178 例，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：恢复/执行走平台 bypass 是有意为之（跨租户运维链路），业务写路径仍带任务自身
  租户作用域；`TenantScope` 结束即还原，线程池复用无泄漏。测试中 `mockStatic(SqlWriters)`
  的 `notDeleted` 桩替换为恒真条件，故分页用例只断言「不含 tenant_id」，deleted 过滤由
  真实实现保证。

### 任务扩展表生命周期同步：流转补行、兄弟回收与认领留痕（WorkflowService）

- **背景**：workflow 模块审计发现 `wf_task_ext` 与引擎任务生命周期脱节的三处问题：
  ①扩展行只在发起时建——流转产生的新节点任务没有扩展行，`due_at` / 委派 /
  `original_assignee_user_id` 追踪缺失、池化任务认领无法回写；②会签（ALL）驳回提前
  终止时被引擎回收的兄弟任务扩展行永久残留 PENDING——监控统计（待办任务数按
  `status=PENDING` 计数）虚高且数据失真；③认领只更新 `assignee_user_id` 不回写
  `original_assignee_user_id`，已办列表（按 original 查询）追踪不到认领办理的任务。
- **实现**：
  - `completeTask` 办结后新增 `syncTaskExt`：按引擎活跃任务集补建新节点扩展行
    （PENDING，含 due_at/assignee 快照）；不再活跃的遗留 PENDING 行置 CANCELLED
    （completed_at 记回收时刻）。同步以「引擎活跃集」为唯一事实，重复执行幂等。
  - `claim` 回写 `original_assignee_user_id`（认领者即最初办理人）。
  - 无前端改动、无 API 变更（CANCELLED 行不出现在任何列表视图：待办来自引擎活跃集、
    已办按 COMPLETED 过滤，仅监控待办计数回归真实）。
- **测试**：新增 `WorkflowServiceTaskExtSyncTest` 6 例（新节点补建 PENDING 扩展行、已有
  扩展行不重复建、被回收兄弟置 CANCELLED 且不误伤本次办结任务、活跃兄弟保持 PENDING、
  认领回写 assignee 与 original_assignee、审批记录不受同步影响）。既有
  `WorkflowServiceTerminalStatusTest` / `WorkflowServiceStartGuardTest` 无回归。
  后端 1169 → 1175 例，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：同步在审批同事务内执行（查询引擎活跃集 + 少量 INSERT/UPDATE，开销可忽略）；
  存量悬挂 PENDING 行（修复前产生）不会自动回收，仅在对应实例下次办结动作时随同步清理；
  CANCELLED 是新增扩展表状态值，语义为「引擎回收、未办理」。

### 审批受让人 USER 分支过滤已删除用户（AssigneeResolver）

- **背景**：workflow 模块审计发现受让人解析口径漂移——ROLE / ORG / INITIATOR_MANAGER
  分支经 `activeUserIds()`（`deleted=0`）过滤已注销账号，但 USER 分支（逗号分隔用户ID）
  直接解析表达式入库，不查 `sys_user`：设计里引用的用户事后被删除，发起/流转时仍会把
  已注销账号指派为审批人，任务进入无人办理的死状态（待办不可见、审批停滞）。
- **实现**：
  - `resolveByUserIds` 解析后按 `id IN (...) AND deleted = 0` 查 `sys_user` 过滤，输出保持
    表达式顺序（确定性行为）；全部失效返回空列表，交由发起入口既有的「受让人为空」拦截
    兜底（发起失败提示），而非指派已注销账号。
  - 类注释同步「各分支统一过滤已删除用户」。无前端改动、无 API 变更（合法配置行为不变，
    仅不再把已删用户写入受让人）。
- **测试**：`AssigneeResolverTest` 补 2 例（部分已删过滤且保持表达式顺序、全部已删返回
  空列表交由发起守卫）；测试桩 Fake 增加 `sys_user` 有效性查询路由。后端 1167 → 1169 例，
  前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：会签（ALL）节点部分受让人被过滤后参与会签人数随之减少（删除用户本就不应
  参与审批）；发布期 `validateConfig` 对 USER 仍只做格式校验——引用的用户事后被删除是
  运行时状态，无法在发布时保证，运行时过滤是唯一可靠防线。

### 流程发起双重幂等守卫：同业务单据不再产生并行实例（WorkflowService）

- **背景**：workflow 模块审计发现流程发起无幂等——`start` 无 `@Idempotent`、
  `(business_type, business_id)` 无唯一性约束，双击重复提交或前端重试会为同一业务单据
  启动两个并行审批实例（审批人收到重复待办、统计与留痕错乱）。
- **实现**：
  - 业务层守卫：`start` 发起前检查 `wf_instance_ext` 中同 `(business_type, business_id)`
    是否存在 `RUNNING` 实例，存在则以 409 CONFLICT 拒绝（"该业务单据已存在进行中的审批
    流程，请勿重复发起"）。终态（APPROVED/REJECTED）实例不拦截——驳回/通过后可对同一
    单据重新发起，重审语义不变。
  - 传输层幂等：`start` 标注 `@Idempotent(scope="workflow:process:start", requireKey=false)`
    ——客户端携带 `Idempotency-Key` 时同键重放，无键保持原语义（内部复用兼容，行为零回归）。
  - 前端 `startProcess` 每次发起生成传输幂等键（`crypto.randomUUID`，带降级回退）；
    双击重复提交由后端 409 拦截并弹窗提示。
- **测试**：新增 `WorkflowServiceStartGuardTest` 4 例（同业务单据进行中 409 且不调引擎、
  无进行中实例正常发起、终态实例不阻塞重新发起、start 须携带 @Idempotent 注解）；
  前端 `workflow.test.js` 同步断言发起请求携带 `Idempotency-Key`。后端 1163 → 1167 例，
  前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：无幂等键的并发双击仍存在极窄竞态窗口（两次请求同时通过 count 检查）——带键
  重放与 409 守卫已覆盖现实场景；数据库侧 `(business_type, business_id)` 部分唯一索引
  （仅 RUNNING 行）MySQL 原生不支持，未引入；`wf_instance_ext` 存量重复 RUNNING 数据
  （如已存在）不会自动清理，后续 start 会被 409 拦截直至人工处置。

### 定时任务调度重启恢复：用户任务不再静默停摆（JobScheduleRecovery）

- **背景**：workflow/job 模块审计发现调度器用 RAMJobStore（无 QRTZ_* 表），重启后触发器
  全部丢失；启动时只重新注册 4 个内置周期任务，`sys_job` 中用户自建任务（CRON/SIMPLE/
  ONE_TIME，状态 RUNNING/WAITING）静默停摆——状态不变、UI 无异常迹象、永远不再触发，
  只能靠人工发现。
- **实现**：
  - 新增 `JobScheduleRecovery`（ApplicationRunner，随调度器启动执行）：扫描
    `sys_job` 中 RUNNING / WAITING 任务逐个恢复注册，与 `JobService.start` /
    `JobDagService.triggerReady` 同口径复用 `JobSchedulerPort` 与 `JobNextFire`；
  - CRON/SIMPLE 重新注册并回写 `scheduler_ref` + `next_fire_time`；ONE_TIME 未到期按
    `one_time_at` 重新注册；ONE_TIME 已过期按 `last_status` 区分——非 FAILED 视为停机
    窗口内错过的触发，启动后立即补跑一次（at-least-once），FAILED 则跳过（失败任务不
    自动重试，与 R49 终态语义一致，需人工重新触发）；
  - WAITING：依赖未满足维持 WAITING（事件驱动、无自身触发器）；依赖已满足（停机期间
    上游成功、事件丢失）则按触发类型恢复注册并翻回 RUNNING；
  - 处理器缺失、间隔配置不完整、触发类型非法的任务跳过并 WARN（注册只会周期性失败刷
    日志，跳过后状态可见由人工处理）；单任务恢复异常被捕获隔离，不阻断整体恢复；
    调度器不可用（`app.quartz.enabled=false`）时整体跳过。
  - 无前端改动、无 API 变更。
- **测试**：新增 `JobScheduleRecoveryTest` 9 例（CRON 恢复含 next_fire_time、过期一次性
  补跑、失败过期一次性不自动重试、WAITING 未就绪维持、WAITING 依赖停机期间就绪翻回
  RUNNING、处理器缺失/间隔不完整跳过、调度器不可用整体跳过、缺执行时间跳过、未到期
  一次性保留原触发时间）。后端 1154 → 1163 例，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：恢复注册在启动时执行，任务错过停机窗口的执行次数不可恢复（周期任务按
  cron/间隔自然补位，一次性任务至多补跑一次）；多实例部署时各实例各自注册（RAMJobStore
  单机架构的既有边界）；停机期间 WAITING 任务上游成功的下游依赖事件经恢复逻辑补偿。

### 工作流实例终态判定修复：驳回重审通过不再误标 REJECTED（WorkflowService）

- **背景**：workflow 模块审计发现实例终态误判——`refreshInstanceStatus` 以「存在 REJECT
  审批记录」判定 FINISHED 实例为 REJECTED。但引擎侧驳回（置 `rejected` 变量）只走流程
  分支，驳回重审场景下流程回环到前置节点、同一实例继续审批，最终通过时历史 REJECT 记录
  仍在，实例被永久误标 REJECTED（终态写入后不再刷新）；引擎 `status()` 只能区分
  RUNNING/FINISHED，无法区分通过/驳回结束。
- **实现**：
  - 终态改为由「最近一次 APPROVE/REJECT 审批动作」判定：新增纯函数
    `InstanceTerminalRules.terminalStatus`（最近动作为 REJECT → REJECTED，APPROVE/无记录
    → APPROVED；TRANSFER/DELEGATE 等过程记录天然被过滤）。
  - `WorkflowService` 经 `SqlWriters.fetchTop`（主键降序取 1 条，`action IN
    ('APPROVE','REJECT')`）取最近审批动作回写终态；无审批记录（历史数据）回退 APPROVED，
    与旧口径一致。
  - 无前端改动、无 API 变更（仅修正错误终态值的判定依据）。
- **测试**：新增 `InstanceTerminalRulesTest` 4 例（REJECT/APPROVE/无记录/非审批动作）与
  `WorkflowServiceTerminalStatusTest` 3 例（驳回重审后通过回写 APPROVED、以驳回结束回写
  REJECTED、无记录回退 APPROVED，均校验实例扩展表 UPDATE 的终态绑定值）。
  后端 1147 → 1154 例，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：判定依据是 `wf_approval_record` 主键降序的最新一条审批动作（审批记录不可变、
  顺序写入，主键即时间序）；已误标 REJECTED 的存量实例不会被本修复自动纠正，如需修正
  可按最近审批动作人工回刷；转办/委派记录不参与终态判定。

### 任务执行统计回写原子化与 ONE_TIME 失败终态修复（JobExecutor）

- **背景**：workflow/job 模块审计发现两处缺陷：①`JobExecutor.recordResult` 用「启动快照 +
  读改写绝对值」回写统计（`UPDATE ... WHERE id = ?` 无版本条件）——同任务并发触发时
  `total_runs/success_runs/failure_runs` 计数互相覆盖丢失、`last_status/last_error` 彼此覆盖
  （成功清空失败痕迹）；`sys_job.version` 列存在但从未使用。②`completed = type == ONE_TIME`
  不看执行结果——一次性任务瞬时失败也会被置为 COMPLETED 并清空下次执行时间，任务永久丢失
  且 UI 显示已完成。
- **实现**：
  - 统计回写改为「计数相对自增 + 版本 CAS」：`SET total_runs = (total_runs + 1), ...,
    version = (version + 1) WHERE id = ? AND version = ?`——计数在数据库端相对自增，不受
    快照时点影响；`last_status/last_error/next_fire_time/status` 等终态字段由版本号乐观锁
    串行化；冲突时重读最新行有限次重试（5 次，耗尽告警不抛异常，不掩盖业务执行结果）。
    成功清空 `last_error`、失败写错误信息的口径不变；租户谓词沿用 `SqlWriters.withTenant`。
  - `SystemJob` 加 `@DisallowConcurrentExecution`：同一 JobKey 触发串行化，执行耗时超过
    触发间隔时不再并发实例竞争，从源头减少 CAS 冲突。
  - `completed` 改为 `type == ONE_TIME && success`：仅一次性任务执行成功才置 COMPLETED；
    失败保持原状态（RUNNING），允许重新触发（`next_fire_time` 由 `JobNextFire` 对已过期
    `oneTimeAt` 自然清空，Quartz 一次性触发器已消费、不会自动重跑）。
  - 无前端改动、无 API 变更；统计/日志写入口径与既有表结构不变。
- **测试**：新增 `JobExecutorTest` 5 例（ONE_TIME 失败不置 COMPLETED、成功置 COMPLETED 且
  清空 next_fire_time、周期任务成功回写具体 next_fire_time、计数相对自增不写快照绝对值、
  CAS 冲突重读重试并以最新版本号作为条件）。后端 1142 → 1147 例，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：ONE_TIME 失败的任务现在停留在 RUNNING，需人工重新触发（此前错误地自动终态化）；
  极端并发下 CAS 重试耗尽仅 WARN 记录，当次统计可能缺失但不影响任务日志（sys_job_log 独立
  写入）；Quartz RAMJobStore 不持久化触发器，重启后未触发的一次性任务仍需重新注册（既有
  已知限制，与本次改动无关）。

### 站内消息撤回实时回收（ImMessageRecalledEvent / IM_RECALL 推送）

- **背景**：撤回消息此前只清空落库正文，接收端界面上消息仍显示原文，直到下一次 REST
  拉取才可见撤回态——R47 遗留说明中记录的功能缺口。撤回语义应即时生效。
- **实现**：
  - 新事件 `ImMessageRecalledEvent`（common 事件契约，与 `ImMessageSentEvent` 同构轻量
    摘要）：撤回落库后由 `ImMessageService.recall` 发布，接收方为会话全体 ACTIVE 成员
    （含发送者本人——多端登录场景下其他端也需即时置灰，重复置灰幂等无害）。
  - realtime 新订阅者 `ImMessageRecallPushListener`：经既有 `RealtimePushService` 以
    `IM_RECALL` 类型推给在线成员（payload 仅 conversationId/messageId/senderId），
    推送失败被事件总线错误隔离，不影响撤回落库；网关未启用时静默跳过。
  - 前端 `ImConversationView.vue` 订阅 `onRealtime`：会话打开期间收到 `IM_RECALL`
    即把当前会话对应消息本地置灰（status=RECALLED/content 置空，复用既有撤回态渲染），
    并同步左侧会话预览；组件卸载时取消订阅。REST 主路径不变，推送失败不影响功能。
- **测试**：`ImMessageServiceTest` 补 2 例（撤回发布事件且 memberIds 含发送者本人、
  他人消息不可撤回 403）；新增 `ImMessageRecallPushListenerTest` 3 例（事件推送
  memberIds/类型/payload 精确、网关缺失静默跳过、全员离线 delivered=0 不抛）。
  后端 1137 → 1142 例，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：在线才即时可见，离线成员登录后经既有 REST 拉取看到撤回态（拉取口径本就
  以落库为准）；`IM_RECALL` 是新实时消息类型，旧前端忽略未知类型不影响其他通道。

### 站内消息回复引用与成员有效性一致性补强（ImRules / ImMessageService）

- **背景**：IM 消息域审计发现两处一致性问题：①发送回复消息不校验 `replyToId`——
  可伪造指向其他会话/不存在/已撤回消息的引用，破坏消息域引用一致性；②成员判定
  `fetchMember` 不过滤成员状态，与接收方查询、未读计数、会话列表的 `ACTIVE` 过滤
  口径漂移（`LEFT` 是退出的状态标记，语义上不应参与会话活动）。
- **实现**：
  - `ImRules.validateReplyTarget` 纯函数：被回复消息须存在、属于同一会话且未撤回，
    发送入口校验不通过以 400 返回；`ImRules.isActiveMember` 单点定义成员有效性口径。
  - `ImMessageService` 与 `ImConversationService` 的 `fetchMember` 补 `status=ACTIVE`
    过滤（移除/退群走逻辑删除，本就查不到；此处为状态语义双保险并消除口径漂移）。
  - 无前端改动、无 API 变更（新增校验仅收紧非法输入，合法请求行为不变）。
- **测试**：`ImRulesTest` 补 5 例（回复目标合法/不存在/跨会话/已撤回、成员有效性）；
  新增 `ImMessageServiceTest` 7 例（合法回复发布事件、回复不存在/跨会话/已撤回 400、
  非成员 403、无回复跳过查询、撤回幂等守卫）——持久化经 `SqlWriters` 静态门面，
  以 `mockStatic` 打桩离线覆盖。后端 1125 → 1137 例，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：撤回消息的实时推送回收（接收端即时置灰）需要新增撤回事件并在
  realtime/前端两侧消费，范围较大，留作后续功能轮；本轮仅保证引用与成员判定一致性。

### 出站 Webhook SSRF 防护下沉共享并覆盖通知渠道（OutboundTargetRules）

- **背景**：R45 为告警出站补了 SSRF 防护，但规则类落在 `scaffold-monitor`，审计随即
  发现**同类缺口**：通知 Webhook 渠道（`RestTemplateWebhookClient`，含机器人渠道复用的
  出站口）对消息携带或配置的 URL 同样无目标校验——业务消息可自带 `webhookUrl`，
  暴露面比告警更广。两域需要同一口径的校验规则。
- **实现**：
  - 校验规则下沉 `scaffold-common`：新包 `common.net` 下 `OutboundTargetRules`
    （原 `AlertWebhookTargetRules` 平移泛化），告警出站与通知 Webhook 共用；
    monitor 侧旧类删除、引用与测试迁移。
  - 通知侧接入：`RestTemplateWebhookClient.post` 出站前校验，被拒目标抛
    `IllegalStateException`（与报文序列化失败同路径，走既有发送失败语义），不发请求；
    `WebhookProperties` 新增 `allow-private-network`（默认 false，fail-closed），
    `application.yml` 登记注释。
  - 校验在每次出站前实时执行（消息 url 业务侧可控，不能只在配置时校验）。
- **测试**：规则测试 9 例迁移至 common（`OutboundTargetRulesTest`，口径不变）；
  新增 `RestTemplateWebhookClientTest` 6 例（回环/元数据地址拦截且零 HTTP 调用、
  离线 fail-closed、放行开关放行、公网文档段通过、拒绝信息带原因）。
  后端 1110 → 1125 例，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：机器人渠道（企业微信/钉钉）经 `WebhookClient` 同一端口出站，自动获得同口径
  防护；内网机器人网关部署需显式开启各自域的 `allow-private-network`。

### 告警出站 Webhook SSRF 防护（AlertWebhookTargetRules fail-closed）

- **背景**：告警规则的 `channelConfig` 是管理员填写的任意 URL，规则触发后服务端会向其
  发起 POST——若不校验，被攻陷的管理员会话（或配置录入失误）可把出站地址指向
  `127.0.0.1` / `169.254.169.254`（云元数据）/ `10.x` 等内网目标，让服务端充当 SSRF
  跳板探测内网。出站链路此前无任何目标校验。
- **实现**：
  - 新增纯函数规则类 `AlertWebhookTargetRules`：scheme 白名单（http/https）→ 主机解析 →
    解析出的每个地址均非内网/保留段（回环、链路本地、站点本地、IPv4 私有三段、
    IPv6 ULA fc00::/7、任意地址、组播）；解析失败按不可判定拒绝（fail-closed，
    与防重放缓存饱和同姿态）。DNS 解析经 `HostResolver` 注入，单测完全离线。
  - 双道门禁：规则保存时（`AlertRuleService.create/update`，WEBHOOK 渠道非空地址校验，
    不通过 400 不落库）+ 每次出站前（`AlertDispatchService`，被拒目标记 warn 不发请求）。
  - 逃生口：`monitoring.alert.webhook.allow-private-network`（默认 false）——确有内网
    接收端（如内网机器人网关）的部署显式开启，网络边界责任自负。
- **测试**：新增 `AlertWebhookTargetRulesTest` 9 例（内网段/IPv6 ULA/解析到内网/解析
  失败/非 http scheme/畸形 URL/放行开关/判定函数）与 `AlertDispatchServiceTest` 6 例
  （回环/元数据地址出站前拦截、离线 fail-closed、放行放行、INBOX 与空配置跳过）；
  `AlertRuleServiceTest` 补 2 例（回环目标创建 400 不落库、公网文档段 IP 通过）。
  后端 1093 → 1110 例，前端 165 例不变。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿（含 locale 检测器
  复查——`toLowerCase` 已锁定 `Locale.ROOT`）、`git diff --check` 干净。
- **注意**：校验在每次出站前实时执行（开关配置可即时生效）；字面 IP 目标不做 DNS；
  主机名目标以解析结果为准（防 DNS rebinding 依赖出站时实时解析语义）。

### 告警规则试运行（dry-run 预览：单条规则即时采样判定）

- **背景**：告警规则保存后无法在不产生真实副作用（入收件箱 / 出站 Webhook）的前提下
  验证配置是否按预期工作——「立即评估」是真实评估（会计入连续次数、可触发告警），
  运维调阈值只能靠观察下一轮周期结果，试错成本高。
- **实现**：
  - `AlertRuleService.previewEvaluate` 单条规则 dry-run：即时采样指标、按配置判定超阈，
    返回 `AlertRulePreviewView`（采样值 / breached / 连续进度 / firing 状态 / wouldFireNow /
    note）——不修改触发状态、不入箱、不出站通知；`wouldFireNow` 预测口径为
    「若此刻是真实评估周期且仍超阈是否会触发」（连续门槛 + 持续时长 + 非 firing）。
  - 新端点 `GET /api/monitoring/alert-rules/{id}/preview`（只读权限 `system:monitor:read`，
    与监控数据同权；写操作不需要——dry-run 无副作用）。
  - 前端告警规则 Tab 行内新增「试运行」按钮，弹窗展示判定结果与说明。
- **测试**：`AlertRuleServiceTest` 新增 7 例（dry-run 不改状态不发通知、累计状态反映、
  firing 中不重复触发、持续时长未达成说明、指标不可用、配置非法、规则不存在 400）。
  前端 `alertRule.test.js` 补试运行端点同形断言。后端 1086 → 1093 例，前端 164 → 165 例。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：`wouldFireNow` 是预测值（以本次采样为基础 +1 次超阈推演），真实触发仍以
  周期评估为准；持续时长口径与评估引擎一致——无状态时从本次起算（本次时长为 0），
  有状态沿用首超时间。

### 告警规则评估状态机一致性（禁用/配置变更重置 BreachState）

- **背景**：告警规则引擎按进程内 `BreachState`（firing / consecutive / firstBreachAt）
  做边沿触发去重，但状态生命周期不完整：仅删除规则时清理——禁用规则的条目永久残留
  （禁用期间不参与评估，状态已过期）；更新阈值/指标/比较符/持续时长/连续次数后沿用
  旧口径累计的连续计数与首超时间，可能误触发或漏报。
- **实现**：
  - `setEnabled(id, false)` 禁用即失忆：即时移除触发状态条目，重新启用后按全新窗口
    计数；同时消除禁用规则的状态条目在映射中长期残留。
  - `update` 变更任一评估语义字段（metricKey / comparator / threshold / forDurationSec /
    consecutiveCount）时重置触发状态；仅改非评估字段（如备注）保留连续计数不中断。
  - 新增 `trackedStateCount()` 可观测口径（正常应 ≤ 已启用规则数）。
- **测试**：新增 `AlertRuleServiceTest` 6 例（删除清理、禁用即失忆、配置变更重置、
  非评估字段保留、边沿触发语义、禁用集合不评估）。后端测试 1080 → 1086 例。
- **验证**：前端 164 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：BreachState 仍为进程内存态（重启丢失，仅用于边沿触发去重，不影响规则
  持久化）；本轮为监控域长生命周期结构一致性治理，无需数据迁移与前端改动。

### 版本表 LRU 逐出可观测（versionEvictedCount 透出监控面）

- **背景**：R37 版本去重表 LRU 有界化后逐出是静默发生的——被逐出 key 回到「首次见到
  一律处理」状态，旧版本可能被重复处理；运维无法感知去重能力是否因 key 基数逼近容量
  上限（50_000）而退化，也就无法判断该不该扩容。逐出率是这个容量唯一的运行期证据。
- **实现**：
  - `OrderedKafkaConsumer` 新增 `versionEvictedCount`（LongAdder），在 LRU
    `removeEldestEntry` 回调中累计，暴露 `versionTableEvictedCount()`；累计口径为
    「每次插入溢出逐出一条」，逐出增速 = 请求速率超出容量的部分。
  - `KafkaConsumerStatusView` 新增 `versionEvictedCount` 字段，`KafkaMonitorService`
    透出（容器未启用降级态为 0）；前端 Kafka 监控页新增「版本表逐出（LRU 累计）」
    指标卡与说明（持续高增速 → 评估扩容）。
- **测试**：`OrderedKafkaConsumerVersionTableTest` 满仓用例补断言——洪灌 50_025 个 key
  后累计逐出数恰为 25（每次插入溢出逐出一条，口径精确）。既有 31 例无回归。
  后端测试 1080 例、前端 164 例数量不变。
- **验证**：前端 164 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：逐出计数是进程内存态累计值（重启归零），与版本表同生命周期；判断扩容时
  应看「逐出增速」而非绝对值——偶发逐出无害（冷 key 本就少有旧版本重投），持续高增速
  才说明热点与冷 key 之间开始互相挤出。

### 内存限流器桶表内存有界化（InMemoryRateLimiter）

- **背景**：内存有界性审计在安全域收尾——`InMemoryRateLimiter.buckets`（key → 固定窗口
  桶）仍无界：key 为客户端 IP 时，流失 IP 的桶不再有窗口 rollover 触碰，永久滞留至
  长运行实例无界增长（同域的防重放 Nonce、验证码、令牌版本缓存、OAuth2 授权码留痕
  此前已治理；网关侧 `GatewayRateLimiter` 已有界，本类是其 security 对应实现）。
- **实现**：
  - 桶按「key → (窗口起点, 窗口长度, 计数)」记账（窗口长度入桶——同一限流实例承载
    多种窗口规则，逐桶记录才能判定各自过期）；超过 `MAX_BUCKETS=10_000` 时惰性清理
    <b>窗口已完全流逝</b>的桶：其下次请求本就会自然重置（等价 rollover），移除不影响
    限流正确性，有效期内桶绝不挤出（与 ReplayNonceService / GatewayRateLimiter 同口径）。
  - 新增 `size()`（观测）与包级 `purgeExpired(now)`（测试/监控直调）；窗口换算继续统一
    走 `RateLimitWindowRules`（多窗口规则互不挤占语义不变）。
  - 内存上界：单窗口内活跃 key 数（自然有界）+ 有效期内桶自然过期后的惰性回收。
- **测试**：新增 `InMemoryRateLimiterBoundedTest` 4 例（有效期桶不被清理、过期桶清理
  归零、满仓后新请求触发惰性清理仅剩活跃桶、多窗口规则与 rollover 语义不受影响）。
  既有 `RateLimiterTest` 5 例（窗口计数/重置/拒绝/并发）无回归。后端测试 1076 → 1080 例。
- **验证**：前端 164 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：清理触发条件为「达到上限」（`>=`）——恰满时下一次入库前先清理过期桶，
  避免越界；若单窗口内活跃 key 超过上限（如超大攻击面），桶数暂超上限但随窗口流逝
  被回收，限流语义不受影响；Redis 限流器（分布式口径）不受本轮影响。

### OAuth2 授权码消费留痕内存有界化

- **背景**：内存有界性审计在安全域补漏——`OAuth2AuthorizationCodeService` 两个无界结构：
  `usedJtis`（每消费一个授权码永久留痕一个 UUID，随时间无界增长）与 `consumeLocks`
  （每个见过的 jti 一个锁对象且永不移除，连非法/过期请求也会占位）。长运行实例随
  OAuth2 登录量线性泄漏；相邻的防重放 Nonce、验证码、令牌版本缓存均已按「惰性清理
  过期项」有界化，本类是安全域最后一个漏网结构。
- **实现**：
  - 一次性留痕 `usedJtis` 由 `Set<String>` 改为 `ConcurrentHashMap<String, Long>`
    （jti → 授权码过期时间毫秒）：超过 `MAX_TRACKED_JTIS=10_000` 时惰性清理<b>已过期</b>
    条目——过期码在解码阶段即被拒绝（不可能再次兑换），淘汰不影响一次性语义，绝不
    挤出有效留痕（与 ReplayNonceService 同口径）；条目至多存活 60s TTL，稳态占用为
    消费速率 × TTL。
  - 兑换串行化由 per-jti 锁 Map 改为固定 64 条带锁（同一 jti 哈希恒定映射同一锁对象），
    临界区「检查 → 校验 → 标记」语义不变，锁集合内存恒定；授权码兑换为低频端点，
    条带争用可忽略。
  - 新增包级 `purgeExpiredJtis(now)` / `trackedJtiCount()` 供监控与测试直调。
- **测试**：新增 `OAuth2AuthorizationCodeServiceBoundedTest` 4 例（有效期留痕不被清理、
  过期留痕可清理归零、超上限触发惰性清理但有效留痕不被挤出且一次性语义不受容量压力
  影响、条带锁下单条重放与 8 线程并发双花防护不变）。既有
  `OAuth2AuthorizationCodeServiceTest` 3 例（顺序重放、4 线程并发、非法请求不消耗）
  无回归。后端测试 1072 → 1076 例。
- **验证**：前端 164 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：留痕仍为进程内存态（重启即失效），符合授权码「极短生命周期」语义；生产
  多实例如需跨实例防双花，可替换为共享缓存（代码注释已注明，非本轮范围）。

### 死信监控补偿面与消费容器解耦（容器关闭时存储直连）

- **背景**：R36 死信落库后遗留一个缺口——REST 查看/补偿仍绑死在消费容器 Bean 上：
  `kafka.ordered-consumer.enabled=false`（运维排障时主动停用）或容器装配失败期间，
  `sys_kafka_poison` 中的历史死信依然无法查看/补偿，「重启不丢」的运维价值打折。
- **实现**：
  - 死信存储 `PoisonMessageStore` 独立成 Bean（不受消费门禁控制，按 DSLContext 可用性
    择优落库/内存），消费容器经端口注入同一实例（与监控面共享）。
  - `KafkaMonitorService` 容器缺失时回退存储直连：死信列表展示历史存量、status 的
    待补偿数（poisonPending）照实上报、单条/批量重试与丢弃经存储移除（容器不在场时
    位点计数与版本表本就为空，移除留痕即完成补偿）；容器在场时优先走容器（连带清
    内存计数），行为与此前一致。
  - 运行态指标（handled/stale/提交失败/版本表）依赖容器内存态，缺失时归零
    （`enabled=false` 标识降级态）——语义不变。
  - 前端 `KafkaTab.vue` 降级态提示文案与 `kafkaMonitor.js` 注释同步更新。
- **测试**：新增 `KafkaMonitorServiceStoreFallbackTest` 6 例（列表/状态回退存储、
  单条补偿经存储移除、批量经存储逐条移除、双重缺失空快照、容器在场优先走容器快照
  且不旁路存储）；`KafkaMonitorServiceBatchTest` 构造适配并保留原 6 例口径。
  后端测试 1066 → 1072 例。
- **验证**：前端 164 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：纯内存死信存储（无数据源环境）重启即清零，容器关闭期间回退路径看到的
  是该实例存续期内的条目——落库存储才具备跨启停补偿能力；容器重启后其内存位点计数
  为空，历史死信补偿走存储直连即可，无需等待容器就绪。

### Kafka 死信批量补偿与批量丢弃

- **背景**：R36 死信落库后补全面仍为单条操作——死信存储封顶 500 条，存量库升级或业务
  修复后的批量清场场景下，运维需逐条点按「重试/丢弃」，操作成本与误操作风险都不成比例。
- **实现**：
  - 后端新增显式勾选批量端点 `POST /api/kafka/consumer/poison/batch-retry` 与
    `/batch-discard`（权限 `system:kafka:manage`）：`KafkaMonitorService` 逐条复用既有
    单条补偿语义（重试清位点计数与版本表占位、丢弃仅移除留痕），消费容器实现零改动。
  - 批量口径：ID 列表去重保序（同一 ID 重复勾选只补偿一次）；不存在的 ID 静默跳过
    （批量幂等，不做「部分失败即整批回滚」）；单次上限 `MAX_BATCH_IDS=200`（约束请求体
    规模与补偿循环工作量，更大批量由前端分次提交）；空/空白 ID 400 拒绝且不触碰消费者；
    未启用消费容器时 requested 照实、succeeded=0（与单条降级口径一致）。
  - 返回 `KafkaPoisonBatchResultView(requested, succeeded)` 供前端反馈「成功 X / 请求 Y」。
  - 前端 `KafkaTab.vue`：死信表格新增勾选列与「批量重试/批量丢弃」按钮（勾选为空禁用），
    二次确认后批量提交，结果按成功/请求数反馈；`kafkaMonitor.js` 补契约函数。
  - 特意不做「一键全部补偿/丢弃」：批量丢弃误操作面大，必须由用户显式勾选明确意图。
- **测试**：后端新增 `KafkaMonitorServiceBatchTest` 6 例（去重计数、逐条丢弃、空白 ID
  400 且不触碰消费者、空/null 列表 400、超上限 400 含提示、容器未启用降级口径）；
  前端新增 `kafkaMonitor.test.js` 3 例（GET 契约、单条补偿路径编码、批量 body 契约）。
  后端测试 1060 → 1066 例、前端 161 → 164 例。
- **验证**：Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、`git diff --check` 干净。
- **注意**：批量重试仅清除本地失败计数与版本表占位，实际重新处理仍依赖上游（Kafka）
  重投——批量重试后死信条目即时移除，若上游不再重发则该消息不再留痕（与单条重试语义
  一致）；跨页勾选不保留（切页/查询后勾选清空）。

### 有序消费版本去重表补齐 LRU 有界性

- **背景**：内存有界性审计复查发现 R35 漏项——`OrderedKafkaConsumer` 的版本去重表
  `processedVersions`（key -> 已处理最大业务版本）仍为无界 `ConcurrentHashMap`：
  按业务 key 记账且只增不减，高基数 key 场景（如按数据 ID 分片的海量写）长运行实例
  随 key 基数持续增长，可撑爆堆内存（R35 已封顶死信存储与位点计数表，本表是最后一个
  无界结构）。
- **实现**：版本表改用访问序 `LinkedHashMap` + `Collections.synchronizedMap` 封装，
  容量封顶 `MAX_VERSION_TABLE_ENTRIES=50_000`，插入溢出时按 LRU 逐出最久未访问 key；
  读操作（dispatch 的版本比对）刷新访问序，热点 key（频繁更新）天然留存，逐出只命中
  冷 key。逐出语义与既有「重启清零」恢复模型一致：被逐出 key 回到「首次见到一律处理」
  状态，此后旧版本可能被再处理一次（at-least-once + 业务幂等兜底）；冷 key 恰是旧版本
  乱序重投概率最低的 key。单方法级同步足够——消费主循环单线程写，REST 监控只读 size。
- **测试**：新增 `OrderedKafkaConsumerVersionTableTest` 共 4 例：满仓封顶（洪灌
  50_025 个 key 后表大小恰为 50_000、处理计数不受影响）、逐出 key 回落「首次见到一律
  处理」（旧版本被再处理且不计丢弃）、留存 key 去重语义不变（访问序最新者不被逐出）、
  热点 key 经访问刷新在二次冷洪灌后留存（LRU 生效）。后端测试 1056 → 1060 例。
- **验证**：前端 161 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：逐出是「渐进式重启」——被逐出 key 的旧版本可能被重复处理，依赖业务处理器
  幂等（与重启清零场景同一兜底假设，无新增正确性要求）；容量上限对内存的约束约为
  数 MB 量级（50_000 条 key->Long）；`retryPoison` 清版本表占位、
  `processedVersionTableSize()` 监控指标行为不变。

### 有序消费毒消息死信存储持久化（sys_kafka_poison）

- **背景**：R35 收官时注明的演进方向——死信存储（poisonStore）为进程内存态，容器重启
  后毒消息留痕清零，运维无法在重启后继续查看/补偿历史死信；高频毒消息场景下「重启即
  失忆」也使容量封顶（MAX_POISON_ENTRIES=500）的补偿压力全部落在单次运行周期内。
- **实现**：
  - 抽取存储端口 `PoisonMessageStore`（save/remove/findAll/size）：消费容器只依赖端口，
    不感知介质；`remove` 返回被移除毒消息的位点/key 元数据，补偿据此清除位点失败计数
    与版本表占位。
  - 进程内实现 `InMemoryPoisonMessageStore`（原 ConcurrentHashMap 逻辑逐行为提取，保持
    「重启清零」历史语义）；落库实现 `DslPoisonMessageStore` 写 `sys_kafka_poison` 表
    （poison_id 承载毒消息 UUID，非雪花主键；last_error 截断 1000 字符防列宽溢出丢死信）。
  - 存储故障降级约定：全部读写异常被捕获降级（save 返回 false 由消费侧计数+ERROR 日志
    兜底、查询返回空快照、计数按 0），绝不向消费主循环上抛，避免存储故障放大为消息积压。
  - 装配择优：`KafkaOrderedConsumerConfig` 具备 DSLContext 时注入落库实现，无数据源环境
    回退内存实现；兼容 4 参构造保留（既有调用方与测试不受影响）。容量封顶判断改经端口
    size()，两种实现语义一致。
  - DDL：新表 `sys_kafka_poison`（平台级运维留痕，无 tenant_id/deleted/version 列——
    消费容器运行于无 TenantContext 后台线程，补偿即物理删行）+ poison_id 唯一索引
    `uk_kafka_poison_poison_id`（补偿幂等兜底）+ `idx_kafka_poison_detected`；
    存量库升级脚本 `upgrade_kafka_poison_table.sql`（存在性守卫可重复执行）；
    `SqlTables.SYS_KAFKA_POISON` 登记并纳入 SqlTables↔DDL 一致性守卫。
- **测试**：新增 16 例——`DslPoisonMessageStoreTest` 7 例（SqlWriters 交互契约、降级
  返回 false/空快照/0、九字段映射与列宽守卫）；`OrderedKafkaConsumerStoreTest` 5 例
  （端口委派、入存失败仅计数不中断消费、满仓经端口 size 封顶、补偿按 remove 元数据清
  位点计数、丢弃委派）；`KafkaPoisonTableDdlTest` 4 例（DDL 表/索引声明、无租户/软删列、
  TableRef 列集逐列一致、升级脚本守卫与列集镜像）。既有 `OrderedKafkaConsumerBoundTest`
  4 例经兼容构造继续通过。后端测试 1040 → 1056 例。
- **验证**：前端 161 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：存量库升级须执行 `upgrade_kafka_poison_table.sql`（新库由 ddl.sql 直接建表，
  无须执行）；落库后死信条目不再随重启清零，容量封顶 500 条对表空间同样生效（超出仅
  计数+ERROR 日志），补偿仍需人工经 `/api/kafka/consumer/poison` 处理；save 失败的毒
  消息只留日志（ERROR 级含完整定位信息），须依赖日志监控发现。

### 有序消费死信存储与位点计数表补齐内存有界性

- **背景**：内存有界性审计收官（复制总线 R31 已修）发现 `OrderedKafkaConsumer` 两个
  无界结构：`poisonStore`（毒消息死信存储）随毒消息数量无上限增长（每条含 200 字符
  载荷预览），高频毒消息场景可撑爆堆内存；`deliveryAttempts`（位点失败计数表）按
  topic-partition-offset 计数，位点失败不足毒阈值后未再重投（如分区 rebalance 到其他
  实例）时条目永久滞留，长运行实例缓慢泄漏。
- **实现**：
  - 死信存储封顶 `MAX_POISON_ENTRIES=500`：满后新毒消息仅计数（`poisonCount` 不受影响）
    并打 ERROR 日志提示尽快补偿，不再入存；已入存条目经 `/api/kafka/consumer/poison`
    补偿/丢弃的既有行为不变。
  - 位点计数表封顶 `MAX_TRACKED_SITES=10_000`：超出时惰性清理「未达毒阈值」的陈旧计数
    （该位点最多再得 3 次机会，仍有限）；已达毒阈值的位点保留（移除会导致毒消息被重复
    处理）。
  - 新增观测指标 `trackedSiteCount()`；`dispatch` 调整为包级可见供无 broker 单测直接
    驱动（避开主循环 200ms 失败退避）。
- **测试**：新增 `OrderedKafkaConsumerBoundTest` 共 4 例：死信存储封顶（501 条毒消息
  判定 / 500 条入存、计数不受影响）、补偿清除位点计数与丢弃语义、计数表惰性清理
  （洪灌 10_000 个中继位点后仅保留已毒位点）、成功路径清空计数且不计毒。
  后端测试 1036 → 1040 例。
- **验证**：前端 161 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：死信存储满后的毒消息只留在日志中（ERROR 级含完整定位信息），须依赖日志
  监控发现并补偿——容量是防雪崩的兜底而非补偿通道的替代；位点计数清理只会放宽毒消息
  判定最多 3 次尝试，无正确性影响；`poisonStore` 仍为进程内存态（重启清零），持久化
  死信队列是后续可选演进。

### 栏目状态补齐白名单校验

- **背景**：全仓状态机审计收官（用户/看板模板/菜单此前已治理）发现最后一个缺口：
  `CmsCategoryService.create/update` 把请求的 `status` 原样落库，无白名单校验——任意
  字符串（含文章发布态 DRAFT/PUBLISHED 等语义错位值）可写入栏目启用态字段，成为永久
  数据噪声，前端启用态渲染与筛选结果不可预期。合法值域应为 ACTIVE/DISABLED。
- **实现**：`CmsCategoryRules`（既有纯函数规则类）新增 `normalizeStatus`（null/空白 →
  ACTIVE 缺省语义与历史行为一致；否则 trim + 大写）与 `validStatus`（ACTIVE/DISABLED
  白名单）；服务 `create/update` 统一经 `normalizedStatus` 规范化 + 校验，非法值 400
  拒绝且不触发查重/写入。大小写与空白变体规范化为规范大写名（与 `RecordStatus` 口径
  一致），垃圾字符串不再落库。
- **测试**：`CmsCategoryRulesTest` 新增 2 例（缺省 ACTIVE、大小写/空白规范化、白名单
  判定含「文章发布态不适用栏目」反例）；新增 `CmsCategoryServiceStatusValidationTest`
  共 5 例（create/update 非法状态 400 且不触发写入、缺省状态回落 ACTIVE 落库断言、
  小写/空白变体规范化为规范大写、update 显式 DISABLED 保持）。后端测试 1029 → 1036 例。
- **验证**：前端 161 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：行为变化仅限「非法字符串落库」这一非法路径——此前已存在的合法数据与请求
  （null 缺省、ACTIVE/DISABLED 及其大小写变体）语义不变；HTTP 端点、请求字段与权限码
  不变。至此全仓记录型实体的状态字段均已收口白名单（RecordStatus / CmsStatusRules /
  CmsCategoryRules / 看板模板白名单）。

### 菜单编码补齐数据库唯一约束

- **背景**：审计发现 `sys_menu.menu_code` 无唯一约束（V1.1.0 编码唯一约束系列遗漏本表）——
  menu_code 是种子数据、功能门控与前端路由按编码定位菜单的绑定键，`MenuService.create`
  与 `update`（改码）均无查重，并发创建/改码可产生重复编码，按编码取菜单命中哪条取决于
  返回顺序，路由与功能门控可能错乱。
- **实现**：
  - DDL：`sys_menu` 补生成列 `menu_code_active`（deleted=0 时取 menu_code，否则 NULL）
    与唯一索引 `uk_menu_code_active(menu_code_active)`——**全局单列口径**：`sys_menu` 为
    平台表（租户豁免隔离，全站共享一套菜单），与 `sys_role`/`sys_dict_type` 口径一致；
    去重保留最新 id（`sys_menu` 无 version 列）。
  - 升级脚本：新增 `upgrade_menu_code_unique_index.sql`（加列 → 去重 → 建索引，全程
    存在性守卫可重复执行），并提示被去重菜单的 `sys_role_menu` 角色绑定须先归并
    （绑定按菜单 id，无法自动归并）。登记进 `UpgradeScriptGuardDdlTest` 与
    db/init/README.md。
  - 服务：`create` 预校验编码全局重复（`countGlobal` 显式全局口径，与唯一索引一致，避免
    强隔离收窄导致口径漂移）；`update` 改码时预校验（排除自身，编码未改动跳过查重）；
    并发时间窗内唯一键冲突经 `DataIntegrityViolationException` 捕获统一转换为 409
    「菜单编码已存在」（与 RoleService/DashboardTemplateService 同一口径）。
- **测试**：新增 `MenuCodeUniqueIndexDdlTest`（3 例：生成列/全局单列口径与反例断言、
  升级脚本顺序与保留最新 id 口径、角色绑定归并提示）与 `MenuServiceCodeConflictTest`
  （7 例：创建/改码预校验 409 且不走写入、并发冲突转 409、正常路径不受影响、
  编码未改动跳过查重、409 错误码断言）。后端测试 1019 → 1029 例。
- **验证**：前端 161 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：存量库须在停写窗口备份后执行升级脚本；`sys_role_menu` 按菜单 id 绑定，
  被去重菜单的绑定须先归并到保留菜单再执行；`menu_code_active` 为生成列，业务逻辑
  无需感知；HTTP 端点、请求字段与权限码不变；菜单树/缓存驱逐行为不变。

### 看板模板编码补齐数据库唯一约束与状态白名单

- **背景**：审计发现 `sys_dashboard_template` 两个缺口：
  1. `template_code` 无唯一约束（V1.1.0 编码唯一约束系列遗漏本表）——同租户可并发创建
     重复编码模板，前端按编码取布局模板命中哪条取决于返回顺序，渲染错乱；
  2. `create`/`update` 的 `status` 入参无白名单校验——客户端可写入任意状态字符串绕过
     DRAFT/PUBLISHED/OFFLINE 状态机；`update` 允许改码且无查重，与唯一键改造后冲突面扩大。
- **实现**：
  - DDL：`sys_dashboard_template` 补生成列 `template_code_active`（deleted=0 时取
    template_code，否则 NULL）与唯一索引 `uk_dashboard_template_code_active(tenant_id,
    template_code_active)`（模板为租户资源，编码租户内唯一）；被唯一索引左前缀覆盖的
    普通索引 `idx_dashboard_template_tenant_code` 从新库 DDL 移除。存量库新增
    `upgrade_dashboard_template_code_unique_index.sql`（加列 → 去重[PARTITION BY
    tenant_id, template_code_active，保留高版本/最新 id] → 建索引 → 守卫式移除旧普通索引，
    全程存在性守卫可重复执行），并登记进 `UpgradeScriptGuardDdlTest` 与 db/init/README.md。
  - 服务：`create`/`update` 增加状态白名单校验（精确匹配，拒绝空白/大小写变体，错误消息
    列出允许值）；create 预校验编码租户内重复、update 改码预校验（排除自身），并发时间窗
    内的唯一键冲突经 `DataIntegrityViolationException` 捕获统一转换为 409「看板模板编码
    已存在」（与 RoleService 同一口径）。
- **测试**：新增 `DashboardTemplateCodeUniqueIndexDdlTest`（3 例：生成列/租户维度唯一索引、
  旧索引移除、升级脚本顺序与分区口径）与 `DashboardTemplateConflictStatusTest`（10 例：
  创建/改码预校验 409、并发唯一键冲突转 409、非法状态拒绝且不触发查重、白名单内状态
  显式指定放行、编码未改动跳过查重、409 错误码断言）；顺带修复 `JwtProviderTest` 一处
  不稳定断言（`new LinkedHashSet<>(Set.of(...))` 的迭代序取决于 Set.of 哈希序，跨 JVM
  不保证「保持传入顺序」，改为显式 add 顺序构造）。后端测试 1006 → 1019 例。
- **验证**：前端 161 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿、
  `git diff --check` 干净。
- **注意**：存量库须在停写窗口备份后执行升级脚本；被去重模板若有外发引用（菜单/看板
  配置指向其编码）须先归并到保留模板再执行；`template_code_active` 为生成列，业务逻辑
  无需感知；HTTP 端点、请求字段与权限码不变；`publish`/`unpublish` 行为不变。

### 复制总线去重表补齐 FIFO 有界淘汰与原子登记

- **背景**：`ReplicationBus`（R4 多区域复制，E7）的去重表为 `ConcurrentHashMap`，
  满载时「随机清空一半」——`ConcurrentHashMap` 无顺序，可能淘汰刚登记的新事件而保留
  最旧事件，幂等窗口长度不确定；且 `putIfAbsent` 登记与淘汰分离执行，语义上无原子
  保证。跨单元重放依赖该表幂等，淘汰策略不确定即可能造成重复投递或窗口不可预期。
- **实现**：去重表改为 `LinkedHashMap` + `synchronized(seen)`：登记、重复判定与
  FIFO 淘汰（满时移除最早登记条目）在同一锁内原子完成，近期事件始终保留完整幂等
  窗口；`stats()`/`reset()` 同步读取保证一致快照。容量上限 `MAX_SEEN`（10_000）与
  对外 API（replicate/configure/register/stats/reset）不变，投递仍在锁外执行。
- **测试**：`ReplicationBusTest` 新增 2 例（FIFO 淘汰顺序与并发登记原子性）：
  - FIFO 淘汰：填满 MAX_SEEN+1 条后最旧事件被淘汰（重放按新事件处理、不重复计数、
    重新登记挤出下一最旧条目），最新事件与窗口内事件重放仍去重。
  - 并发原子性：16 线程 × 50 次并发 replicate 同一 eventId，交付恰好 1 次、
    duplicates = 799、replicated = 1。
  后端测试 1004 → 1006 例。
- **验证**：前端 161 例、Lint（0 errors）、Vite 生产构建、门禁 `--strict` 全绿。
- **注意**：单条 `replicate` 现持锁做登记与淘汰（微秒级内存操作，复制链路低频），
  吞吐敏感场景可后续改为分片锁；「满载重放最旧事件按新事件处理」是有界去重的固有
  语义，依赖长窗口幂等的外部目标应在自身持久化 eventId（Kafka 适配器已如此）。

### 审批受让人解析回归（AssigneeResolver）

- **背景**：工作流域最后一个无直接回归的核心组件 `AssigneeResolver`（审批节点受让人
  解析：USER/ROLE/ORG/INITIATOR/INITIATOR_MANAGER 五分支 + 发布期配置校验），此前
  仅经服务层间接覆盖。至此测试缺口消减系列收尾：全部核心纯逻辑/适配器组件均有直接回归。
- **实现**：新增 `AssigneeResolverTest` 共 23 例。桩策略：Mockito 打桩自研 DSL 末端
  `DynamicMapper`，按渲染后的 SQL 目标表路由返回罐头数据（`sys_role` 角色存在性、
  `sys_user_role`/`sys_user_org` 多对多成员、`sys_user_org.is_primary` 主部门、
  `sys_org` 存在性），真实 DSL 渲染/绑定/Record 转换链路全程参与，仅替换 MyBatis
  执行末端。覆盖点：
  - resolve：USER 逗号分隔解析（去空白、跳过空片段）；assigneeType 缺省按 USER；
    USER 空表达式返回空列表；INITIATOR 返回发起人（大小写不敏感）；ROLE 按角色码
    → 角色ID → 成员用户；ROLE 空表达式/未知角色码 fail-fast；ORG 按部门ID解析
    成员、非数字表达式抛 NumberFormatException（resolve 路径不吞，发布期由
    validateConfig 拦截为业务异常）；INITIATOR_MANAGER 经主部门 + MANAGER 角色
    组合解析，主部门未知抛 NOT_FOUND、未配置主管角色抛 VALIDATION_ERROR。
  - validateConfig：ROLE 空表达式/角色不存在拒绝、合法通过；ORG 空表达式/非数字
    /不存在拒绝、存在通过；USER 空表达式/含非数字片段拒绝、数字列表（含空白片段）
    通过；INITIATOR/INITIATOR_MANAGER 运行时推导类型零查库通过。
- **测试**：后端 `mvn -o test` 1004 例全过（981 + 23），BUILD SUCCESS；前端 lint
  0 errors / 161 例 / build 通过；门禁 `--strict` 全绿；`git diff --check` 干净。
- **注意**：org+role 组合查询（`userIdsByRoleInOrg`）外层表是 `sys_user_role`
  （内嵌 `sys_user_org` 子查询），SQL 路由判桩必须先判 `sys_user_role` 再判
  `sys_user_org`，否则子查询干扰路由；`Record` 结果按裸列名（如 `user_id`/`id`）
  匹配罐头行，罐头 Map 键须与投影列名一致；resolve 对 ORG 非数字表达式抛原生
  NumberFormatException 属既有行为，发布期防御由 validateConfig 承担，测试按
  实际行为断言。

### 编解码原语与 JWT 密钥轮换回归（Varint/JwtKeyRotationService/JwtProvider）

- **背景**：实时通道自建二进制帧依赖 `Varint`（LEB128 无符号变长编码 + ZigZag 映射 +
  `Reader` 游标）承担协议序列化，但无直接回归；安全域 `JwtKeyRotationService`（密钥
  轮换 kid 路由）与 `JwtProvider`（Access Token 签发/解析）同样只有间接覆盖。本轮
  继续测试缺口消减，为三者的协议防御与轮换兼容语义补离线单测。
- **实现**：新增 3 个测试类共 27 例，均不依赖 Spring 上下文：
  - `VarintTest`（15 例）：ZigZag 32/64 边界值往返（含 Long.MIN/MAX，负值位模式
    语义）；varintSize 与实际写入长度一致性（0/127/128/Long.MAX/-1 → 1~10 字节）；
    写读往返（无符号与 zigzag64）；写入偏移顺序编码；缓冲区不足 IllegalArgumentException；
    Reader 窗口校验（null/负 offset/负 length/越界）与 position/remaining/hasRemaining；
    截断延续序列、第 10 字节越界（数据位 >1 或再带延续位）抛 CorruptFrameException；
    readByte 无符号语义；readBytes 负长度/越界防御；readString UTF-8 往返、长度上限
    与长度前缀解码为负值拒绝；expectEnd 帧尾残留拒绝。
  - `JwtKeyRotationServiceTest`（5 例）：keyFor 四分支（null kid 回退当前密钥兼容
    旧 token / 当前 kid 命中 activeKey 同实例 / 上一版 kid 解析 resolvePreviousSigningKey
    且与当前密钥不同 / 未知 kid 返回 empty）；previousKey 未配置 previousJwtSecret
    时为 empty 且不影响当前密钥路径。
  - `JwtProviderTest`（7 例）：generate→parse 声明无损往返（subject/issuer/username/
    authorities/roles/tokenVersion/clientId/tenantId/aud）；签发写入当前 kid 头；
    tokenVersion 缺省回落 1；roles/permissions 为 null 序列化为空串；上一版密钥签发
    的旧 token（带上一版 kid 头）在轮换过渡期仍可解析；未知 kid 与「kid 合法但签名
    密钥外来」两种伪造 token 均被拒绝。
- **测试**：后端 `mvn -o test` 981 例全过（954 + 27），BUILD SUCCESS；前端 lint
  0 errors / 161 例 / build 通过；门禁 `--strict` 全绿；`git diff --check` 干净。
- **注意**：jjwt 0.12 解析侧将 `aud` 声明规范化为集合，断言须用 `claims.getAudience()`
  而非 `get("aud", String.class)`；`Varint.Reader(null)` 单参构造因先取 `buf.length`
  抛 NPE 而非 IllegalArgumentException（防御分支在双参构造内），测试按实际行为断言；
  HS256 密钥必须 ≥256 位，测试用 32 字节确定性密钥。

### 基础组件回归（雪花 ID/本地密钥源/JWT 转换器）

- **背景**：扩大注册类组件扫描后，锁定 3 个无直接回归的基础组件：
  `IdGenerator`（轻量雪花 ID，主键生成单一入口）、`LocalSecretProvider`（本地密钥源
  默认实现）、`JwtAuthConverter`（JWT → Authentication，鉴权链路的 principal 装配点，
  曾修复数值声明 ClassCastException 500）。
- **实现**：新增 3 个测试类共 9 例，均为不依赖 Spring 上下文的离线单测：
  - `IdGeneratorTest`（3 例）：workerId 10 位边界（0/1023 合法，-1/1024 拒绝）、
    ID 位段结构（workerId 占 12–21 位、时间戳位段接近当前时间、符号位恒 0）、
    批量 1000 例唯一且严格递增。
  - `LocalSecretProviderTest`（2 例）：逻辑键命中/未命中、null 键返回 empty 不抛。
  - `JwtAuthConverterTest`（4 例）：数字 subject → 交互式用户（userId/username/
    tenantId/clientId/tokenVersion/roles/permissions 全声明映射，数值声明按 Number
    取值防 ClassCastException）、缺失 tokenVersion 回落 1 且无租户声明保留 null
    （禁硬编码 0）、非数字 subject → OAuth2 客户端令牌（scope 映射 SCOPE_ 权限）、
    标准 `client_id` 与交互式 `clientId` 双声明兼容。
- **测试**：新增 9 例；后端测试 945 → 954 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：`IdGenerator` 为静态单例（workerId/lastTimestamp/sequence 静态态），
  测试须在 `@AfterEach` 复位 workerId=1 防跨测试污染；`JwtAuthConverter` 对租户 ID
  的口径是「声明缺失保留 null，禁硬编码 0」，与多租户隔离强相关。

### BPMN 编译器回归

- **背景**：`BpmnWorkflowBuilder`（设计图 → BPMN 2.0 XML，经 Flowable 部署为流程
  定义版本）无直接回归——节点映射（START/END/APPROVAL/SERVICE/CC/GATEWAY）、
  驳回网关自动插入与改源、条件/默认流写法均无锁定，改动易静默破坏部署。
- **实现**：新增 `BpmnWorkflowBuilderTest` 共 7 例，离线单测（Flowable 转换器直出 XML）：
  - SERVICE/CC → serviceTask 并绑定 GenericStepDelegate/CcStepDelegate 委托；
    START 固定 id `start`；flow id 取自设计边 id；无分支图不产生网关；
  - 审批节点 → userTask 多实例（受让人变量 `node_<id>_assignees` 注入、完成条件以
    阈值变量表达）；rejectPolicy 缺省 NONE 不插驳回网关；
  - 带驳回策略的审批节点自动插 `<id>_rejectgw` 网关：出边改源到网关、驳回流转由
    `${rejected_<id> == true}` 条件边承担、无上一审批落统一驳回终点 `rejectedEnd`；
  - 驳回策略分派：END → 统一驳回终点、SPECIFIC → 指定节点（指向 START 回落）、
    PREVIOUS → 上一审批节点；
  - GATEWAY 出边条件经 `${}` 包裹（设计边存裸表达式）、默认边写为 `default` 属性；
  - RATIO 比例会签经阈值变量实现；非法图直接透传校验器 400。
- **测试**：新增 7 例；后端测试 938 → 945 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：BPMN XML 序列化细节——比较运算符 `>=` 在文本中转义为 `&gt;=`（断言锚定
  变量名而非完整表达式）；`rejectedEnd` 终点恒存在（所有驳回策略的兜底汇点），断言
  「未配置驳回策略」时锚定 `_rejectgw` 而非 `rejectedEnd`。

### 工作流设计图校验回归

- **背景**：`WorkflowDesignValidator`（发布前图结构校验，保证生成的 BPMN 合法、
  可部署、可流转到底）无直接回归——其校验分支最多（key/节点 id/起止节点/审批配置/
  连线合法性/出度约束/默认边/可达性），回归价值最高的一个规则类。
- **实现**：新增 `WorkflowDesignValidatorTest` 共 11 例，纯函数离线单测：
  - 合法线性图（START→审批→END）通过；流程 key 标识符形态校验；
  - 起止节点存在性（唯一 START、至少一个 END）、连线非 null；
  - 节点 id 标识符形态与唯一性（先于 toMap，null id 报友好 400 而非 NPE）；
  - 审批配置白名单（审批模式/通过比例 (0,1]/受让人类型/USER 必填表达式/驳回策略）；
  - 连线引用存在性、END 不得有出边；
  - 非条件分支节点单出边约束及「带驳回策略审批节点」豁免（构建器自动插入驳回网关）；
  - GATEWAY 出边条件/默认边约束（无条件须有默认边、至多一条默认边、条件+默认合法）；
  - START 恰一条出边、非 END 节点不得死路、自环场景必须可达 END。
- **测试**：新增 11 例；后端测试 927 → 938 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：校验顺序固定（key → 节点 → 起止 → 审批配置 → 连线 → 出度 → 默认边 →
  出度细节 → 可达性），断言按该顺序取首个错误；`AssigneeResolver`（DSL 依赖）与
  `BpmnWorkflowBuilder`（Flowable 转换器）留待后续轮次按 mock/集成口径覆盖。

### 密钥解析与租户启动护栏回归

- **背景**：纯逻辑覆盖扫描剩余候选中锁定 2 个无直接回归的关键组件：
  `SecretResolver`（外部密钥源 → JWT 配置写入，轮换链路入口）与
  `TenantEnforcementValidator`（M19 启动护栏，fail-fast 阻止「配置不全却开启强制
  隔离」带病上线）。
- **实现**：新增 2 个测试类共 6 例，均为不依赖 Spring 上下文的离线单测：
  - `SecretResolverTest`（3 例）：双键写入（jwt-secret / previous-jwt-secret）、
    部分提供时仅覆盖提供键、空密钥源完全不动原值（环境变量/随机临时密钥逻辑不变）。
  - `TenantEnforcementValidatorTest`（3 例）：默认 enforce=false 启动零回归放行且
    run 时防御性注入快照、合法 enforce=true 配置通过、platform-tables 为空时抛
    「多租户强制隔离配置校验失败，应用启动中止」fail-fast（含可操作修正建议）；
    `@AfterEach` 复位静态快照。
- **测试**：新增 6 例；后端测试 921 → 927 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：`SecretResolver` 仅在 `JwtProperties.resolveSigningKey()` 首次调用前执行
  （建议经 `@DependsOn` 保证顺序）；`TenantEnforcementValidator` 依赖
  `TenantEnforcement` 静态快照，测试结束须 `configure(null)` 复位防跨测试残留。

### 校验器原语回归（导入字段/领域校验/定时任务参数）

- **背景**：扩大纯逻辑覆盖扫描后，锁定 3 个无直接回归的校验器：
  `ImportValidators`（导入场景「一次收集全部字段错误」范式）、`DomainValidators`
  （F1 修复基础组件，Service 入口校验统一原语）、`JobValidator`（定时任务三触发
  类型分支校验，复用 Quartz 解析器保证「校验通过即可被调度」）。
- **实现**：新增 3 个测试类共 16 例，均为不依赖 Spring 上下文的离线单测：
  - `ImportValidatorsTest`（6 例）：`collect` 过滤 null/空白并返回不可变列表、必填/
    最大长度（附当前长度）、整数范围（可空语义/解析失败/闭区间边界）、枚举取值
    （大小写不敏感 + 错误信息列出合法值）、正则整体匹配（trim、hint 拼接）。
  - `DomainValidatorsTest`（4 例）：泛型白名单通过返回原值、枚举名精确匹配
    （大小写敏感，语义优于 `Enum#valueOf`）、long/int 闭区间范围、非负校验。
  - `JobValidatorTest`（6 例）：公共字段守卫顺序（名称/taskKey/触发类型）、
    CRON 分支复用 Quartz 解析器（业务 5 段与非法表达式）、SIMPLE 分支正值与
    5 秒下界、ONE_TIME 分支须晚于当前时间、参数 JSON 合法性与 2048 上限、
    `parseCron` 返回 Quartz 原生对象。
- **测试**：新增 16 例；后端测试 905 → 921 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：`JobValidator.validate` 公共字段先于分支校验（名称→taskKey→触发类型→
  分支→params）；`QuartzCron.SMALLEST_SCHEDULE_IN_SECONDS = 5` 为 SIMPLE 与
  JobIntervalUnit 共享的下界；业务侧 5 段分钟精度 cron 在注册时归一化为 Quartz 6 段。

### 基础件纯逻辑回归（文本截断/客户端 IP 解析/消息编解码）

- **背景**：扩大纯逻辑覆盖扫描（`*Utils`/`*Codec`/`*Resolver` 等模式）后，锁定 4 个
  无直接回归的基础件：`TextUtils`（四处规则类收敛的截断单一事实来源）、
  `ClientIpResolver`（可信跳数取值，防限流键绕过与审计污染）、实时通道二进制协议
  `ControlCodec` / `FrameCodec`（设计稿 §1.1/§3.3 线编码契约）。
- **实现**：新增 4 个测试类共 21 例，均为不依赖 Spring 上下文的离线单测：
  - `TextUtilsTest`（3 例）：短文本原样、纯截断无省略号、null/非正 max/空串退化归一。
  - `ClientIpResolverTest`（7 例）：null 请求回落 unknown、可信跳数 0 完全不采信 XFF、
    单/双级代理自右向左取值、伪造超长 XFF 判定链路不可信回落 remoteAddr、
    IPv4 端口剥离 / IPv6 方括号与原文多冒号保持、空段丢弃、负跳数按 0 处理。
  - `ControlCodecTest`（5 例）：ACK seq 经 zigzag64 全值域往返（含 Long.MIN/MAX）、
    帧头布局（魔数 'A'/版本/flags bit0）、PING/PONG 恒 4 字节裸帧、decodeAck 严格
    类型校验、魔数/版本/未知类型/帧尾残留四种协议违规拒绝。
  - `FrameCodecTest`（6 例）：Envelope 往返（含/缺省 traceId 对称、UTF-8 中文载荷、
    二进制载荷）、帧头魔数 'W'、payload 声明超 1MB 拒绝（防恶意大帧）、魔数/版本
    校验、`looksComplete` 预检（null/短帧/魔数错）。
- **测试**：新增 21 例；后端测试 884 → 905 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：XFF 链路语义——右侧 trustedProxyCount 跳为可信代理，remoteAddr 本身不入
  XFF，客户端取倒数第 k 段（k=跳数）；测试修正了一处对双级代理取值的理解偏差
  （末段亦为可信代理，客户端为首段），实现行为正确未改动。

### 参数分组与运营总览规则链纯函数回归（配置分组/仪表盘/短信记录/租户开通）

- **背景**：收官规则类覆盖缺口——最后 4 个无直接回归的纯函数规则类：系统参数分组
  （`ConfigGroupRules`，M36）、运营总览与趋势（`DashboardRules`，M27）、短信发送记录
  （`SmsRecordRules`，存/查口径同源）、租户开通管理员校验（`TenantProvisioningRules`）。
- **实现**：新增 4 个测试类共 20 例，均为不依赖 Spring 上下文的离线单测：
  - `ConfigGroupRulesTest`（3 例）：按 config_key 首个 `.` 派生分组（无前缀归 other）、
    已知分组中文展示名（import/export 同组）、未知分组回退前缀本体、
    分组字典导出不可变视图（11 个已知分组）。
  - `DashboardRulesTest`（7 例）：非负钳制与趋势天数收敛 [1,90]、总览计数负值归零、
    可观测快照脏数据经 `clampNonNegative` 归零、稀疏趋势点补齐连续日期（缺失计 0、
    重复日期取首个、null 点与 null 日期跳过、负值钳制）、六序列趋势组装、
    `metricOrder` 15 字段稳定序。
  - `SmsRecordRulesTest`（6 例）：号码掩码与 trim、保序逗号拼接、正文摘要控制符折叠
    +截 200 追加省略号、结果码仅 SUCCESS/FAILED、网关筛选按 Provider 枚举名匹配
    （未知忽略）、`truncate` 纯截断委托 TextUtils。
  - `TenantProvisioningRulesTest`（4 例）：角色/部门编码大写租户码派生、管理员结构
    校验五项错误并列聚合、用户名空白回落默认 admin、密码复杂度策略在结构通过后兜底
    （逐条拦截，首条失败即返回）、结构不通过时短路不触发策略。
- **测试**：新增 20 例；后端测试 864 → 884 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：测试经验第三次确认 `List.of` 不接受 null 元素（含 null 入参须用
  `Arrays.asList`）；`PasswordPolicy.validate` 逐条校验（长度→大小写→数字→特殊字符→
  弱口令库），首条失败即抛出，断言须按拦截顺序取首条文案。

### 已读回执与在线会话规则链纯函数回归（公告/站内信/在线会话/登录限制）

- **背景**：已读回执与在线治理 5 个纯函数规则类无直接回归：催办批量收敛共享规则
  （`RemindLimitRules`）、公告已读回执（`AnnouncementReadRules`，懒插入模型分母口径）、
  站内信已读回执（`MessageReadRules`，eager 投递模型）、在线会话展示状态与心跳节流
  （`OnlineSessionRules`）、登录限制时长白名单与生效判定（`RestrictionRules`）。
- **实现**：新增 5 个测试类共 18 例，均为不依赖 Spring 上下文的离线单测：
  - `RemindLimitRulesTest`（1 例）：null 取默认 100、越界收敛 [1,500] 而非报错。
  - `AnnouncementReadRulesTest`（5 例）：分母缺失（audience_count=0）返回 0.0 不造分母
    避免假精确、已读率保留一位小数且分子钳制 [0, 分母]、未读同源推导不为负、
    催办批量委托共享规则、仅 PUBLISHED 可催办。
  - `MessageReadRulesTest`（5 例）：eager 模型分母天然存在、已读率/未读同上口径、
    `hasUnread` 门控无未读不催办（避免空发打扰）、催办批量委托共享规则。
  - `OnlineSessionRulesTest`（4 例）：展示状态优先级 RESTRICTED > IDLE > ONLINE
    （被限制用户即使会话存活也标记已限制）、null 活跃时间显示 ONLINE、
    空闲判定「严格大于」阈值（恰在阈值仍 ONLINE）、心跳节流「恰等于间隔视为到点」。
  - `RestrictionRulesTest`（3 例）：时长白名单 7 档拒绝任意数值（防误配置超长期限）、
    长期(0) 到期时间为 null、生效判定须 ACTIVE 且（长期 或 未过期）——恰到期不生效
    （isAfter 严格判定），到期未扫到的记录同样放行（与定时任务互为兜底）。
- **测试**：新增 18 例；后端测试 846 → 864 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：公告（懒插入，分母用发布时活跃用户快照）与站内信（eager 投递，
  分母为回执行数）分母口径不同，两组测试分别锁定，防口径互串；
  `RestrictionRules.isActive` 与 `OnlineSessionRules.displayStatus` 共用同一限制
  生效判定来源，避免「页面显示生效中、登录却放行」的口径分裂。

### 通知治理规则链纯函数回归（退订追加/聚合摘要/通知中心/模板）

- **背景**：通知治理链 4 个纯函数规则类无直接回归：退订链接尾注追加
  （`UnsubscribeAppendRules`，短信/邮件适配器同源口径）、聚合摘要
  （`NotificationDigestRules`，M17 配置匹配与条目渲染）、通知中心近期条目合并
  （`NotificationCenterRules`）、通知模板变量提取与渲染（`NotificationTemplateRules`）。
- **实现**：新增 4 个测试类共 20 例，均为不依赖 Spring 上下文的离线单测：
  - `UnsubscribeAppendRulesTest`（4 例）：null 链接原样返回、正常追加尾注、
    追加后超长整体回落原正文（不因注入链接把消息拦在长度门外）、恰不超长正常追加。
  - `NotificationDigestRulesTest`（5 例）：聚合白名单大小写不敏感且空白 msgType 归一
    NOTICE、空白候选元素忽略、单行摘要标题优先/正文回退/空白折叠/截 80 无省略号、
    条目保留最新 N 条且不改入参（maxItems≤0 按 1）、渲染编号行与「…共N条」补偿后缀。
  - `NotificationCenterRulesTest`（5 例）：近期条目数收敛而非拒绝（null→10、越界钳制
    [1,50]）、未读合计、公告+站内信合并按 occurredAt 倒序截断、null 沉底、
    空输入容错、相同时间戳保持合并次序。
  - `NotificationTemplateRulesTest`（6 例）：渠道归一匹配枚举名、`${var}` 提取保序去重
    且容忍变量名前后空白、非法变量名（数字开头/含连字符）不提取、渲染未提供变量原样
    保留（预览安全）、替换值 `quoteReplacement` 防正则注入、业务校验错误聚合
    （编码 2–64 位大写开头/名称/渠道/内容 4000）。
- **测试**：新增 20 例；后端测试 826 → 846 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：`UnsubscribeAppendRules` 以 null 为「不追加」信号（调用方经
  `links.get(...)` 取链接、缺省即 null）；空白链接不在铸造产物中出现，
  本轮锁定该口径为回归。

### 基础层规则链纯函数回归（分页护栏/消息信封/网关窗口/租户规则）

- **背景**：基础层（scaffold-common / scaffold-framework）5 个纯函数规则类无直接回归：
  OFFSET 深翻页护栏（`PagingRules`，前后端阈值对齐的单一事实来源）、消息信封补洞判定
  （`EnvelopeRules`，重连恢复口径）、网关固定窗口对齐（`GatewayWindowRules`）、
  租户 ID/编码/联系人结构校验（`TenantRules`）与租户隔离态势快照组装
  （`TenantIsolationRules`，M28 只读诊断）。
- **实现**：新增 5 个测试类共 22 例，均为不依赖 Spring 上下文的离线单测：
  - `PagingRulesTest`（4 例）：page/size 归一钳制（page<1 归 1、size ∈ [1,100]）、
    极小负页码 long 运算防溢出、上限 5000 行「严格大于」边界（恰 5000 不越限）、
    护栏文案逐字模板。
  - `EnvelopeRulesTest`（4 例）：seq 补洞缺口计数（连续/缺失/首条即空洞）、重复与
    滞后不视为空洞（幂等丢弃）、去重判定、水位单调不减（防回退）。
  - `GatewayWindowRulesTest`（2 例）：窗口长度非正归一 1 秒（防取模除零）、
    窗口起点按窗口长度整数倍对齐（恰为整数倍即自身）。
  - `TenantRulesTest`（7 例）：租户 ID 非负校验与 0 号平台租户判定、Number/数字串
    归一（负数/非数字/空串返 null 不静默回落）、编码 3–64 位大写白名单边界、
    名称 trim 后 1–128、全字段校验错误聚合（编码/名称/状态/电话/邮箱/过期时间）、
    联系人空值视为未填、状态归一大小写不敏感。
  - `TenantIsolationRulesTest`（5 例）：enforce=false → DISABLED、开启且配置自洽 →
    OK（含作用域字段：租户/平台管理员/旁路标记）、platform-tables 为空 → INVALID
    （说明含修正建议）、配置快照未注入 → DISABLED；测试后重置静态快照与线程作用域，
    防跨测试残留。
- **测试**：新增 22 例；后端测试 804 → 826 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：`TenantIsolationRules` 依赖 `TenantEnforcement` 静态快照与 `TenantContext`
  线程作用域，测试须在 `@AfterEach` 中 `configure(null)` + `clear()` 复位，
  避免静态态污染同模块其他测试。

### 安全域规则链纯函数回归（忘记密码/密码历史/OAuth2 自省/列权限）

- **背景**：安全域 4 个纯函数规则类无直接回归：忘记密码身份核验
  （`ForgotPasswordRules`）、密码历史复用判定与裁剪（`PasswordHistoryRules`）、
  OAuth2 令牌自省响应拼装（`OAuth2IntrospectRules`）、字段级数据权限码派生与校验
  （`ColumnPermissionRules`）——其边界（null 安全、防账号枚举、裁剪排序、码解析拒绝、
  注解结构错误聚合）此前只被上层服务间接覆盖。
- **实现**：新增 4 个测试类共 17 例，均为不依赖 Spring 上下文的离线单测：
  - `ForgotPasswordRulesTest`（4 例）：凭据提供判定、trim 后相等匹配与空值永不匹配、
    二选一核验通过、库中字段全空与凭据错误同口径拒绝（防账号枚举，不泄漏账号存在性）。
  - `PasswordHistoryRulesTest`（4 例）：任一历史哈希命中即复用、候选/列表/null 项容错、
    按 createdAt 降序保留最近 N 条、恰等于上限不裁剪、createdAt 为 null 视为最旧优先裁剪。
  - `OAuth2IntrospectRulesTest`（3 例）：RFC 7662 标准声明映射（scope/client_id/username/
    sub/aud/iss/exp/iat/authorities）、username 缺省回退 sub 且可选声明不进入响应体、
    失效令牌最小响应 `{active:false}`。
  - `ColumnPermissionRulesTest`（6 例）：权限码 `<resourceCode>:column:<field>` 派生与
    非法码解析拒绝（缺分隔符/段为空/段纯空白）、资源与字段展示名回退、字段合并按名去重
    保留首次声明且 strategy 回退 MASK、注解结构校验错误聚合与合法声明通过。
- **测试**：新增 17 例；后端测试 787 → 804 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：`PasswordHistoryRules.idsToPrune` 的 javadoc 原写「待删除 id 从旧到新」，
  实现为按 createdAt 降序遍历（从新到旧），本轮已修正文档口径与实现对齐（删除顺序对
  调用方无语义影响，不改动行为）；测试经验再次确认 `List.of` 不接受 null 元素
  （含 null 入参场景须用 `Arrays.asList`）。

### 通知多渠道规则链纯函数回归

- **背景**：通知链路的「存什么」与「发什么」两端纯函数此前只有上层服务间接覆盖：
  发送记录摘要/接收方脱敏（`NotificationRecordRules`）与短信/邮件发送前校验
  （`SmsRules` / `EmailRules`）的边界行为——掩码口径、截断省略、控制符注入净化、
  上限拒绝——无直接回归，改动易静默漂移。
- **实现**：新增 3 个测试类共 16 例，均为不依赖 Spring 上下文的离线单测：
  - `NotificationRecordRulesTest`（8 例）：渠道/结果筛选值归一（大小写不敏感、非法返 null）、
    标题/正文摘要控制符折叠与省略号截断、extra 键值限长、手机/邮箱/webhook 三类掩码、
    ID 折叠（超 5 个「…共N个」）、接收方摘要按渠道分发（SMS/EMAIL/IN_APP/WEBHOOK/WEBSOCKET，
    广播与未知维度口径）、接收数与摘要同源推导（广播记 0、WEBHOOK 记 1）。
  - `SmsRulesTest`（4 例）：号码归一容忍 +86/86 前缀与分隔符、归一批量保序去重与
    空/非法/超 100 上限拒绝、签名剔除控制符并按含括号总长 32 截断、草稿组装对空内容与
    含签名超长（500）的 400 拒绝。
  - `EmailRulesTest`（4 例）：地址形态校验（域名点号后缀、空白、254 上限）、报文头
    CRLF/TAB 注入净化折叠、收件人保序去重与超 50 上限拒绝、草稿组装对发件人/收件人/
    主题/正文的逐项 400 拒绝。
- **测试**：新增 16 例；后端测试 771 → 787 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：断言与实现精确对齐——`TextUtils.truncate` 为纯截断（不追加省略号，摘要的
  省略号由 `summarize` 流水线自行拼接）；`SmsRules.appendSignature` 的控制符为剔除而非
  替换空格；`List.of` 不接受 null 元素（含 null 入参场景须用 `Arrays.asList`）。

### SqlTables ↔ DDL 结构一致性回归

- **背景**：`SqlTables` 的 `TableRef` 常量与 `db/init/ddl.sql` 的建表声明此前无一致性守护，
  「删表忘删常量 / 加常量忘建表」的口径漂移只能靠人工发现（上一轮清理
  `wf_definition_ext` / `wf_node_config` 死表时即发现该风险）。
- **实现**：新增 `SqlTablesDdlConsistencyDdlTest` 结构回归——从 `SqlTables.java` 源码提取
  全部 `TableRef` 表名、从 `ddl.sql` 提取全部 `CREATE TABLE`，双向断言一致
  （白名单：`schema_baseline` 为部署校验读取的版本快照元数据表，不经 TableRef 访问）；
  并抽样锚定接代表 `wf_workflow_design` 的常量与列集完整。
- **现状核实**：全量扫描结果为「无漂移、无死常量」——上一轮死表清理后两侧已完全一致；
  本轮将该事实固化为回归测试，后续任何一侧单独改动都会被测试拦截。
- **测试**：新增 2 例；后端测试 769 → 771 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：测试以仓库相对路径读取 `SqlTables.java` 源码（依赖多模块标准布局，
  surefire 工作目录为模块 basedir）；若目录布局调整，报错信息已注明排查方向。

### 清理遗留工作流死表

- **背景**：`wf_definition_ext`（设计器单行旧方案）与 `wf_node_config`（节点配置子表）为
  「自定义工作流设计」早期结构，已被 `wf_workflow_design`（`nodes_json` / `edges_json`
  单一可信源）完全取代。全仓无任何读写路径：`SqlTables` 仅剩常量定义，
  `TenantIsolationAuditService` 仅在注释中以其举例（且该表无 `tenant_id` 列），
  属纯遗留噪音——租户治理遍历（`TenantTables.businessTableRefs` 反射收集）与
  隔离自检白名单中各多一张无效表。
- **实现**：新库 `ddl.sql` 删除两张死表的 `CREATE TABLE`；`SqlTables` 删除
  `WF_DEFINITION_EXT` / `WF_NODE_CONFIG` 常量（编译通过即证明无引用残留）；
  `TenantIsolationAuditService` D1 注释示例泛化（防御逻辑保留——表无 `tenant_id` 列
  跳过租户过滤的守卫语义不变）；存量库提供 `upgrade_drop_legacy_workflow_tables.sql`
  （带 `information_schema` 存在性守卫的 `DROP TABLE`，可安全重复执行，脚本在空库上
  双双跳过）。
- **测试**：新增 `LegacyWorkflowTablesRemovalDdlTest`（3 例）：DDL 不再声明死表、
  清理脚本按表名精确守卫且可重复执行、接代表 `wf_workflow_design`（含 `uk_tenant_key`）
  完整保留。后端测试 766 → 769 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库执行清理脚本前请确认两表数据无需留存审计（脚本头部已提示导出归档）；
  该清理不影响任何运行时行为——两表自「设计器单行方案」下线后即无数据写入路径。

### 升级脚本统一存在性守卫

- **背景**：`db/init/` 下 15 个 `upgrade_*.sql` 存量库升级脚本的加列与建索引均为裸 DDL，
  重复执行会报「重复列 / 索引已存在」中断；文件头注释依赖 DBA 手工做前置检查，
  存量库升级容错性差。
- **实现**：全部脚本的 `ALTER TABLE ... ADD COLUMN` 与 `CREATE UNIQUE INDEX` 统一改为
  `information_schema` 存在性检查 + `IF(...)` 动态 SQL + `PREPARE/EXECUTE/DEALLOCATE` 执行
  （标准 SQL，非存储过程，符合 no-procedure 门禁）；列守卫按表名 + 列名、索引守卫按
  表名 + 索引名精确检查，已存在则输出跳过提示；去重 `DELETE` 天然幂等无需守卫。
  双列脚本（`upgrade_user_contact_unique_index.sql`）按列拆分为两个独立守卫块，
  单列已存在不影响另一列补齐。脚本头部「执行约束」注释与 init README 说明同步更新。
- **测试**：新增 `UpgradeScriptGuardDdlTest`（3 例）扫描全部 15 个脚本，锁定「守卫必在、
  无裸 DDL、守卫按表/列（索引）精确检查」契约；既有 15 个 `*UniqueIndexDdlTest`
  （45 例）全过，确认脚本结构断言与守卫兼容。后端测试 763 → 766 例。
- **验证**：前端 161 例、门禁 --strict 全过（含 no-procedure）、Lint（0 errors）与
  Vite 生产构建均通过。
- **注意**：守卫仅保证「重复执行不报错」，存量库升级仍须先备份并在停写窗口执行；
  `PREPARE/EXECUTE` 为 MySQL 标准 SQL，普通客户端可执行，不引入存储过程。

### 字典数据值补齐数据库唯一约束

- **背景**：`sys_dict_data` 没有字典值唯一索引，`DictDataService.create()` 与 `update()`
  先查再写（`update` 允许改写 `dict_type_code` / `dict_value`）；同一租户同一字典类型下
  并发创建或并发改值可双双落库。`dict_value` 是前端枚举渲染与状态翻译的取值键，
  重复后按值取标签命中哪条取决于返回顺序，枚举渲染可能错乱。
- **实现**：新库 `ddl.sql` 增加生成列 `dict_value_active`（`deleted=0` 时取 `dict_value`，
  否则 NULL）与唯一索引 `uk_dict_tenant_type_value_active(tenant_id, dict_type_code,
  dict_value_active)`——`sys_dict_data` 为业务表，同一租户同一类型下取值唯一（三元组键），
  与 `existsByTypeAndValue` 的租户隔离查重口径一致；存量库提供
  `upgrade_dict_data_value_unique_index.sql`（加列 → 去重 → 建索引）。冲突面含创建与更新
  路径（`update` 允许改码/改值）：`create` / `update` 捕获唯一键冲突并转换为与预校验一致的
  409「该字典类型下字典值已存在」；冲突发生在缓存更新之前，`dict-data` 缓存无需补偿。
- **测试**：新增 `DictDataValueUniqueIndexDdlTest`（3 例）与
  `DictDataServiceValueConflictTest`（3 例），覆盖生成列 / NULL 语义、三元组唯一口径
  （去重按租户 + 类型分组）、升级脚本顺序、并发创建与改值冲突文案及正常路径不被误伤。
  后端测试 757 → 763 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  租户 + 类型 + 高版本 / 最新 id 去重重复值，被去重行须人工确认标签归并；唯一键不含
  `dict_value` 原列而是生成列，业务逻辑无需感知；HTTP 端点、请求字段与权限码不变。
  至此「先查再写」并发缺口的唯一性加固系列全部收官（12 张表 / 14 个唯一键）。

### 岗位编码补齐数据库唯一约束

- **背景**：`sys_post` 没有岗位编码唯一索引，`PostService.create()` 与 `update()` 先查再写
  （`assertCodeAbsent` 租户隔离查重、`update` 允许改写 `post_code`）；同租户内并发创建或
  并发改码可双双落库。岗位编码是用户岗位分配（`sys_user_post`）与人员档案展示的业务标识，
  重复后按编码定位岗位命中哪条取决于返回顺序，分配与展示可能错乱。
- **实现**：新库 `ddl.sql` 增加生成列 `post_code_active`（`deleted=0` 时取 `post_code`，
  否则 NULL）与唯一索引 `uk_post_tenant_code_active(tenant_id, post_code_active)`——
  `sys_post` 为业务表，编码租户内唯一（与 `assertCodeAbsent` 的租户隔离查重口径一致）；
  存量库提供 `upgrade_post_code_unique_index.sql`（加列 → 去重 → 建索引）。冲突面含创建与
  更新路径（`update` 允许改码）：`create` / `update` 捕获唯一键冲突并转换为与预校验一致的
  409「岗位编码已存在」。
- **测试**：新增 `PostCodeUniqueIndexDdlTest`（3 例）与 `PostServiceCodeConflictTest`（3 例），
  覆盖生成列 / NULL 语义、租户内唯一口径（去重按租户分组）、升级脚本顺序、并发创建与
  改码冲突文案及正常路径不被误伤。后端测试 751 → 757 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  租户 + 高版本 / 最新 id 去重重复编码；唯一键不含 `post_code` 原列而是生成列，
  业务逻辑无需感知；HTTP 端点、请求字段与权限码不变。另经核实：`sys_job.task_key` 为
  处理器路由键（Quartz 注册键按 jobId 构造、同一处理器可多任务复用），**不应**加唯一约束。

### 工作流流程编码补齐数据库唯一约束

- **背景**：`wf_workflow_design` 没有流程编码唯一索引，但 `WorkflowDesignService.delete()`
  的墓碑机制注释明确假设存在 `uk_tenant_key(tenant_id, process_key)`——删除前先给 key 加
  `_<id>_del_<id>` 后缀「释放唯一键」，实际 DDL 无任何唯一索引，墓碑空转；
  `create()` 先查再写（幂等语义：同 key 返回既有设计），同租户内并发创建同 key 设计可双双落库。
  `process_key` 是 BPMN 部署与发起实例（`getPublished` 按 key 找已发布设计）的绑定键，
  重复后发起命中哪条取决于返回顺序，审批路由可能作用到错误流程。
- **实现**：新库 `ddl.sql` 增加生成列 `process_key_active`（`deleted=0` 时取 `process_key`，
  否则 NULL）与唯一索引 `uk_tenant_key(tenant_id, process_key_active)`——索引名与
  `delete()` 墓碑注释假设一致，`wf_workflow_design` 为业务表（每租户一个 process_key 一条
  设计行，版本经 `version` 列原地递增），唯一键含 tenant 维度；存量库提供
  `upgrade_workflow_process_key_unique_index.sql`（加列 → 去重 → 建索引）。create 冲突
  兜底沿用幂等语义：捕获唯一键冲突后重查返回既有设计（与预校验行为一致），
  重查仍为空（并发删除窗口）才显式 409「流程编码已存在」；墓碑改名 + 生成列置 NULL
  双重退出唯一键，删除后同 key 可重建。
- **测试**：新增 `WorkflowProcessKeyUniqueIndexDdlTest`（3 例）与
  `WorkflowDesignServiceKeyConflictTest`（3 例），覆盖生成列 / NULL 语义、租户内唯一口径、
  升级脚本顺序、冲突返回既有设计 / 无既有行显式 409 / 正常路径不被误伤。
  后端测试 745 → 751 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  租户 + 高版本 / 最新 id 去重重复 key（被去重行的草稿内容须人工确认归并）；
  唯一键不含 `process_key` 原列而是生成列，业务逻辑无需感知；HTTP 端点、请求字段与
  权限码不变。

### 通知模板编码补齐数据库唯一约束

- **背景**：`sys_notification_template` 没有模板编码唯一索引，`NotificationTemplateService.create()`
  与 `update()` 先查再写（`update` 允许改写 `template_code`）；同租户内并发创建或并发改码可
  双双落库。`template_code` 是发送侧（M11 `send-with-template`）按编码取模板渲染投递的查找键，
  重复后发送命中哪个模板取决于返回顺序，通知内容与渠道可能错乱。
- **实现**：新库 `ddl.sql` 增加生成列 `template_code_active`（`deleted=0` 时取 `template_code`，
  否则 NULL）与唯一索引 `uk_notification_template_code_active(tenant_id, template_code_active)`
  ——`sys_notification_template` 为业务表，发送侧经租户隔离查询取模板，唯一键含 tenant 维度，
  与 `existsByCode` 的租户隔离查重口径一致；存量库提供
  `upgrade_notification_template_code_unique_index.sql`（加列 → 去重 → 建索引）。
  冲突面含创建与更新路径（`update` 允许改码）：`create` / `update` 捕获唯一键冲突并转换为
  与预校验一致的 409「模板编码已存在」。
- **测试**：新增 `NotificationTemplateCodeUniqueIndexDdlTest`（3 例）与
  `NotificationTemplateServiceCodeConflictTest`（3 例），覆盖生成列 / NULL 语义、租户内唯一
  口径（去重按租户分组）、升级脚本顺序、并发创建与改码冲突文案及正常路径不被误伤。
  后端测试 739 → 745 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  租户 + 高版本 / 最新 id 去重重复编码；唯一键不含 `template_code` 原列而是生成列，
  业务逻辑无需感知；HTTP 端点、请求字段与权限码不变。

### 脱敏策略编码补齐数据库唯一约束

- **背景**：`sys_mask_strategy` 没有策略编码唯一索引，`MaskStrategyService.create()` 与
  `update()` 先查再写（`update` 允许改写 `strategy_code`）；同租户内并发创建或并发改码可
  双双落库。`strategy_code` 是脱敏策略管理的业务标识（解析面按租户加载「启用中」策略、
  供 `MaskStrategyResolver` 序列化/导出前高频命中），管理面按编码定位策略时命中哪条
  取决于返回顺序，治理操作可能作用到错误策略。
- **实现**：新库 `ddl.sql` 增加生成列 `strategy_code_active`（`deleted=0` 时取
  `strategy_code`，否则 NULL）与唯一索引 `uk_mask_strategy_code_active(tenant_id,
  strategy_code_active)`——`sys_mask_strategy` 为业务表，解析面按 tenant_id 显式过滤加载，
  唯一键含 tenant 维度，与 `existsByCode` 的租户隔离查重口径一致；存量库提供
  `upgrade_mask_strategy_code_unique_index.sql`（加列 → 去重 → 建索引）。冲突面含创建与
  更新路径（`update` 允许改码）：`create` / `update` 捕获唯一键冲突并转换为与预校验一致的
  409「策略编码已存在」；冲突发生在 `refreshCache` 之前，解析面缓存无需补偿。
- **测试**：新增 `MaskStrategyCodeUniqueIndexDdlTest`（3 例）与
  `MaskStrategyServiceCodeConflictTest`（3 例），覆盖生成列 / NULL 语义、租户内唯一口径
  （去重按租户分组）、升级脚本顺序、并发创建与改码冲突文案及正常路径不被误伤。
  后端测试 733 → 739 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  租户 + 高版本 / 最新 id 去重重复编码；唯一键不含 `strategy_code` 原列而是生成列，
  业务逻辑无需感知；HTTP 端点、请求字段与权限码不变。

### 字典编码补齐数据库唯一约束

- **背景**：`sys_dict_type` 没有字典编码唯一索引，`DictTypeService.create()` 与 `update()`
  先查再写（`update` 允许改写 `dict_code`）；并发创建或并发改码可双双落库，同一字典编码
  出现两条未删除记录。`dict_code` 是字典数据（`sys_dict_data.dict_type_code`）与前端
  枚举渲染的绑定键，重复后按编码取字典项命中哪条取决于返回顺序，枚举渲染与
  状态翻译可能错乱。
- **实现**：新库 `ddl.sql` 增加生成列 `dict_code_active`（`deleted=0` 时取 `dict_code`，
  否则 NULL）与唯一索引 `uk_dict_code_active(dict_code_active)`——`sys_dict_type` 为平台维表
  （租户豁免隔离），唯一键为全局单列，与 `existsByCode` 全局口径一致；存量库提供
  `upgrade_dict_code_unique_index.sql`（加列 → 去重 → 建索引，被去重类型的字典数据须先归并）。
  冲突面含创建与更新路径（`update` 允许改码）：`create` / `update` 捕获唯一键冲突并转换为
  与预校验一致的 409「字典编码已存在」。
- **测试**：新增 `DictCodeUniqueIndexDdlTest`（3 例）与 `DictTypeServiceCodeConflictTest`（3 例），
  覆盖生成列 / NULL 语义、全局单列口径、升级脚本顺序、并发创建与改码冲突文案及正常路径
  不被误伤。后端测试 727 → 733 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  高版本 / 最新 id 去重重复编码，被去重类型下的字典数据须先归并到保留类型再执行；
  唯一键不含 `dict_code` 原列而是生成列，业务逻辑无需感知；HTTP 端点、请求字段与权限码不变。

### 机构编码补齐数据库唯一约束

- **背景**：`sys_org` 没有机构编码唯一索引，`OrgService.create()` 与 `update()`
  先查再写（`update` 允许改写 `org_code`）；同租户内两个并发创建或并发改码的请求都能通过
  应用层查重并落库，同一租户出现两条同编码未删除机构。机构编码是数据权限
  （`sys_role_data_scope` 部门维度）、审批主管解析与外部系统组织同步的事实键，
  重复后按编码定位机构命中哪条取决于返回顺序，授权与审批路由可能作用到错误部门。
- **实现**：新库 `ddl.sql` 增加生成列 `org_code_active`（`deleted=0` 时取 `org_code`，
  否则 NULL）与唯一索引 `uk_org_tenant_code_active(tenant_id, org_code_active)`——
  `sys_org` 为业务表（各租户独立机构树），唯一键含 tenant 维度，与
  `existsByCode` 的租户隔离查重口径一致；存量库提供 `upgrade_org_code_unique_index.sql`
  （加列 → 去重 → 建索引）。冲突面含创建与更新路径（`update` 允许改码）：
  `create` / `update` 捕获唯一键冲突并转换为与预校验一致的 409「机构编码已存在」。
- **测试**：新增 `OrgCodeUniqueIndexDdlTest`（3 例）与 `OrgServiceCodeConflictTest`（3 例），
  覆盖生成列 / NULL 语义、租户内唯一口径（去重按租户分组）、升级脚本顺序、并发创建与
  改码冲突文案及正常路径不被误伤。后端测试 721 → 727 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  租户 + 高版本 / 最新 id 去重重复编码；唯一键不含 `org_code` 原列而是生成列，业务逻辑无需感知；
  HTTP 端点、请求字段与权限码不变。

### 开放平台客户端 ID 补齐数据库唯一约束

- **背景**：`sys_openapi_client` 没有客户端 ID 唯一索引，`OpenApiClientService.create()`
  先查再写；两个并发注册同 `client_id` 客户端的请求都能通过应用层查重并落库。
  `client_id` 是 OAuth2 授权服务器认证与范围校验的全局查询键
  （`authenticateClient` / `getActiveClient` 均按 `client_id` 无租户维度 fetchOne），
  重复后令牌签发可能命中错误客户端、scopes 校验可能套用错误授权范围，属安全敏感漂移。
  此外 `existsByClientId()` 走 fetchOne 时会被租户隔离隐式追加租户条件，
  强隔离开启下查不到他租户同 ID，查重口径与全局认证链路漂移。
- **实现**：新库 `ddl.sql` 增加生成列 `client_id_active`（`deleted=0` 时取 `client_id`，
  否则 NULL）与唯一索引 `uk_openapi_client_id_active(client_id_active)`——OAuth2 认证
  无租户维度，唯一键为全局单列；存量库提供 `upgrade_openapi_client_id_unique_index.sql`
  （加列 → 去重 → 建索引，去重丢弃的客户端须重新注册并换发密钥）。`update` 不允许改写
  `client_id`，冲突面仅在创建路径：`create` 捕获唯一键冲突并转换为与预校验一致的
  409「客户端 ID 已存在」；`existsByClientId()` 改用 `SqlWriters.countGlobal` 显式全局口径
  （含逻辑删除过滤，不追加租户条件），与唯一索引口径对齐。
- **测试**：新增 `OpenApiClientIdUniqueIndexDdlTest`（3 例）与
  `OpenApiClientServiceIdConflictTest`（2 例），覆盖生成列 / NULL 语义、全局单列口径、
  升级脚本顺序、并发注册冲突文案及正常路径不被误伤。后端测试 716 → 721 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  高版本 / 最新 id 去重重复 ID；被去重行对应的外部系统须重新注册换发密钥；唯一键不含
  `client_id` 原列而是生成列，业务逻辑无需感知；HTTP 端点、请求字段与权限码不变。

### 角色编码补齐数据库唯一约束

- **背景**：`sys_role` 没有角色编码唯一索引，`RoleService.create()` 先查再写；两个并发创建
  同编码角色的请求都能通过应用层查重并落库。角色编码是租户开通
  （`TenantProvisioningRules` 前缀规则）的全局绑定键，重复后开通派生与按编码定位角色
  命中哪条取决于返回顺序。此外 `existsByCode()` 走 count 时会被租户隔离隐式追加租户条件，
  强隔离开启下查不到他租户同编码，查重口径与全局唯一约束漂移。
- **实现**：新库 `ddl.sql` 增加生成列 `role_code_active`（`deleted=0` 时取 `role_code`，
  否则 NULL）与唯一索引 `uk_role_code_active(role_code_active)`——`sys_role` 为平台维表
  （租户豁免隔离），唯一键为全局单列；存量库提供 `upgrade_role_code_unique_index.sql`
  （加列 → 去重 → 建索引）。`update` 不允许改写 `role_code`，冲突面仅在创建路径：
  `create` 捕获唯一键冲突并转换为与预校验一致的 409「角色编码已存在」；
  `existsByCode()` 改用 `SqlWriters.countGlobal` 显式全局口径（不追加租户条件），
  与唯一索引口径对齐。
- **测试**：新增 `RoleCodeUniqueIndexDdlTest`（3 例）与 `RoleServiceCodeConflictTest`（2 例），
  覆盖生成列 / NULL 语义、全局单列口径、升级脚本顺序、并发创建冲突文案及正常路径不被误伤。
  后端测试 711 → 716 例。
- **验证**：前端 161 例、门禁 --strict 全过、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  高版本 / 最新 id 去重重复编码；唯一键不含 `role_code` 原列而是生成列，业务逻辑无需感知；
  HTTP 端点、请求字段与权限码不变。

### 租户编码补齐数据库唯一约束

- **背景**：`sys_tenant` 没有租户编码唯一索引，`TenantService.existsByTenantCode()` 先查再写；
  两个并发创建同名租户的请求都能通过应用层查重并落库。`tenant_code` 是租户开通（provision）、
  多区域数据源路由与租户治理的外部绑定键，重复后按编码命中哪个租户取决于返回顺序，
  路由与治理操作可能作用到错误租户。
- **实现**：新库 `ddl.sql` 增加生成列 `tenant_code_active`（`deleted=0` 时取 `tenant_code`，
  否则 NULL）与唯一索引 `uk_tenant_code_active(tenant_code_active)`——`sys_tenant` 为平台维表
  （租户豁免隔离），唯一键为全局单列，与 `existsByTenantCode` 全局口径一致；存量库提供
  `upgrade_tenant_code_unique_index.sql`（加列 → 去重 → 建索引）。`tenant_code` 不可变更
  （外部系统已按此绑定），冲突面仅在创建路径：`create` 捕获唯一键冲突并转换为与预校验一致的
  409「租户编码已存在」。
- **测试**：新增 `TenantCodeUniqueIndexDdlTest`（3 例）与 `TenantServiceCodeConflictTest`（2 例），
  覆盖生成列 / NULL 语义、全局单列口径、升级脚本顺序、并发创建冲突文案及正常路径不被误伤。
  后端测试 706 → 711 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  高版本 / 最新 id 去重重复编码；唯一键不含 `tenant_code` 原列而是生成列，业务逻辑无需感知；
  HTTP 端点、请求字段与权限码不变。

### 系统参数配置键补齐数据库唯一约束

- **背景**：`sys_config` 没有配置键唯一索引，`ConfigService.existsByKey()` 先查再写；
  两个并发创建或并发改键（`update` 允许改写 `configKey`）都能通过应用层查重并落库，
  同一配置键出现两条未删除记录。`getByKey()` 与内存缓存均以 `config_key` 为键，
  `SystemConfigs.getString` 等全仓动态配置读取命中哪条取决于返回顺序 / 缓存重建时序，
  热更新语义随之错乱。
- **实现**：新库 `ddl.sql` 增加生成列 `config_key_active`（`deleted=0` 时取 `config_key`，
  否则 NULL）与唯一索引 `uk_config_key_active(config_key_active)`——`sys_config` 为平台维表
  （租户豁免隔离），唯一键为全局单列，与 `existsByKey` 全局口径一致；存量库提供
  `upgrade_config_key_unique_index.sql`（加列 → 去重 → 建索引）。服务层 `create` / `update`
  捕获唯一键冲突并转换为与预校验一致的 409「配置键已存在」；冲突发生在缓存更新之前，
  旧缓存无需补偿。
- **测试**：新增 `ConfigKeyUniqueIndexDdlTest`（3 例）与 `ConfigServiceKeyConflictTest`（3 例），
  覆盖生成列 / NULL 语义、全局单列口径、升级脚本顺序、并发创建与改键冲突文案及正常路径
  不被误伤。后端测试 700 → 706 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且按
  高版本 / 最新 id 去重重复键；唯一键不含 `config_key` 原列而是生成列，业务逻辑无需感知；
  HTTP 端点、请求字段与权限码不变。

### 用户手机号 / 邮箱补齐数据库唯一约束

- **背景**：`sys_user` 的手机号 / 邮箱没有任何唯一索引，`UserService.assertContactAvailable` 与
  `ProfileService.assertContactAvailable` 先查再写，两个并发绑定同一手机号 / 邮箱的请求可双双落库。
  手机号承载找回密码 / 核验链路，重复绑定后核验命中哪个账号取决于返回顺序；此前
  `UserService` 注释声称「手机有 uk_tenant_mobile 兜底」，经核对 DDL 该索引并不存在，属注释漂移。
- **实现**：新库 `ddl.sql` 增加生成列 `mobile_active` / `email_active`（`deleted=0` 且值非空时取原值，
  否则 NULL）与唯一索引 `uk_user_tenant_mobile_active(tenant_id, mobile_active)`、
  `uk_user_tenant_email_active(tenant_id, email_active)`——未绑定（NULL）可多行共存，
  解绑后原值可复用，逻辑删除行退出唯一键；存量库提供 `upgrade_user_contact_unique_index.sql`
  （加列 → 手机号 / 邮箱各自去重 → 建索引）。服务层四处写路径
  （`UserService.create/update`、`ProfileService.updateProfile/bindContact`）捕获唯一键冲突后
  重查定位冲突字段（用户名 → 手机 → 邮箱），转换为与预校验一致的 409 文案，均不命中时给出
  可重试的通用占用提示；同步修正 `UserService` 的注释漂移。
- **测试**：新增 `UserContactUniqueIndexDdlTest`（3 例）、`UserServiceContactConflictTest`（3 例）、
  `ProfileServiceContactConflictTest`（3 例），覆盖生成列 / NULL 语义、升级脚本顺序、创建与更新
  路径的冲突定位文案、个人中心绑定冲突与兜底文案；`UserServiceUsernameConflictTest` 的冲突
  stub 适配冲突定位逻辑。后端测试 691 → 700 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列 / 索引存在性守卫，且先去重
  （同一租户内重复手机号 / 邮箱只保留高版本 / 最新 id 行）；唯一键不含原列而是生成列，
  业务逻辑无需感知；HTTP 端点与请求字段不变。

### 用户名补齐数据库唯一约束

- **背景**：`sys_user` 没有用户名唯一索引，`UserService.existsByUsername()` 先查再写；
  两个并发创建同名账号的请求都能通过应用层查重并落库，同一租户出现两个同名未删除账号。
  登录与凭证链路按 `username` 查询命中哪条取决于返回顺序，身份、角色绑定与令牌失效
  （`bumpUsers` 只作用于命中行）都可能作用在错误账号上。
- **实现**：新库 `ddl.sql` 增加生成列 `username_active`（`deleted=0` 时取 `username`，否则 NULL）
  与唯一索引 `uk_user_tenant_username_active(tenant_id, username_active)`，与 `existsByUsername`
  「租户内、未删除行」口径一致；存量库提供 `upgrade_user_username_unique_index.sql`，
  按高版本/最新 id 去重后加列建索引。服务层捕获唯一键冲突并转换为与预校验一致的
  409「用户名已存在」，正常创建路径不受影响。
- **测试**：新增 `UserUsernameUniqueIndexDdlTest`（3 例）与 `UserServiceUsernameConflictTest`（2 例），
  覆盖生成列/NULL 语义、升级脚本顺序、并发创建冲突文案与正常路径不被误伤。后端测试 686 → 691 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列/索引存在性守卫；唯一键不含
  `username` 原列而是生成列，业务逻辑无需感知，逻辑删除后可用同用户名重建；HTTP 端点与
  请求字段不变。

### 系统变量管理端补齐配置值脱敏

- **背景**：`GET /api/system/configs`、`/groups`、`/key/{key}` 原样回显 `configValue` / `defaultValue`，
  `notification.wecom.webhook-url?key=...` 与 `notification.dingtalk.webhook-url?access_token=...`
  等机器人密钥可被任何持有 `system:config:read` 的主体直接读取；配置中心快照虽已脱敏，
  但那是另一模块、另一条数据路径，系统参数管理接口完全未接入。
- **实现**：把敏感键判定提升为 common 的 `SensitiveConfigKeys`（新增 `webhook` 语义片段），
  `ConfigSnapshotSanitizer` 改为委托以保持两端一致；`ConfigService` 新增 `listForDisplay()` /
  `listGroupedForDisplay()` / `getByKeyForDisplay()`，仅管理端出口对配置值与默认值掩码，
  内部 `getByKey()` 仍返回原文供机器人适配器与系统配置端口使用。
- **测试**：新增 `ConfigListSecretMaskTest`（4 例），覆盖列表、按键、分组出口脱敏、内部读取零影响及
  普通配置空值兼容。后端测试 682 → 686 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：密钥类配置现在显示为 `******`，管理端无法通过该接口查看或回写原值，需走数据库/配置中心；
  HTTP 端点、请求字段与内部业务读取语义不变。

### TokenVersion 缓存回填补齐失效代际

- **背景**：`TokenVersionService.currentVersion()` 缓存 miss 后回库读版本再 `cache.put()`；
  `bumpUsers()` 会先递增数据库版本再 `invalidate()`。若请求 A 在失效前读到旧版本 v=1，
  管理员强退/改密把版本升到 2 并清缓存，随后 A 再把 v=1 写回缓存，后续请求在 30 秒 TTL 内
  仍会用 v=1 判定旧 token 有效，强制下线被缓存旁路。
- **实现**：`TokenVersionCache` 增加单调 `generation`，`invalidate()` / `clear()` 先推进代际；
  服务回源前记录代际，回填改用 `putIfUnchanged()`，仅当代际未变才写入。读旧值期间发生的任何
  bump/clear 都会让该次回填失效，下一次校验重新回源拿到新版本。原有 TTL、统计口径与缓存 API 保持可用。
- **测试**：新增 `TokenVersionCacheFillRaceTest`（4 例），覆盖失效后回填丢弃、clear 代际、
  正常回填保留，以及服务级「读旧值 → bump → 旧值回填」交错。后端测试 678 → 682 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：并发强退后旧 token 的失效不再受 TTL 窗口影响；缓存命中率可能因回填放弃略降，
  属于正确性优先的取舍。配置项、HTTP 端点与 JWT 声明不变。

### 表单编码补齐数据库唯一约束

- **背景**：`FormDefinitionService.existsByCode()` 先查再写，但 `sys_form_definition` 没有唯一索引；
  两个并发创建或改码请求都能通过应用层查重并落库，同一租户出现同名启用表单，渲染面按缓存键
  取到的 Schema 取决于命中哪条记录，提交目标也可能随之漂移。
- **实现**：新库 `ddl.sql` 增加生成列 `form_code_active`（`deleted=0` 时取 `form_code`，否则 NULL）
  与唯一索引 `uk_form_tenant_code_active(tenant_id, form_code_active)`，只约束未删除行，逻辑删除后
  仍可用同编码重建；存量库提供 `upgrade_form_code_unique_index.sql`，按高版本/最新 id 去重后建列建索引。
  服务层捕获唯一键冲突并转换为清晰的 409「表单编码已存在」。
- **测试**：新增 `FormDefinitionUniqueIndexDdlTest`（3 例）与 `FormDefinitionCodeConflictTest`（2 例），
  覆盖生成列/NULL 语义、升级脚本顺序、并发创建与改码冲突文案。后端测试 673 → 678 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库须在停写窗口备份后执行升级脚本，脚本无列/索引存在性守卫；唯一键不含 `form_code`
  原列而是生成列，业务逻辑无需感知，请求字段与 HTTP 端点不变。

### 表单定义缓存键补齐租户维度

- **背景**：`FormDefinitionService.codeCache` 以裸 `form_code` 为键，而数据库读取经
  `SqlWriters.scopedSelect` 按租户过滤。强隔离下两个租户使用同一表单编码时，租户 A 先加载的
  启用定义会被租户 B 的 `getEnabledByCode` 命中，导致渲染到另一租户的 Schema，甚至按 A 的
  `targetType` 提交数据到错误目标。
- **实现**：缓存键改为 `cacheKey(formCode)`，强隔离下为 `T{tenantId}|{formCode}`，隔离关闭时固定
  `T0|{formCode}`；写操作继续全量失效，覆盖所有租户。单租户部署行为保持不变。
- **测试**：新增 `FormDefinitionCacheKeyTenantTest`（3 例），覆盖同名编码跨租户生成两个缓存键、
  隔离关闭固定 T0、当前租户键稳定。后端测试 670 → 673 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：旧的无前缀缓存条目不会被新口径命中，重启或任一写操作触发 `refreshCache()` 即可清理；
  HTTP 端点、请求字段与 Schema 校验规则不变。

### 实时推送管理补齐租户可见范围

- **背景**：`RealtimeController` 的在线会话列表、在线总数、定向推送与广播仅校验权限码，
  `GatewayNode.onlineUserCounts()` 返回全网关 userId，`pushToUsers` 可向任意 userId 推送通知。
  被授予 `system:realtime:*` 的非超管主体可跨租户枚举在线用户并注入“系统通知”，
  与已修复的在线用户管理权限缺口同源。
- **实现**：新增 `RealtimeUserDirectoryPort`（realtime 定义、system 以 `RealtimeUserDirectoryAdapter`
  实现，保持 realtime → common 单向依赖），按当前主体租户查询活跃用户集合；强隔离开启时显式带
  `tenant_id` 条件，未开启时保留平台视图。`RealtimeAdminService` 统一以该集合过滤在线会话、
  计算在线数、限定广播目标；定向推送出现范围外 userId 即 403 拒绝整个请求。无登录主体或目录端口
  缺失时 fail-closed 返回空集合。
- **测试**：新增 `RealtimeAdminScopeTest`（5 例）与 `RealtimeUserDirectoryAdapterTest`（2 例），
  覆盖会话过滤、在线数、越权推送拒绝、广播收敛、无主体 fail-closed 及适配器租户条件。
  后端测试 663 → 670 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：广播改为“按可见用户逐人推送”，返回值为成功触达的用户数而非连接数；
  定向推送越权统一返回 403 且不泄露目标是否存在。权限码与 HTTP 端点不变。

### 幂等 FAILED 重试补齐状态 CAS

- **背景**：业务失败后记录置 `FAILED`，允许同 key 指纹重试。`doAcquire()` 判定 `PROCEED` 后
  仅按 id + 租户把记录改回 `PROCESSING`，未带旧状态比较条件也不检查影响行数；两个并发重试
  同时读到 `FAILED` 时会双双更新成功并执行业务。此前补的 DDL 唯一索引只兜底首次 INSERT，
  对已存在记录的状态跃迁没有约束力，审批/转办/消息发送类接口仍可能重复执行。
- **实现**：FAILED→PROCESSING 的 UPDATE 追加 `status = 'FAILED'` 比较并交换条件，按影响行数裁决；
  CAS 失败时重查最新状态，映射为 REPLAY / CONFLICT / MISMATCH，且即使重查仍是 FAILED 也降级为
  CONFLICT，绝不把抢占失败当成放行。命中匹配仍复用 `IdempotencyRules.decide()` 单一口径。
- **测试**：新增 `IdempotencyFailedRetryConcurrencyTest`（4 例），覆盖 CAS 条件、抢占失败后的
  PROCESSING / SUCCESS / FAILED 三种重查结果与响应快照重放。后端测试 659 → 663 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：并发重试中只有一个请求会执行业务，落败方收到 409（或已完成时的响应重放）；
  客户端应把 409 视为“已有在途请求”而非系统错误，HTTP 端点与请求字段不变。

### 脱敏策略写操作改为全量失效缓存

- **背景**：`MaskStrategyService.activeCache` 按租户缓存启用策略且无 TTL，四个写操作却只调用
  `invalidate(0L)`。租户 7 管理员新增/启停策略后，租户 7 缓存永不刷新；
  平台租户 0 的策略会被所有业务租户继承，但其变更也只清掉租户 0 自己的缓存。
  结果新增的 MOBILE / ID_CARD 策略不生效，停用的策略继续脱敏，安全控制被静默旁路，
  解析面回落到调用方兜底类型（常为 NONE）时甚至会让 PII 明文进入导出结果。
- **实现**：`create` / `update` / `delete` / `toggle` 统一改为 `refreshCache()` 全量失效，
  并删除只清单租户的私有 `invalidate()`。管理写操作频率远低于解析命中，全清以一次后续惰性加载
  换取“平台策略继承 + 租户策略变更”两个维度都不残留旧快照。
- **测试**：新增 `MaskStrategyCacheInvalidationTest`（3 例），覆盖创建、租户策略启停、
  平台策略变更清业务租户缓存，并断言 `cacheVersion()` 递增。后端测试 656 → 659 例。
- **验证**：前端 161 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：写操作后首次解析会回查一次数据库；缓存无 TTL 的语义不变，但不再依赖重启/手工刷新纠正策略变更。

### CSV 公式防护补齐前导空白绕过

- **背景**：后端 `CsvExporter.neutralizeFormula()` 与前端 `csv.js` 只检查单元格第一个字符，
  以 `  =1+1`、`\n@evil`、NBSP/全角空格开头的载荷会被当作普通文本放行；Excel / WPS 会忽略
  这些前导空白并继续执行公式，导出中的用户名、备注等用户可控字段可绕过既有 CWE-1236 防护。
- **实现**：两端统一先跳过可忽略的前导空白（空格、换行、NBSP、全角空格等），再判定
  `= + - @` 危险首字符；命中时在原始值最前面补单引号。Tab / CR 本身仍按危险首字符处理，
  数值例外（允许前导空格的 `-5` / `+3.14`）保持不变，避免破坏历史导出结果。
- **测试**：新增 `CsvExporterFormulaWhitespaceTest`（5 例），前端 `csv.test.js` 由 8 例扩到 11 例；
  覆盖空白变体、空格 + 数值、Tab 兼容与写出/toCsv 端到端口径。后端测试 651 → 656 例，
  前端测试 158 → 161 例。
- **验证**：门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：这是导出文本口径变更，不改动任何 HTTP 端点；含前导空白的公式类单元格现在会多一个前置单引号。

### WebSocket 握手补齐 tokenVersion 校验

- **背景**：`JwtHandshakeAuthenticator.resolveUserId()` 只验签并从 JWT 取 `userId`，
  完全跳过 HTTP 链路强制执行的 `tokenVersion` 门禁。用户被强退、禁用或重置密码后，
  虽然 access token 已失效，旧令牌仍可通过 WebSocket 握手建立连接并持续收发消息，
  形成强制下线的绕过入口。
- **实现**：握手鉴权器注入 `TokenVersionService`，解析 JWT 后读取 `tokenVersion`
  声明（缺失按版本 1 兼容历史令牌），与库内版本比对；版本落后或用户不存在即返回 null，
  由握手方拒绝连接。签名/格式异常仍按原口径静默拒绝，不泄露失败原因。
- **测试**：新增 `JwtHandshakeAuthenticatorTokenVersionTest`（5 例），覆盖有效版本、
  版本过期、历史令牌默认版本、已删除用户与非法令牌不打库。后端测试 646 → 651 例。
- **验证**：前端 158 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：强退后已建立的 WebSocket 连接不会主动断开，只在下次握手/重连时按新版本校验；
  配置与 HTTP 端点不变，客户端无需改造。

### 幂等记录补齐数据库唯一约束

- **背景**：`IdempotencyService.doAcquire()` 先 `find` 再 `insert`，并发兜底依赖
  `DataIntegrityViolationException` 重查；但 `sys_idempotency_record` 的 DDL 中没有唯一索引，
  两个同租户、同 `Idempotency-Key`、同 `api_scope` 的并发请求都能插入成功并双双 `PROCEED`，
  审批/转办/消息发送类接口会被执行两次。此前只在写路径补了租户条件，数据库兜底始终缺失。
- **实现**：新库 `db/init/ddl.sql` 增加 `uk_idem_tenant_scope_key`
  （`tenant_id, api_scope, idempotency_key`），与 `keyCondition()` 读写口径一致；
  存量库提供 `db/init/upgrade_idempotency_unique_index.sql`，先按 SUCCESS > FAILED > PROCESSING、
  同级保留最新 id 的规则去重，再创建同名唯一索引。升级说明同步写入 `db/init/README.md`。
- **测试**：新增 `IdempotencyUniqueIndexDdlTest`（3 例），校验新库 DDL 的唯一键定义、
  表字段口径以及存量升级脚本「先去重后建索引」顺序。后端测试 643 → 646 例。
- **验证**：前端 158 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：存量库必须在停写窗口备份后执行升级脚本；脚本不做索引存在性守卫，重复执行会报索引已存在。
  唯一键不含 `user_id`，因为幂等查询本身按租户 + key + scope 定位，跨用户共享同一 key 仍视为同一请求。

### 防重放缓存饱和改为 fail-closed

- **背景**：`ReplayNonceService` 在 nonce 缓存达到上限时会按过期时间淘汰“最早过期的未过期条目”。
  攻击者只要先用一个合法 nonce 调用登录/刷新，再用大量噪声 nonce 填满缓存，就能把仍有效的重放证据挤出；
  随后重放原请求即被放行，防重放形同虚设。过期分支的 `get + put` 也在并发边界下可能双双放行。
- **实现**：新增 `AcquireResult`（`ACQUIRED` / `REPLAY` / `CACHE_FULL`）；缓存满时只清理过期条目，
  若全部仍在 TTL 内则拒绝新 nonce 并 fail-closed，不再淘汰有效记录；过期复用改为 `replace` 条件覆盖，
  并发续期只有一个请求放行。`AntiReplayFilter` 对饱和场景返回 429 / `AUTH_014`，重放仍为 409 / `AUTH_013`；
  兼容旧调用方的 `isReplay()` 在缓存满时同样返回 true。
- **测试**：`ReplayNonceServiceTest` 由 4 例扩到 7 例，新增有效 nonce 不被挤出、过期项优先清理、
  旧接口 fail-closed；新增 `AntiReplayFilterCacheFullTest`（2 例）验证 429 / 409 映射与链路不继续执行。
  后端测试 638 → 643 例。
- **验证**：前端 158 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：启用防重放且请求峰值超过 `max-nonce-cache-size` 时，多余请求会收到 429，需调大缓存或缩短 TTL；
  配置项与 HTTP 端点不变，新增的是错误码 `AUTH_014` 响应语义。

### OAuth2 用户令牌补齐租户与角色声明

- **背景**：`OAuth2TokenProvider.issueUserToken()` 只写 `sub/client_id/scope/authorities/username/tokenVersion`，
  不写 `tenantId` / `roles`。`JwtAuthConverter` 只从 JWT `tenantId` 声明还原租户，
  导致 password 与 authorization_code 授权签发的用户令牌进入 `TenantInterceptor` 时租户为空，
  随后回落到默认租户 0：非默认租户用户查不到本租户数据，默认租户存在数据时还可能越权读写。
  授权码上下文未携带租户，`CodeContext.roles()` 也未写入访问令牌；`client_id` 声明同样未被转换器读取。
- **实现**：两个用户令牌签发重载增加 `tenantId` / `roles` 参数并写入 JWT；授权码 `CodeContext` 增加
  `tenantId` 并在 `issue()` / `consume()` 双向透传；`OAuth2TokenEndpoint` 与授权/同意端点从认证用户、
  当前 principal 传递租户与角色；`JwtAuthConverter` 兼容 `client_id` / `clientId` 两种声明。
- **测试**：新增 `OAuth2UserTokenTenantClaimTest`（6 例），覆盖令牌声明、无租户不硬编码默认租户、
  授权码往返、password/authorization_code 两条端点路径与客户端令牌零回归。
  后端测试 632 → 638 例。
- **验证**：前端 158 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：历史 OAuth2 用户令牌不含 `tenantId`，仍按旧口径回落默认租户，需重新签发后生效；
  client_credentials 令牌保持无租户语义，不受影响。HTTP 端点与响应结构不变。

### 短信长度预算改为按含签名报文计算

- **背景**：`SmsRules.validateAndNormalize()` 先校验原始正文 ≤500 再调用 `appendSignature()`，
  拼接后的最终报文可达 534 字；`appendSignature()` 又先把签名截到 32 字再补方括号，
  实际签名可达 34 字，与 `MAX_SIGNATURE_LEN`（含方括号）的约定不符。超长报文交由网关后
  可能按长短信拆分计费或直接拒发，错误群发还会产生费用。
- **实现**：长度门禁改为校验拼接后的最终正文，并在无签名/有签名时分别给出清晰错误文案与实际长度；
  签名拼接改为先去控制符与已有方括号、再按「含括号总长」截断，保证签名部分恒 ≤32 字且括号完整。
  退订链接追加仍沿用 `MAX_CONTENT_LEN`，天然复用同一预算。
- **测试**：新增 `SmsRulesContentBudgetTest`（7 例），覆盖临界值、签名推送超限、含括号截断、
  控制符净化后预算、无签名上限及手机号归一回归。后端测试 625 → 632 例。
- **验证**：前端 158 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：超限错误文案新增「当前长度」，签名超长时按含括号 32 字截断（此前可到 34 字）；
  HTTP 端点与配置键不变，正文恰好 500 字的短信仍可发送。

### 代码生成模板补齐不可信文本转义

- **背景**：`CodeTemplates` 把管理端传入的 `functionName` / `author` 与表/列注释直接拼入 Java 块注释、
  `@Tag` 字符串、Vue 注释/属性/文本和 JS 注释。`*/`、`"`、`-->`、`<script>`、`{{...}}` 等字符可闭合注释、
  跳出字符串或注入 Vue 模板；元信息推导的 `className` 未校验还会拼进 zip 条目路径，形成 Zip Slip。
- **实现**：新增 `TemplateEscapes`，统一压平换行并把注释终止符、引号、尖括号、反斜杠、`&`、花括号替换为
  全角等价字符；一份净化结果可安全用于所有模板上下文且幂等。`SqlTables` 引用改为白名单标识符；
  `className` 无论来自入参还是表元信息，均按 Java 标识符严格校验，非法即 fail-fast。
- **测试**：新增 `CodeTemplatesInjectionTest`（6 例），覆盖 Java 注释/注解注入、Vue 注释与模板注入、
  列注释跨上下文转义、危险类名拒绝、表名标识符归一与普通文本零影响。后端测试 619 → 625 例。
- **验证**：前端 158 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：含特殊字符的功能名/注释会显示为全角等价字符（如 `"` → `“`、`{` → `｛`），属于防注入取舍；
  `{@code}` 注释内的表名同样收敛，但不改变生成文件的数量、路径规则与 API 契约。

### 配置中心快照补齐敏感键脱敏

- **背景**：配置中心快照仅按 `app.*` 白名单前缀过滤，`app.security.jwt-secret`、
  `app.security.oauth2.private-key`、`app.xxx.password` 等同样位于应用命名空间，
  会被原值回显到 `GET /api/system/config-center/snapshot`；显式传 `prefix=app.security`
  或把 `snapshot-prefix` 置空也都能绕过白名单取回密钥明文。
- **实现**：新增 `ConfigSnapshotSanitizer`，对 `app.security.*` 及含 secret/password/private-key/
  api-key/token/credential 等语义的键统一掩码为 `******`。`ConfigCenterService.snapshot()`
  先脱敏再按前缀过滤，`LocalConfigCenterAdapter` 在生成快照时同步脱敏；远端端口由服务层兜底，
  不依赖具体实现自觉。键名保留供审计，值不再回显。
- **测试**：新增 `ConfigCenterSnapshotSafetyTest`（6 例），覆盖本地适配器、`app.*` 默认前缀、
  空前缀、显式 `app.security` 前缀、状态计数/刷新一致性与常见敏感键模式。
  后端测试 613 → 619 例。
- **验证**：前端 158 例、门禁 56/56、Lint（0 errors）与 Vite 生产构建均通过。
- **注意**：这是展示层脱敏，不改变 `ConfigCenterPort.getProperty()` 的内部读取语义；
  管理接口不提供单键读取，敏感键在快照中仍可见键名但值为固定掩码。

### 异步导出任务补齐归属校验

- **背景**：`ExportJob` 只保存 taskId/模板/状态，不记录提交人与租户；`status()` / `result()` 仅按 jobId 取任务。
  任何持有 `system:export:read` 的用户只要拿到 jobId，就能查询他人在职导出任务状态并下载产物。
  产物本身已按提交者身份与租户生成，因此这是直接的数据越权下载。
- **实现**：`ExportJob` 增加 `submitterUserId` / `tenantId`，`submit()` 在请求线程固化归属；
  `status()` / `result()` 统一校验“同一提交人 + 同一租户”，不匹配与不存在统一返回 `COMMON_404`，
  不泄露任务存在性。异步回调沿用快照中的归属字段，不依赖执行线程的上下文。
- **测试**：`ExportJobServiceTest` 由 3 例扩到 6 例，新增其他用户、其他租户与匿名访问均被拒绝。
  后端测试 610 → 613 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：`ExportJob` 状态接口响应新增两个归属字段（向后兼容的增量字段）；当前不支持管理员代查他人任务，
  如后续需要可通过显式授权策略扩展，不在此次默认放行。

### 幂等记录写路径补齐租户隔离

- **背景**：`IdempotencyService.find()` 经 `SqlWriters.fetchOne` 带租户条件，但 `markSuccess` / `markFailed` /
  `release` 以及过期清理、FAILED→PROCESSING 重入都直接按裸 `id` 或 `(key, scope)` 更新/删除。
  强隔离下两个租户使用相同 `Idempotency-Key` 与 scope 时，A 的成功写会污染 B 的记录并写入 A 的响应快照，
  B 重试可能 REPLAY A 的响应；`release` 还会误删 B 的在途保护。
- **实现**：`keyCondition` 统一经 `SqlWriters.withTenant` 装饰；按 id 的过期删除与重入更新同样追加租户条件。
  读路径继续复用 `keyCondition`，读写口径一致；`purgeExpired` 作为全局清理任务保持跨租户。
- **测试**：新增 `IdempotencyTenantScopeTest`（4 例），覆盖成功/失败/释放三类写路径带租户条件、
  关闭隔离时不注入条件。后端测试 606 → 610 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：DDL 中尚未建立 `(tenant_id, idempotency_key, api_scope)` 唯一索引，
  极端并发下唯一索引兜底仍缺失；本次只修写路径作用域，索引变更需单独评估存量数据。

### 机构树缓存键加入租户维度

- **背景**：`OrgService.orgScopeKey()` 只按数据权限范围生成 `ALL` / `SELF:<userId>` / `ORG:<ids>`。
  `sys_org` 不在平台共享维表清单中，强隔离下机构查询会按 `tenant_id` 过滤；但两个租户的超管都解析为
  `ALL`，缓存键相同。租户 A 首次访问写入整棵机构树后，租户 B 在 TTL 内直接命中，读到 A 的部门编码、
  名称、负责人和层级结构，形成跨租户缓存串味。
- **实现**：缓存键改为 `T<tenantId>|<数据权限签名>`；`enforce=true` 时取当前租户，`enforce=false`
  时固定 `T0`，单租户部署行为不变。原有按数据权限分键的语义保留在 `dataScopeKey()` 中。
- **测试**：新增 `OrgCacheKeyTenantTest`（3 例），覆盖两租户 ALL 键不同、同租户 SELF 键稳定、
  关闭隔离时固定 `T0` 前缀。后端测试 603 → 606 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：部署开启强隔离后旧缓存中的无前缀键将不再命中，首个请求会回源并重建，属预期行为。

### 在线用户管理补齐数据权限

- **背景**：在线会话分页、强制下线、限制/解除目标用户只校验功能权限，不叠加 `system:online` 数据权限。
  拥有功能码的角色即使数据范围仅限本人/本部门，仍能分页看到全量在线用户、按任意会话 ID 强制下线、
  限制任意用户；登录限制分页同样跨范围泄露人员信息。
- **实现**：`DataScopeConditions` 支持带 `user_id` 但无机构列的表按可见用户集合过滤；在线会话分页、强制下线、
  登录限制分页统一接入 `@DataScope` 与 userId 条件；限制/解除目标用户前按 `sys_user` 数据范围校验，
  越权与不存在统一返回 `COMMON_404`，不泄露存在性。
- **测试**：新增 `DataScopeConditionsUserIdTableTest`（3 例）与 `OnlineUserScopeTest`（3 例），覆盖 SELF/机构范围、
  无上下文放行、分页/强退过滤和越权目标拒绝。另修正刷新令牌并发测试的调度顺序断言，消除偶发失败。
  后端测试 597 → 603 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：新增 `system:online` 数据权限资源会由配置页自动发现；未配置规则的账号沿用默认兜底策略
  （当前为 SELF），超管与显式 ALL 规则仍保持全量可见。

### 强制下线补齐访问令牌即时失效

- **背景**：`OnlineSessionFilter` 依赖客户端 `X-Device-Id` 定位会话；缺失头会直接放行，伪造/未知设备号查不到
  会话行也按 fail-open 放行。由于 access token 不携带 deviceId，强制下线只把会话置 `OFFLINE`、吊销刷新令牌，
  不递增 tokenVersion，被踢用户仍可在令牌有效期内省略或伪造设备头继续调用受保护 API。
- **实现**：`OnlineUserService.forceLogout` / `markOfflineByUser` 与 `LoginRestrictionService.restrict` 在置离线和
  吊销刷新令牌后统一调用 `TokenVersionService.bumpUsers`。`TokenVersionVerifier` 在下一个请求即拒绝旧
  access token，不再依赖客户端是否上报设备头；刷新令牌吊销与会话离线语义保持不变。
- **测试**：新增 `OnlineKickTokenVersionTest`（3 例），覆盖定向强制下线、全量下线/登出与限制登录三条路径。
  后端测试 594 → 597 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：tokenVersion 是用户级版本，任一强制下线/限制操作会让该用户所有旧 access token 立即失效，
  其他在线设备需重新登录；这是为消除设备头绕过而采取的 fail-closed 取舍。DB 异常时在线会话校验仍保持既有 fail-open。

### XLSX 稀疏列引用增加逻辑列数上限

- **背景**：`XlsxDataReader.columnIndex` 解析 `r` 属性时无上限，`putCell` 又按列号无界扩表；
  一个不到 1 KB 的工作表只要包含 `r="ZZZZZZ1"`，就会让单行逻辑列数达到数亿，`toTabular` 再补齐一次，
  直接耗尽堆内存。已有的 32 MB 解压上限无法约束这种逻辑稀疏放大。
- **实现**：列号解析改用 `long` 累加并在超过 Excel 规范上限 16384（XFD）时立即抛异常；
  `putCell` 与 `toTabular` 各保留一道硬上限校验，确保单表逻辑列数不可能由极小输入放大到 OOM。
  超限统一抛 `IllegalArgumentException`，由导入链路转为 400。
- **测试**：`XlsxDataReaderSafetyTest` 由 3 例扩到 6 例，新增超长列引用被拒、合法最大列 `XFD1`
  仍可解析以及 `readWorkbook` 多段路径同样拒绝。后端测试 591 → 594 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：上限采用 Excel 2007+ 规范的 16384 列；旧版 `.xls` 不经过本读取器，不受影响。

### 文件管理直连 DSL 补齐租户隔离

- **背景**：`FileService.stats()`、`toViewsWithSharedFlag()` 与下载计数更新直接使用 `DSLContext` 聚合/自增，
  绕过了 `SqlWriters` 的租户条件装饰。强隔离开启时，文件列表已按租户过滤，但统计总量、来源模块分布、
  共享标记引用数和下载计数仍跨租户，造成元数据泄露并可能误改其他租户记录。
- **实现**：将 `SqlWriters.withTenant` 提升为公共谓词入口，供无法使用 `scopedSelect` 的 GROUP BY / UPDATE
  直连查询复用；上述三处条件均追加 `tenant_id = currentTenantId()`。平台维表与隔离关闭时行为不变。
- **测试**：新增 `FileServiceTenantScopeTest`（4 例），覆盖统计聚合、共享标记引用数、下载计数更新在
  `enforce=true` 时带租户条件，以及关闭隔离时不注入条件。后端测试 587 → 591 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：文件物理存储路径不含租户前缀，隔离仅作用于 `sys_file` 元数据；新增直连 DSL 查询时必须显式调用
  `SqlWriters.withTenant`，否则不会被现有门禁自动发现。

### 刷新令牌轮换改为原子占用防并发双花

- **背景**：`RefreshTokenService.rotate` 原先先签发新令牌、再无条件按 id 把旧令牌置为 `ROTATED`，
  既不检查影响行数也不带 `revoked_at IS NULL` 条件。同一 refresh token 并发刷新时，两个事务可能都读到未吊销
  快照并各自签发新令牌；`verify` 与 `rotate` 之间也存在 TOCTOU，家族重放检测会被并发双花绕过。
- **实现**：轮换先用 `WHERE id=? AND revoked_at IS NULL` 条件更新原子占用旧令牌，只有影响行数 1 的请求才
  继承家族并签发新令牌；影响行数 0 视为重放，吊销整个家族并返回 `TOKEN_REVOKED`。签发顺序调整为先占用后签发，
  占用失败不产生新凭证。
- **测试**：新增 `RefreshTokenRotationConcurrencyTest`（4 例），覆盖占用成功顺序、占用失败不签发、
  已吊销令牌吊销家族及双线程并发仅一个成功。后端测试 583 → 587 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：占用后的新令牌签发若因其他异常失败，调用方事务会整体回滚；独立调用 `rotate` 时需保证外层事务语义，
  不建议在无事务上下文下单独使用。

### OAuth2 password 授权补齐强制改密门禁

- **背景**：交互式登录与令牌刷新都会拒绝 `password_expired=1` 的初始/重置密码用户，但
  `OAuth2UserAuthenticator` 只校验禁用/锁定状态和密码匹配，匿名 `/oauth2/token` 的 password 授权可签发带完整
  权限的用户令牌，完全绕过「先改密再使用」闭环。
- **实现**：密码匹配成功后复用 `SecurityErrorCode.MUST_CHANGE_PASSWORD` 拒绝签发；错误经令牌端点既有
  `BusinessException` 映射返回 400 `invalid_grant`。判定放在密码校验之后，未认证方无法借此探测账号状态。
- **测试**：`OAuth2UserAuthenticatorTest` 由 4 例扩到 7 例，新增需改密拒绝、无需改密放行、`null` 兼容放行。
  后端测试 580 → 583 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：公开改密端点 `/api/auth/change-password` 仍可在未登录状态下凭用户名+原密码完成改密，因此新门禁
  不会造成「无法登录也无法改密」死锁；OAuth2 机器调用应在改用新密码后重试。

### 异步导出继承租户与认证上下文

- **背景**：`ExportCenterService.downloadAsync` 直接把查询物化提交到 `exportExecutor`，但 `TenantContext` 与
  Spring Security 的 `SecurityContextHolder` 都是线程局部变量，异步线程拿不到提交者的身份。于是异步导出会按
  默认租户/无主体执行：强隔离下可能导出错误租户数据，数据权限切面无主体时按「不限制」放行，形成越权导出。
- **实现**：提交时刻捕获 `SecurityContext` 认证快照与 `TenantContext.TenantScope`，在导出任务执行前恢复、
  `finally` 中还原工作线程原上下文。数据权限不直接传播 `DataScopeContext`，而是在导出线程内由切面基于传播后的
  主体重新解析，避免携带过期范围。
- **测试**：新增 `ExportContextPropagationTest`（3 例），覆盖跨线程继承租户/主体、任务结束后工作线程上下文清理、
  无提交者上下文时仍能完成导出。后端测试 577 → 580 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：仅改变异步导出的执行上下文，未新增/修改导出模板、请求参数或文件格式；同步导出与调用方线程上下文不受影响。

### XLSX 导入解压增加压缩炸弹边界

- **背景**：`XlsxDataReader.unzip` 对每个 ZIP entry 直接调用 `readAllBytes()`，注释误以为上传文件大小能约束
  解压后体积。高压缩比的几十 KB `bomb.xlsx` 可展开为数百 MB，在表头/行数校验之前就耗尽堆内存，
  造成单请求 OOM 与实例不可用；IP 限流无法阻止单次攻击。
- **实现**：解压改为分块有界读取，限制单个工作簿最多 200 个 ZIP entry、累计解压不超过 32 MB；
  超限统一抛 `IllegalArgumentException`，由现有导入链路转为 400。正常工作簿解析路径与共享字符串/
  多 Sheet 逻辑不变。
- **测试**：新增 `XlsxDataReaderSafetyTest`（3 例），覆盖单 entry 高压缩炸弹、多 entry 累计超限
  与正常内联字符串工作簿仍可解析。后端测试 574 → 577 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：阈值只约束解压后的 ZIP 载荷，不改变上传文件大小限制；确需更大工作簿时，应同步调整
  `MAX_UNCOMPRESSED_BYTES` 与导入行数上限，避免只放宽一侧。

### 会话无关改密补齐防爆破防护

- **背景**：`POST /api/auth/change-password` 是公开端点，以「用户名 + 原密码」完成身份认证，但
  `RateLimitFilter` 未覆盖该路径，`AuthService.changePassword` 的旧密码错误也不计入登录失败次数；
  攻击者可对已知账号无限在线猜解原密码，登录侧的 IP 限流与渐进式锁定被完全绕过。
- **实现**：改密端点加入独立 IP 限流键（10 次/60 秒，不与登录共用配额）；控制器传递客户端 IP/UA，
  旧密码错误复用 `recordLoginFailure` 累计失败并触发渐进式锁定。成功改密写入收窄到独立短事务，
  bcrypt 仍在事务外执行，避免失败计数随异常回滚。
- **测试**：新增 `AuthChangePasswordSecurityTest`（3 例）与 `RateLimitFilterChangePasswordTest`（2 例），
  覆盖错误密码累计失败、达到阈值锁定、成功改密写入、改密独立 429 限流及登录键不变。
  后端测试 569 → 574 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：未新增验证码字段，保持前端请求契约不变；防爆破由「独立 IP 限流 + 与登录同源的失败锁定」
  两层承担。用户不存在与原密码错误仍返回统一 `BAD_CREDENTIALS`，不泄露账号枚举信息。

### 强隔离无租户上下文时改为默认租户收紧

- **背景**：`TenantEnforcement.shouldEnforce` 在 `app.tenant.enforce=true` 但线程未设置 `TenantContext`
  时直接返回 false，定时任务、MQ 消费、异步线程或内部直调会绕过所有 `tenant_id` 过滤，形成静默全租户可见/可写；
  而同一批路径在写入侧又会把 `tenant_id` 写成 0，读写口径分裂。
- **实现**：无作用域且强隔离开启时不再放行：读取按 `defaultTenantId` 追加过滤，写入同一业务表也取该默认值；
  首次触发记录一次性 warn 日志，提示异步任务显式设置作用域。平台共享维表与 `@TenantIgnorable` 旁路仍豁免并写平台租户 0；
  隔离关闭时行为不变，`currentTenantId()` 在无作用域的关闭场景仍严格抛异常。
- **测试**：新增 `TenantEnforcementTest`（5 例），覆盖隔离关闭、无作用域收紧、显式作用域、
  平台维表豁免与 bypass 豁免。后端测试 564 → 569 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：该策略仅在显式开启 `app.tenant.enforce=true` 时生效；异步任务若需跨租户处理，应显式
  `TenantContext.runWith(...)` 或在平台管理员作用域下使用 `@TenantIgnorable`，否则只能看到默认租户数据。

### 全局异常映射补齐 415/406

- **背景**：`GlobalExceptionHandler` 已覆盖参数校验、请求体格式、文件上传与参数类型不匹配等调用方错误，
  但 `HttpMediaTypeNotSupportedException`（`Content-Type` 不匹配）与 `HttpMediaTypeNotAcceptableException`
  （`Accept` 不可满足）仍落到兜底 handler，被记为 500「系统内部错误」，污染服务端错误率并掩盖真实故障。
- **实现**：新增两个 `@ExceptionHandler`，分别返回 HTTP 415 + `COMMON_415`、HTTP 406 + `COMMON_406`，
  文案为「不支持的媒体类型，请检查 Content-Type」「无法生成可接受的响应内容，请检查 Accept」；
  保持统一 `Result` 包络与中文文案，仅记录 warn 日志，不回传异常细节。
- **测试**：新增 `GlobalExceptionHandlerTest`（4 例），覆盖 415/406 映射及既有 400/500 行为不回归。
  后端测试 560 → 564 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：仅改变调用方媒体类型错误的响应语义与错误码，未新增/修改 HTTP 端点、请求参数或成功响应字段。

### 租户请求头覆盖收敛为平台管理员专用

- **背景**：`TenantInterceptor` 先按 `X-Tenant-Id` 解析作用域、后计算平台管理员标记，
  `TenantResolver` 又无条件让请求头优先于 JWT `tid`。普通租户用户只要附加任意 `X-Tenant-Id`，
  就能把执行作用域切到别的租户；在 `app.tenant.enforce=true` 时会造成跨租户读写越权。
- **实现**：`TenantResolver.resolveTenantId` 增加显式 `allowHeaderOverride` 标记，三参重载默认忽略请求头；
  `TenantInterceptor` 先按角色判定平台管理员，仅平台管理员可让请求头覆盖 JWT 租户声明。
  非管理员的覆盖尝试记录告警日志，不泄露请求头原始值；默认租户与关闭隔离语义不变。
- **测试**：新增 `TenantResolverTest`（5 例）与 `TenantInterceptorTest`（3 例），覆盖普通用户头被忽略、
  管理员头覆盖、非法头回落 Claim、隔离关闭回落默认租户、无主体匿名请求回落默认租户。
  后端测试 552 → 560 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：平台管理员保留既有的显式跨租户能力；普通用户的租户身份始终以已签名 Token Claim 为准，
  定时任务与异步线程仍按既有约定显式设置 `TenantContext`。

### OAuth2 自省端点畸形 Basic 头改为 401

- **背景**：`/oauth2/introspect` 是匿名可达的公开端点，由控制器内部校验调用方。Basic 分支直接调用
  `Base64.getDecoder().decode(...)`，畸形 Base64（如 `Authorization: Basic !!!`）会抛
  `IllegalArgumentException` 穿透为 500；`/oauth2/token` 同类输入已按 `invalid_client` 处理，两个公开端点口径不一致。
- **实现**：`OAuth2IntrospectionEndpoint.callerAuthorized` 捕获 Base64 解码异常并返回未认证，
  外层统一返回 HTTP 401 + `{"error":"invalid_client"}`；缺少凭据、无冒号、凭证错误仍沿用同一响应，
  不泄露具体失败原因。
- **测试**：新增 `OAuth2IntrospectionEndpointTest`（9 例），覆盖畸形 Base64、无冒号 Basic、错误凭证、
  缺失头、合法 Basic/Bearer 调用方、非法 Bearer、空 token 与被自省 token 无效等路径。
  后端测试 543 → 552 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：本次只修调用方鉴权的异常穿透；令牌自省失败仍按 RFC 7662 返回 200 + `active=false`，
  `/oauth2/token` 畸形 Basic 头仍保持既有 400 `invalid_client` 口径。

### OAuth2 password 授权补齐锁定到期语义

- **背景**：此前已让交互式登录通过 `LockoutRules.isLocked` 区分到期临时锁与人工长期锁，但
  `OAuth2UserAuthenticator` 仍用裸 `"LOCKED".equals(user.status())` 判断。账号被渐进式锁定后，
  `lockedUntil` 到期走前端登录可成功，走 `grant_type=password` 仍被拒，同一账号两条认证入口口径分裂。
- **实现**：OAuth2 password 路径改用 `LockoutRules.isLocked(status, lockedUntil, now)`，到期临时锁放行；
  `DISABLED` 与无到期时间的 `LOCKED` 仍拒绝，错误码/文案保持不变。
- **测试**：新增 `OAuth2UserAuthenticatorTest`（4 例），覆盖到期临时锁放行、人工长期锁/未来临时锁/
  DISABLED 拒绝。后端测试 539 → 543 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：OAuth2 路径仍不触发登录失败计数与审计，这是既有设计；本次仅对齐锁定状态判定，不改令牌契约。

### 告警 severity 筛选与汇总口径统一

- **背景**：`AlertInboxRules` 对 severity 存在三套口径：查询值 `normalizeSeverity` 做
  trim + 小写 + 32 字符截断；`filter` 却拿归一后的查询值与条目原始 `getSeverity()` 做
  `equalsIgnoreCase`；`summarize` 又只做 trim + 小写、不截断。于是汇总里可见的桶
  （`" critical "` 或超长自定义值）点击筛选恒为空，出现「汇总可见、筛选无结果」的排障误导。
- **实现**：抽出共用纯函数 `normalizeEntrySeverity`（trim + 小写 + 截断），`normalizeSeverity` 委托它；
  `filter` 比较条目归一值，`summarize` 的桶键也复用它，空值仍归 `UNKNOWN_SEVERITY`。
- **测试**：`AlertInboxRulesTest` 新增 2 例，覆盖条目值带首尾空格与超过 32 字符的自定义 severity，
  同时验证筛选命中与汇总桶键一致。后端测试 537 → 539 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：标准短 severity（critical/warning/info）行为不变；超长自定义值现在按截断后的桶键筛选，
  与汇总展示一致。

### XLSX 导出净化 XML 非法控制字符

- **背景**：`XlsxDataExporter.xmlEscape` 只处理 `& < > "`，C0 控制字符原样写入 `inlineStr` 文本节点。
  XML 1.0 仅允许 `\t \n \r` 与 `\u0020` 以上字符；任一导出字段含 `\u0001`、`\u000B`、`\u001F` 等，
  生成的 `sheetN.xml` 即非法，Excel/WPS 会判定整个工作簿损坏并拒绝打开。CSV 路径已有公式注入防护，
  XLSX 这条序列化路径此前无对应净化。
- **实现**：`xmlEscape` 的 `default` 分支丢弃除 Tab/LF/CR 外的所有 `c < 0x20` 字符，转义与合法文本
  逻辑保持不变；单表 `export` 与多 Sheet `exportWorkbook` 共用该函数，同步受益。
- **测试**：新增 `XlsxDataExporterTest`（2 例），用 JDK `DocumentBuilder` 解析 ZIP 内全部 XML/rels part，
  断言含控制字符的字段不再产生非法 XML、合法空白与实体转义仍保留；后端测试 535 → 537 例。
- **验证**：前端 158 例、门禁 56/56、Lint 与 Vite 生产构建均通过。
- **注意**：净化只针对 XML 1.0 非法 C0 字符，不改变业务文本语义；换行/制表符按原样保留（由
  `xml:space="preserve"` 承载）。

### 告警 Webhook 令牌改用恒定时间比较

- **背景**：`AlertWebhookController.webhook` 是公开匿名端点，`X-Alert-Token` 是唯一鉴权凭证，但令牌校验用
  `expected.equals(token)`。`String.equals` 遇首个不同字节即短路，响应时间随匹配前缀长度变化，
  对匿名可达端点构成时序侧信道。仓库已有单一事实来源 `ConstantTime.equals`（TokenCodec、
  WebhookSignatureRules、UnsubscribeTokenRules 均已使用），此处是遗漏。
- **实现**：改为 `ConstantTime.equals(expected, token)`，令牌缺失/空白的 fail-closed 分支保持不变。
- **测试**：新增 `AlertWebhookControllerTest` 4 例，覆盖令牌匹配 202、错误/空令牌 401 且服务不被调用、
  空配置 503；新增静态门禁 `test_token_comparison.py`（3 例），禁止生产 Java 直接
  `.equals(token|secret|signature)`。后端测试 531 → 535 例，门禁 53 → 56 例。
- **验证**：前端 158 例、Lint 与 Vite 生产构建均通过。
- **注意**：仅改变比较算法，不改变鉴权结果与错误码；网络隔离/网关加固仍需保留。

### 权限门禁仅从生产源码采集权限码

- **背景**：`check-permission.py` 的 `java_permission_codes()` 用 `walk_files(BACKEND_ROOT, (".java",))`
  扫描全部 Java 文件，没有排除 `src/test`。测试夹具中若出现 `hasAuthority("system:xxx:yyy")`，就会被当作
  后端已登记接口，使 P1「菜单权限码必须在 Java 侧登记」门禁假通过，与门禁自身的证据标准相悖。
- **实现**：抽出 `PERMISSION_RE` 与 `permission_codes_from_text`，新增 `is_production_java` 只放行
  `src/main/java` 下的源码；`java_permission_codes()` 仅合并生产源码提取结果。
- **测试**：新增 `test_check_permission.py`（3 例），覆盖双引号权限码提取、生产/测试/资源路径过滤、
  真实仓库扫描非为空；门禁 50 → 53 例。
- **验证**：后端 531 例、前端 158 例、Lint 与 Vite 生产构建均通过，`check-permission EXIT=0`。
- **注意**：该修复只收紧证据来源；若确有仅测试夹具声明的权限码，现在会正确报 P1 orphan 并要求补生产接口或登记豁免。

### 脱敏策略中心 fail-open 与租户默认策略修复

- **背景**：策略已声明 `shouldMask=true` 但 `decideType` 因未知/空类型回落 `NONE` 时，
  `MaskStrategyResolver` 直接调用 `SensitiveMasker.mask(value, NONE)` 原样返回明文；同时
  `resolve` 只查当前租户的策略，租户 0 的平台默认策略对业务租户完全不生效，文档中的
  「平台默认 + 租户覆盖」从未实现。
- **实现**：新增 `MaskStrategyRules.selectStrategyWithTenantDefault`，合并平台与租户策略、优先级高者胜，
  同优先级租户策略胜出；解析器按该规则命中，判定脱敏但类型无效时先取调用方 `fallbackType`，
  仍为 `NONE` 则走 `SensitiveMasker.genericMask`，杜绝明文出口。角色豁免分支保持不变。
- **测试**：补齐仓库此前零覆盖的脱敏策略中心：`MaskStrategyRulesTest` 4 例 + `MaskStrategyResolverTest`
  5 例，覆盖平台默认继承、租户同优先级覆盖、非法类型兜底、通用掩码兜底与角色豁免。
  后端测试 522 → 531 例。
- **验证**：前端 158 例、门禁 50/50、Lint 与 Vite 生产构建均通过。
- **注意**：租户 0 的策略现在会下沉到所有业务租户，若此前刻意配置过租户 0 策略需确认其影响范围；
  仅改变命中与兜底口径，不改动 `sys_mask_strategy` 存储结构与管理 API。

### 列权限脱敏 fail-open 修复

- **背景**：列权限存在两条脱敏路径。`ColumnPermissionApplier` 已用通用掩码兜底 `null/NONE`，但
  `UserService.applyColumnMask` 仍调用 `SensitiveMasker.mask(value, type)`，类型为空时原样返回；
  记录重建失败时 `applyRecord` 记 WARN 后返回原对象，字段读取/写入失败也只是跳过。开启
  `column-permission.enforce` 后，这些场景都会把受控字段明文直接返回。
- **实现**：`ColumnPermissionApplier.maskValue` 提升为统一公开入口（null/NONE 走 `genericMask`），
  `UserService.applyColumnMask` 改为复用该入口；`applyRecord` 改用 record 组件类型数组定位规范构造器，
  重建/读取/写入失败统一抛 `IllegalStateException`，以 fail-closed 口径拒绝返回未脱敏数据。
- **测试**：补齐文档声称存在但仓库缺失的 `ColumnPermissionApplierTest`（3 例），覆盖通用掩码兜底、
  record 重建脱敏副本、紧凑构造器拒绝掩码值时不得回落明文。后端测试 519 → 522 例。
- **验证**：前端 158 例、门禁 50/50、Lint 与 Vite 生产构建均通过。
- **注意**：开关关闭时行为不变；开启后若字段读写或 record 重建失败将直接抛异常（500），
  这是为避免明文泄漏而有意选择的失败策略。

### 生产代码大小写归一全面锁定 Locale.ROOT

- **背景**：上一轮规则层修复后，门禁仍只扫 `/rule/` 与 `/rules/`，生产代码另有 33 处无参
  `toUpperCase()` / `toLowerCase()`。`tr-TR` 下 `MINUTES`、`API_CALL`、`INACTIVE`、`ADMIN123`、
  `INITIATOR`、`tinyint` 等标识符会被错误映射，造成定时任务解析失败、报表静默导出错误类型、
  已禁用配置被当作启用、弱口令绕过与 DDL 类型识别失败。
- **实现**：将全部 `src/main/java` 中的 33 处调用改为 `Locale.ROOT`，覆盖任务、报表导出、系统配置、
  登录限制、密码策略、API 资源、个人中心、数据源、代码生成/AI 脚手架与工作流适配层；保留原有 trim、
  白名单、回退与容错逻辑不变。
- **测试**：新增 4 例 tr-TR 回归测试（任务枚举、报表类型、配置停用态、弱口令）；
  `test_rule_locale_security.py` 从规则包扩展为扫描全部生产源码并排除 `src/test`，新增 1 例路径筛选断言。
  后端测试 515 → 519 例，门禁 49 → 50 例。
- **验证**：前端 158 例、Lint 与 Vite 生产构建均通过。
- **注意**：只固定大小写映射语义，不改变业务白名单、默认值与回退策略；测试源码不纳入静态门禁。

### 审计摘要补齐凭证别名与银行卡脱敏

- **背景**：`SensitiveMasker.CREDENTIAL_KEYS` 原来只覆盖 `password/token/secret/authorization` 等精确键名，
  `apiKey`、`secretKey`、`idToken`、`sessionId`、`cookie`、`previewToken` 等常见凭证字段会原样写入审计摘要；
  类里已定义的 `BANK_CARD` 模式也从未被 `maskSummary()` 调用。审计落库与查询返回都只经过 `maskSummary()`，
  持有审计查询权限的人可直接读回这些敏感值。
- **实现**：扩展凭证键正则（兼容 snake/kebab/camel，长键优先）覆盖 `api[_-]?key`、`x-api-key`、
  `access[_-]?key`、`secret[_-]?key`、`id[_-]?token`、`session[_-]?id`、`cookie`、`preview[_-]?token` 等；
  `maskSummary()` 在身份证之后追加银行卡号替换，复用 `maskBankCard` 的「保留后 4 位、等长星号」口径，
  避免 18 位身份证被二次处理。
- **测试**：`SensitiveMaskerTest` 新增 3 例，覆盖九类凭证别名、16 位银行卡号脱敏与幂等、
  已掩码身份证不被当作卡号二次处理。后端测试 512 → 515 例。
- **验证**：前端 158 例、门禁 49/49、Lint 与 Vite 生产构建均通过。
- **注意**：银行卡规则沿用既有 12~19 位、前后非数字的形态约束，仍可能把同形态订单号一并掩码；
  本次只扩大脱敏覆盖面，不改变存储层原文与 `SensitiveType` 分派契约。

### 规则层枚举归一全面锁定 Locale.ROOT

- **背景**：此前只修复了 `ChannelNormalizeRules`，但规则层仍有 18 处无参 `toUpperCase()` / `toLowerCase()`
  用于枚举或状态码归一。JVM 默认 `tr-TR` 时，`i` 会变成带点 `İ`，导致 `INFO`、`DISK_USAGE`、
  `PUBLISHED`、`PROCESSING`、`INITIATOR`、`RATIO` 等合法值静默解析失败；告警 severity 汇总还会被拆成
  不同桶。
- **实现**：在告警规则、CMS 状态、工作流审批校验、通知/短信日志、幂等状态与租户编码派生等
  9 个生产类中统一改为 `toUpperCase(Locale.ROOT)` / `toLowerCase(Locale.ROOT)`，保留 trim、白名单、
  `valueOf` 与容错 posture 不变。
- **测试**：新增 7 例 tr-TR 回归测试（告警解析/收件箱归一、幂等状态、CMS 状态、日志与租户编码、
  工作流审批校验），新增静态门禁 `test_rule_locale_security.py`（3 例）扫描规则包禁止无参大小写调用。
  后端测试 505 → 512 例，门禁 46 → 49 例。
- **验证**：前端 158 例、Lint 与 Vite 生产构建均通过。
- **注意**：只固定大小写映射语义，不改变状态白名单、枚举集合与容错行为；非规则层的无参调用不在本次范围。

### OAuth2 授权码并发兑换防双花

- **背景**：`OAuth2AuthorizationCodeService.consume` 原先用 `usedJtis.contains(jti)` 前置校验，
  全部校验通过后再 `add(jti)`。两个并发请求可同时通过 contains 检查并各自签发 access token，
  授权码「一次性」在竞态下失效。
- **实现**：新增按 `jti` 的 `ConcurrentHashMap` 独占锁，把「未使用检查 → 客户端/回调/PKCE 校验 →
  标记已使用 → 构造上下文」整体放在同一临界区；非法请求仍不标记已使用，可重试至过期。
  锁与 `usedJtis` 同生命周期，不提前移除，避免等待线程与后到线程拿到不同锁对象。
- **测试**：新增 `OAuth2AuthorizationCodeServiceTest`（3 例），覆盖顺序重放拒绝、4 线程栅栏并发兑换
  仅 1 次成功、非法 client 不消耗授权码。后端测试 502 → 505 例。
- **验证**：前端 158 例、门禁 46/46、Lint 与 Vite 生产构建均通过。
- **注意**：该修复为单进程内存态防护；多实例部署仍需共享 Store 或粘性会话才能真正保证跨节点一次性。

### WebP 上传魔数校验补齐 WEBP fourcc

- **背景**：`FileValidator.verifyContent("webp")` 与 `ProfileController.validateImageContent` 只检查前 4 字节
  `RIFF`。RIFF 是容器格式，WAV/AVI 同样以此开头，把非图片文件改名为 `.webp` 即可通过「魔数二次校验」，
  与类注释「杜绝改扩展名伪装」相悖。现有单测还把 `RIFFxxxx` 固化为合法 WebP。
- **实现**：两处都改为读取 12 字节，校验偏移 8~11 为 `WEBP` fourcc；`FileValidator` 对 WebP 要求至少
  12 字节，头像上传同步判定读取长度。非 WebP 类型仍保持原有 8 字节头与放行口径。
- **测试**：更新 `FileValidatorTest` 合法头为 `RIFFxxxxWEBP`，新增 WAV fourcc（`RIFFxxxxWAVE`）与
  截断头（`RIFFxxxxWEB`）拒绝断言；新增静态门禁 `test_file_upload_security.py`（3 例），扫描生产 Java
  源码，禁止只校验 RIFF 前缀而不读 `header[11] == 'P'`。门禁 43 → 46 例。
- **验证**：后端 502 例、前端 158 例、Lint 与 Vite 生产构建均通过。
- **注意**：真实 WebP 文件头均为 `RIFF....WEBP`，合法上传不受影响；仅收紧 webp 扩展名，不扩大白名单。

### 修复渐进式锁定到期后永久锁账号

- **背景**：`AuthService.isLocked` 原为 `"LOCKED".equals(status) || lockedUntil.isAfter(now)`。
  `handleLoginFailure` 达到阈值时会同时把 `sys_user.status` 写成 `LOCKED` 并设置 `lockedUntil`，
  但没有任何逻辑在临时锁到期后把状态改回 `ACTIVE`；由于 status 分支短路，到期时间被永远忽略，
  用户 15 分钟后仍被判定锁定，只能人工改库恢复。`changePassword` / `forgotPassword` 还各自用
  status-only 判断，口径与登录分叉。
- **实现**：新增纯函数 `LockoutRules.isLocked(status, lockedUntil, now)`：带到期时间的临时锁到期即放行，
  `status=LOCKED` 且无到期时间的人工长期锁仍持续阻断；`AuthService` 登录/改密/忘记密码统一走该函数。
  登录成功时 `resetLoginFailure` 除清空失败计数与到期时间外，把状态归一回 `ACTIVE`。
- **测试**：`LockoutRulesTest` 新增 3 例（到期/未到期/边界、人工锁、ACTIVE+未来到期），
  新增 `AuthServiceLockoutTest` 2 例（成功登录两个分支均落库 `ACTIVE`、服务层调用到期感知判定）；
  后端测试 497 → 502 例。
- **验证**：前端 158 例、门禁 43/43、Lint 与 Vite 生产构建均通过。
- **注意**：人工长期锁（`LOCKED` 且 `lockedUntil=null`）行为不变；临时锁到期后首次密码校验通过即清除
  残留状态，失败重试会按当前失败次数重新进入渐进式锁定。

### 通知渠道归一锁定 Locale.ROOT

- **背景**：`ChannelNormalizeRules.normalizeChannel` 用平台默认 Locale 的 `toUpperCase()` 匹配
  `Channel` 枚举。JVM 默认 `tr-TR` 时，`in_app` / `dingtalk` 会被转成带点大写 `İ` 的
  `İN_APP` / `DİNGTALK`，与枚举名永不相等，通知记录/模板按渠道筛选会静默变成未过滤。
  同仓库其他规则类已统一使用 `Locale.ROOT`，此处是口径遗漏。
- **实现**：改为 `channel.trim().toUpperCase(Locale.ROOT)`，与 `NotificationPreferenceRules` 等规则一致；
  委托方 `NotificationTemplateRules` / `NotificationRecordRules` 零改动。
- **测试**：新增 `ChannelNormalizeRulesTest`（3 例），覆盖全渠道大小写不敏感归一、`tr-TR` 下
  `in_app`/`dingtalk` 正确归一、空白与未知值返回 null；测试结束恢复原默认 Locale。
  后端测试 494 → 497 例。
- **验证**：前端 158 例、门禁 43/43、Lint 与 Vite 生产构建均通过。
- **注意**：该修复只影响大小写转换的 Locale 语义，不改变渠道白名单、委托关系与筛选 API 契约。

### OAuth2 redirect_uri 支持 IPv6 回环地址

- **背景**：`OpenApiClientRules.isValidRedirectUri` 的注释声明 http 允许 `localhost / 127.0.0.1 / [::1]`，
  但剥离端口时用 `host.indexOf(':')` 命中了方括号内的第一个冒号，把 `[::1]` 截成 `[`，导致文档允许的
  地址永远校验失败；错误文案也漏写了 `[::1]`。该类此前没有单测。
- **实现**：重写 authority 解析：先按 `/ ? #` 截取 authority，拒绝 userinfo；对方括号包裹的 IPv6
  先取完整 `[::1]`，再仅对 `]` 后的尾部做端口校验；普通主机继续剥离端口。新增端口范围校验（1~65535）
  并允许 `localhost` 大小写不敏感；错误文案补全 `[::1]`。
- **测试**：新增 `OpenApiClientRulesTest`（4 例），覆盖 https/回环 http/IPv6 回环放行、
  `[::1]@evil.com`、畸形 IPv6、非法端口与 `https://` 拒绝，以及白名单精确匹配与存量兼容。
  后端测试 490 → 494 例。
- **验证**：前端 158 例、门禁 43/43、Lint 与 Vite 生产构建均通过。
- **注意**：该修复只放宽文档已声明的 IPv6 本地回环场景；非回环 http、userinfo 与畸形端口仍被拒绝。

### 企业微信机器人签名补齐 URL 编码

- **背景**：`RobotSigningRules` 的共享原语输出标准 base64（可能含 `+ / =`），钉钉分支已做 URL 编码，
  企业微信分支却把原始 base64 直接拼进 `sign` query 参数。裸 `+` 在接收方按表单语义会被解码为空格，
  32 字节摘要出现 `+` 的概率约 50%，表现为企业微信机器人「偶发收不到通知」；类注释与适配器文档也误写为
  「原始 base64」。
- **实现**：`signWecom` 与 `signDingtalk` 统一走 `querySign`，即 `URLEncoder.encode(base64, UTF-8)`；
  同步更正 `RobotSigningRules` 与 `WecomRobotAdapter` 文档。共享 HMAC 原语 `sign()` 仍返回原始 base64，
  便于密码学层校验。
- **测试**：新增 `RobotSigningRulesTest`（5 例），使用固定包含 `+ / =` 的摘要，锁定原始 base64、
  两平台编码一致性、企业微信 URL 只含 `%2B/%2F/%3D`、无 query 基址拼接与空密钥拒绝。
  定向 5 例全过，后端测试 485 → 490 例。
- **验证**：前端 158 例、门禁 43/43、Lint 与 Vite 生产构建均通过。
- **注意**：这是发送侧编码修复，接收方仍按标准 base64 验签；不引入 `sha256=` 前缀，也不改变钉钉链路行为。

### API 契约门禁升级为方法级比对

- **背景**：`check-api-contract.py` 的后端路由键已是 `(METHOD, path)`，但 `main()` 用
  `{path for _, path in be}` 降维成路径集合，前端也只收集 URL。因此前端把 POST 写成 GET（或反向）
  时，只要路径存在，`frontend_only` 仍为 0，`--strict` 也放行，问题只在运行时 405 暴露。
- **实现**：新增 `frontend_calls()`，解析 `request/requestRaw` 对象字面量（支持跨行与嵌套花括号）、
  axios sugar（`.post('/api/...')`）与本地 POST helper；按 `(method, path)` 与后端路由比对，
  新增 `method_mismatch` 报告并纳入 `--strict` 阻断。无法解析方法的调用不进入方法级判定，
  仍由原有路径口径兜底，避免误报。
- **测试**：`test_check_api_contract.py` 新增 6 例，覆盖嵌套对象/模板 URL、axios sugar、本地 helper、
  注释与缺方法忽略、尾斜杠拼接、真实仓库方法级差异为 0；门禁 37 → 43 例全过。
- **验证**：真实仓库方法级调用 353 条、未识别方法 0 条、`frontend_only 0`、`method_mismatch 0`；
  后端 485 例、前端 158 例、Lint 与 Vite 生产构建均通过。
- **注意**：`backend_only` 仍为信息性；类级 `@RequestMapping` 使用常量而非字符串字面量的端点仍在后端
  扫描盲区，只会形成 backend_only，不会造成方法级误报。

### 操作日志游标降级复用摘要结果

- **背景**：`OperationLogView.loadOffsetPage()` 首屏并行请求分页与统计摘要；分页命中后端
  「偏移过大，请改用游标分页」护栏时，转入 `loadKeysetPage()` 前提前 `return`，首屏已结算的摘要被丢弃，
  而 `loadKeysetPage()` 又独立请求一次摘要。一次降级产生两次摘要查询；若第二次失败，页面会出现
  「有日志、无摘要」甚至误报加载失败。
- **实现**：新增纯函数 `settlePageWithSummary(pagePromise, fetchSummary, prefetchedSummaryResult)`，
  已结算摘要为 `fulfilled` 时直接复用且不再调用摘要工厂；无预取或预取失败时保持在游标模式重试一次的
  原有语义。两个加载函数统一走该编排，降级路径把首屏结果传入游标加载。
- **测试**：新增 `src/utils/tests/auditLogSummary.test.js`（4 例），覆盖正常并行结算、成功预取复用、
  失败预取重试、分页失败不阻断摘要；前端测试 154 → 158 例全过。
- **验证**：后端 485 例、门禁 37/37、Lint 与 Vite 生产构建均通过。
- **注意**：仅复用已成功的预取结果；预取失败仍重试一次，避免改变既有失败恢复语义。分页/摘要请求参数
  与后端契约不变。

### 前端下载通道收敛与门禁补强

- **背景**：`CodegenView.onDownload` 与 `ReportPanel.download` 仍各自手写
  「Blob 包装 → JSON 错误解析 → createObjectURL → 点击链接 → revoke」流程。CodegenView 缺空响应/空内容
  拦截且文件名硬编码，ReportPanel 重复实现了 `utils/download` 已有逻辑；导出门禁也认不出 `onDownload`
  和箭头函数，更管不到视图内的 `URL.createObjectURL`。
- **实现**：两处统一改用 `saveBlobFromResponse`，按返回值决定是否提示成功；CodegenView 删除本地
  `parseErrMsg`，ReportPanel 保留 `parseFileName` 仅用于成功文案。后端 codegen 下载端点本身已下发
  `filename*=UTF-8''codegen-<table>.zip`，因此回退文件名与既有用户可见行为一致。
- **测试**：新增 `src/utils/tests/download.test.js`（10 例），覆盖文件名解析优先级/解码兜底、
  `saveBlob` 对象 URL 生命周期，以及 `saveBlobFromResponse` 的空响应、空内容、JSON 错误、非 JSON 错误、
  正常文件和非 Blob 响应；门禁新增 4 例，扩展 `onDownload*`/箭头函数识别并禁止视图/组件直接
  `URL.createObjectURL`。
- **验证**：前端 154 例、后端 485 例、门禁 37/37、Lint 与 Vite 生产构建均通过。
- **注意**：ReportPanel 的空响应/空内容错误文案统一为工具口径「导出失败」/「导出失败：内容为空」；
  HTTP/网络异常仍由调用方 catch 与拦截器统一提示。

### 生产外部密钥缺失 fail-fast 守卫

- **背景**：`JwtProperties.resolveSigningKey()` 与 `RsaKeyProvider` 在密钥未配置时只告警并生成
  仅当前进程有效的临时密钥，适合开发/测试。生产若漏配 `JWT_SECRET` 或
  `APP_OAUTH2_PRIVATE_KEY`，服务仍会正常启动，但重启后管理员会话全部失效、OAuth2 JWKS 的 kid
  变化导致客户端令牌无法跨重启校验，问题只在重启后暴露。
- **实现**：新增 `@Profile("prod")` 的 `ProductionSecretsGuard`（`ApplicationRunner`），启动期校验
  `app.security.jwt-secret` 与 `app.security.oauth2.private-key` 非空，缺失即 `IllegalStateException`；
  `application-prod.yml` 显式开启，并提供 `app.security.secrets.guard.enabled=false` 逃生开关。
  错误信息只列环境变量名与配置键，不输出任何密钥内容。
- **测试**：新增 `ProductionSecretsGuardTest`（8 例），覆盖双密钥齐全、单项/全部缺失、空白视作缺失、
  逃生开关、默认启用以及 prod profile / ApplicationRunner 契约；定向测试 19 例全过。
- **验证**：后端全量 485 例、前端 144 例、门禁 33/33、Lint 与 Vite 生产构建均通过。
- **注意**：生产部署必须注入 `JWT_SECRET` 与 `APP_OAUTH2_PRIVATE_KEY`，否则拒绝启动；临时关闭守卫
  仅用于过渡排障，不推荐长期关闭。该修复不改变 JWT/OAuth2 令牌格式与接口契约。

### 健康探针失败暴露 i18n key 修复

- **背景**：i18n 引擎已移除（`src/utils/connectivity.js:63` 与验证手册 3.7 均已确认），但
  `src/api/health.js:29/39` 仍返回 `'health.format'`、`'health.unreachable'` 两个 i18n key，
  而 `HealthView.vue:42/70` 直接把 `error` 作为 `el-alert` 标题展示。后端宕机或 Vite 代理未转发
  `/livez`、`/readyz` 时，用户看到的正是最需要诊断信息的故障场景下的一串无意义字面量。
- **实现**：两处错误改为可直接展示的中文诊断（含 HTTP 状态码 / 原始网络错误），JSDoc 同步声明
  `error` 是可读文案而非 i18n key；视图零改动，原有 `|| '探针不可达'` 兜底保持兼容。
- **测试**：新增 `src/api/tests/health.test.js`（4 例），锁定 `/livez`、`/readyz` 路径、
  `validateStatus` 全放行（503 DOWN 是合法业务态）、格式异常与网络失败的可读文案；
  前端测试 140 → 144 例全过。

### 游标分页回退后可再次前进（含单测补齐）

- **背景**：`src/utils/keyset.js:93-101` 的 `goPrev` 注释称「cursors 保留以便再次前进」，但实际只回退
  index 并清空 `nextCursor`；`canGoNext` 仅判断 `nextCursor`，`goNext` 也只压入 `nextCursor`，
  页栈中已有的 `cursors[index+1]` 从未用于前进。因此 `OperationLogView` 用户在第 3 页点「上一页」后，
  若回看重载失败（`:424` 把 nextCursor 置空），「下一页」按钮永久禁用，深翻页回看后无法恢复。
  模块头注释声称「被离线单测覆盖」，仓库实际没有 keyset 测试文件。
- **实现**：`canGoNext` 与 `goNext` 改为「本页 `nextCursor` 优先，否则用页栈保留的更深层游标」，
  新游标仍会覆盖旧值；视图与 API 零改动。
- **测试**：新增 `src/utils/tests/keyset.test.js`（10 例），覆盖 OFFSET 阈值切换、护栏错误识别、
  栈归一容错、多层前进、回退后再前进、回看失败后恢复、新游标优先等；前端测试 130 → 140 例全过。
- **验证**：门禁 33 例与后端 477 例均通过，详见提交说明。

### 报表导出失败不再抹掉已加载报表

- **背景**：`ReportPanel.vue:338-379` 的 `download()` 在四类失败分支（无文件内容、空内容、
  JSON 业务错误、异常）都写入页面主错误状态 `error.value`；而模板 `v-if="error"` 会用「错误提示 +
  重试按钮」替换整个报表正文。导出只是旁路操作，失败却会让用户丢失已加载的统计图表与明细，
  必须点「重试」重新查询才能恢复。该组件被 JOB_EXEC / LOGIN / API_CALL 三个报表页复用。
- **实现**：四处 `error.value = ...` 改为 `ElMessage.error(...)`；导出成功提示、主加载流程与 API 契约不变。
- **防回归**：新增 `scripts/tests/test_frontend_export_consistency.py`（4 例），扫描所有 `.vue` 的
  `download`/`onExport*`/`export*` 函数体，禁止写入 `error.value`；门禁单测现 33 例。
- **验证**：门禁单测 33/33 通过；后端 477 例、前端 130 例与 Vite 构建见提交说明。

### 前端 CSV 导出补齐公式注入防护（CWE-1236）

- **背景**：后端 `CsvExporter.neutralizeFormula` 已对 `= + - @`、Tab、CR 开头的单元格前置单引号，
  并在 CHANGELOG 中明确为统一防护口径；但前端 `src/utils/csv.js:17-24` 的 `escapeCsvField`
  只做 RFC 4180 转义。各列表页「导出当前页」使用前端通道，导出内容含用户可控字段
  （如任务名、限制原因），Excel / WPS 打开即可能执行 `=HYPERLINK` 等公式。
- **实现**：新增纯函数 `neutralizeFormula(value)`，逐字移植后端逻辑（危险首字符前置 `'`，
  `-5`/`+3.14` 这类合法数值例外），`escapeCsvField` 改为「先中和、再按 RFC 4180 加引号」，
  顺序与后端一致；各视图零改动。
- **测试**：新增 `src/utils/tests/csv.test.js`（8 例），覆盖六类危险首字符、经典 `HYPERLINK` 载荷、
  数值例外、首字符判定、CR 前缀的引号包裹、`toCsv` 端到端与 BOM；前端测试 122 → 130 例全过。
- **注意**：单个小数点（如 `-.`）按后端 `isPlainNumber` 口径视为数值候选而不中和，保持两端导出结果一致。

### 修复 JOB_EXEC 状态下钻返回未过滤序列

- **背景**：`ReportPanel.vue:432-435` 的状态饼图允许 `JOB_EXEC` 点击发起 `STATUS` 维度下钻，标题为
  「状态「成功/失败」趋势」；但 `ReportDrillRules.dimensionApplies` 此前只放行操作日志视角，
  导致 `parentCondition` 中已有的 `sys_job_log.status` 专用谓词不可达，实际返回整窗未过滤序列。
  图表宣称按状态下钻、数据却未过滤，属误导性结果（此前章节曾把该不可达分支记为「按设计退化」，本批更正）。
- **实现**：`dimensionApplies` 将 `STATUS` 从 `MODULE/REQUEST_PATH` 组合中拆出，增加 `JOB_EXEC`；
  `DrillDimension` 文档同步说明 STATUS 的双表语义（操作日志按 `success`，定时任务按 `sys_job_log.status`）。
  `ReportService` 的 JOB_EXEC 基础条件本就基于 `SYS_JOB_LOG`，无跨表风险。
- **测试**：`ReportDrillRulesTest` 将原「退化为不下钻」断言改为校验 `status = ?` 与 `SUCCESS`/`FAILED`
  参数绑定，并补充适用性断言；10/10 通过。
- **验证**：后端全量 477 例、前端 122 例、门禁 29 例与 Vite 构建见提交说明。

### 开放平台令牌自测失败零反馈修复

- **背景**：`issueClientToken` 走 `requestRaw` 且设置 `skipAuthErrorHandling: true`（401 `invalid_client`
  是业务校验失败，不应清理管理员登录态或跳登录）。但 `rawAxios` 错误拦截器在这种情况下直接
  `Promise.reject`，不经过 `handleHttpError` 的 `ElMessage.error`；`OpenApiClientView.onIssueToken`
  的 catch 为空，且注释误称「handleHttpError 已统一提示」。结果是输错密钥后按钮停转、页面零反馈，
  用户无法区分认证失败与无响应。
- **实现**：
  - `src/api/openApiClient.js` 新增纯函数 `resolveOAuthErrorMessage(error)`，按
    `error_description → message → error → Error.message → 兜底文案` 解析后端 OAuth2 错误包络；
  - `OpenApiClientView.onIssueToken` 的 catch 改为 `ElMessage.error(resolveOAuthErrorMessage(e))`，
    并修正误导性注释；保留 `skipAuthErrorHandling` 与 `http.js` 不变。
  - 新增 `src/api/tests/openApiClient.test.js`（4 例）：锁定 form-urlencoded 请求形状与错误解析优先级。
- **验证**：前端测试 118 → 122 例全过；后端 477 例、门禁 29 例与 Vite 构建见提交说明。

### 分页大小切换未重置页码（5 处）

- **背景**：页码重置工作此前覆盖了筛选回车与「查询」按钮，但遗漏了 `@size-change`。
  `UserView`、`TenantView`、`PostView` 的主列表以及 `OnlineUserView` 的主列表与「限制人」弹窗
  共 5 处分页大小切换直接调用不重置页码的 `load()`/`loadRestrictions()`；用户在第 2 页以上切换
  每页条数后，会按旧页码请求并得到空数据，且难以自行恢复。
- **实现**：为 4 个视图新增 `onSizeChange()`（`query.page = 1` 后 `load()`），`OnlineUserView`
  另加 `onRestrictionSizeChange()`（`rQuery.page = 1` 后 `loadRestrictions()`）；5 处绑定改为对应处理器。
  每页条数本身由 `v-model:page-size` 更新，处理器只负责页码归位。
- **防回归**：扩展 `test_frontend_search_consistency.py` 至 8 例，新增 `@size-change` 直连
  `load`/`loadRestrictions` 的检测；门禁单测现 29 例。
- **验证**：门禁单测 29/29 通过；后端 477 例、前端 118 例与 Vite 构建见提交说明。

### 搜索入口页码重置补齐剩余四个列表页

- **背景**：上一批只修复了「按钮走 `onSearch`、回车走 `load`」的 6 个视图；另有 4 个分页视图
  （`TenantView`、`PostView`、`UserView`、`OnlineUserView`）的两个搜索入口都直接调用 `load()`，
  而 `load()` 本身不重置页码。在第 2 页以上修改筛选条件后，无论点「查询」还是按回车都会停在旧页，
  得到空页或错位数据——属于同一类缺陷的另一种表现形式。
- **实现**：为这 4 个视图各新增 `onSearch()`（`query.page = 1` 后 `load()`），并把 5 个筛选框回车与
  2 个「查询」按钮接入该函数；`OnlineUserView` 的静默自动刷新仍直接调用 `load(silent)`，不改变页码，
  其限制人对话框的独立查询入口也未受影响。
- **防回归**：扩展 `test_frontend_search_consistency.py`，除回车外新增对 `:icon="Search"` 查询按钮的
  检测；刷新/重试按钮（`:icon="Refresh"` 或无图标）不纳入，避免误伤保留页码的合理场景。门禁单测现 27 例。
- **验证**：门禁单测 27/27 通过；后端 477 例、前端 118 例与 Vite 构建见提交说明。

### 筛选框回车搜索统一重置页码（12 处一致性缺陷）

- **背景**：6 个列表视图同时存在「查询」按钮（走 `onSearch()`，先 `query.page = 1` 再加载）和筛选框
  回车（直接 `load()`，沿用当前页码）。用户在第 2 页以上修改筛选条件后按回车，会按旧页码请求，
  得到空页或错位数据，且无法自行恢复——与点击「查询」的两个入口行为不一致，容易被误判为「无匹配数据」。
- **实现**：将 6 个视图共 12 个 `@keyup.enter="load"` 统一改为 `@keyup.enter="onSearch"`：
  `LoginLogView`（4 处）、`IdempotencyRecordView`（3 处）、`FileManagementView`（2 处）、
  `NotificationTemplateView`、`SmsLogView`、`NotificationRecordView`（各 1 处）。
  未改动没有 `onSearch` 的视图（这些视图的按钮与回车都走 `load()`，行为本身一致）。
- **防回归**：新增 `scripts/tests/test_frontend_search_consistency.py`（4 例），静态扫描所有 `.vue`，
  对定义了 `onSearch` 的视图禁止筛选框回车直接调用 `load`；已纳入 `gate-tests` 统一入口（现 25 例）。
- **验证**：门禁单测 25/25 通过；后端 477 例、前端 118 例与 Vite 构建见提交说明。

### 装配模块单测补强（scaffold-admin 零测试覆盖清零，14 模块全覆盖）

- **背景**：`scaffold-admin` 是最后一个零测试模块；虽以启动装配为主，但仍含两类高风险逻辑：
  生产启动期数据源时区一致性 fail-fast（错位会让 MySQL DATETIME 读回整体 +8h），以及 JSON 日志编码器
  （MDC 字段透出与标准字段冲突保护，直接影响 trace 串联）。
- **实现**：新增 2 个测试类共 11 例：
  - `DataSourceTimeZoneGuardTest`（6 例）：新旧 Connector/J 时区参数解析、UTC 别名与命名时区偏移换算、
    `SERVER`/未知值只告警、启用开关、主 URL 与旧版 `spring.datasource.url` 回落、UTC/JVM 匹配通过与
    `Asia/Shanghai` 不对称时 fail-fast；
  - `JsonLogEncoderTest`（5 例）：标准字段与 ISO 时间戳、MDC 原样透出、MDC 不得覆盖标准字段、
    异常类/消息扁平化、单行 JSON 与平台换行符。
- **验证**：单模块 11/11 通过；后端全量测试 466 → 477 例；零生产代码与构建文件改动。
  至此 14 个后端模块全部具备测试覆盖。

### 站内消息规则层抽取与单测（scaffold-im 零测试覆盖清零）

- **背景**：`scaffold-im` 此前无任何测试类，且会话创建校验、成员集合、消息类型/预览归一、
  已读游标推进与会话排序口径全部内联在两个 Spring Service 中，无法离线单测，规则易在多处漂移。
- **实现**：
  - 新增纯函数层 `ImRules`（无 Spring / 无 DB）：`validateCreateConversation`、`resolveMemberIds`、
    `normalizeMsgType`、`preview`、`shouldAdvanceReadCursor`、`compareLastMessageAt`；
  - `ImConversationService` 与 `ImMessageService` 改为委托该规则层，逐字保留原有校验顺序、错误信息、
    预览上限（50）与「只前进不回退」语义；`PREVIEW_MAX` 单点定义于 `ImRules`；
  - 新增 `ImRulesTest`（10 例）覆盖全部分支与边界。
- **验证**：单模块 10/10 通过；后端全量测试 456 → 466 例；重构前后逻辑等价，编译零警告。
- **注意**：这是本轮唯一涉及生产代码的改动，但仅做静态逻辑抽取与委托，不改变任何运行时行为或 API 契约。

### Kafka 保序与拓扑单测补强（scaffold-kafka 零测试覆盖清零）

- **背景**：`scaffold-kafka` 此前无任何测试类；`OrderingRules` 的 murmur2 声称「与 Kafka 默认分区器
  位级兼容」，是同 key 保序的根基，一旦位运算偏移出错会导致同 key 落不同分区、顺序彻底失效；
  版本号乱序兜底错误则会让迟到旧数据覆盖新数据。
- **实现**：新增 3 个测试类共 18 例：
  - `OrderingRulesTest`（8 例）：5 组 murmur2 参考向量由**独立实现交叉计算**锁定（含空串、ASCII、
    中文 UTF-8、长键），`toPositive` 边界、分区稳定性与 UTF-8 重载一致、null 键等同空键、
    非法分区数拒绝、版本号 null 语义与「严格大于才处理」的乱序兜底；
  - `TopologyRulesTest`（5 例）：acks 白名单、设计稿分区公式 `max(吞吐/单分区上限, 并行度×1.5)`、
    向上取整、非法参数拒绝、热点判定严格大于 2× 均值；
  - `FanoutRouterTest`（5 例）：64 分片数、复用统一分区哈希、广播全量有序展开、单播仅归属分片、null 键回退。
- **说明**：旧批次曾把 `OrderingRules` 记为「审查无问题、本批不改」，指当时无缺陷需修；本批是主动补回归守护，
  未改动其实现。
- **验证**：单模块 18/18 通过；后端全量测试 438 → 456 例；零生产代码与构建文件改动。

### 实时网关单测补强（scaffold-realtime 零测试覆盖清零）

- **背景**：`scaffold-realtime` 此前无任何测试类，而心跳保活、慢消费者三级处置、背压计数与短期令牌
  都是 WebSocket 网关的稳定性/安全口径；判定错误会导致误断链、误告警或令牌校验绕过。
- **实现**：新增 4 个测试类共 19 例：
  - `HeartbeatPolicyTest`（5 例）：设计默认值、构造时序约束、ping/空闲/路由 TTL 三类到期边界
    （路由过期用严格大于，恰好 TTL 仍有效）；
  - `SlowConsumerPolicyTest`（5 例）：默认阈值、构造校验、队列上限边界、实时消息 L1 丢弃 vs
    关键消息 L2 断链、节点熔断严格高水位；
  - `BackpressureCounterTest`（4 例）：初始零值、七类事件独立计数、快照不可变、并发 8×1000 原子递增；
  - `TokenCodecTest`（5 例）：签发/解析往返、载荷篡改与错误密钥拒绝、畸形输入容错，
    并锁定 `verify` 仅验签、时效由调用方按 `exp` 判定的职责边界。
- **验证**：单模块 19/19 通过；后端全量测试 419 → 438 例；零生产代码与构建文件改动。

### 报表下钻规则单测补强（scaffold-workbench 零测试覆盖清零）

- **背景**：`scaffold-workbench` 此前无任何测试类，而 `ReportDrillRules` 负责下钻谓词构建（直接生成
  WHERE 条件）、维度适用性、父级日期解析与标题拼装；谓词错误会造成跨表 SQL 或错误筛选结果。
- **实现**：新增 `ReportDrillRulesTest`（10 例），锁定：
  - 维度适用性矩阵（时间/耗时全类型适用，模块/状态/路径仅操作日志视角，登录方式仅登录视角）；
  - 空父级值或不适用维度退化为 `noCondition`；
  - 模块/路径/登录方式/状态谓词的 SQL 形态与参数绑定（成功失败映射、中文登录标签映射）；
  - 耗时分桶六个标签的区间绑定与未知标签退化；
  - 父级日期「完整日期 → 窗口内 MM-dd → 今日」的回落策略，超长关键字截断与标题模板。
- **发现（未改生产代码）**：`parentCondition` 中 `JOB_EXEC + STATUS` 分支当前不可达——`dimensionApplies`
  按设计只允许操作日志视角使用 STATUS 维度；测试锁定实际对外语义（退化为不下钻）。若后续要支持
  定时任务按状态下钻，需同时放开 `dimensionApplies` 并复核该分支。
- **验证**：单模块 10/10 通过；后端全量测试 409 → 419 例；零生产代码与构建文件改动。

### 工作流规则单测补强（scaffold-workflow 零测试覆盖清零）

- **背景**：`scaffold-workflow` 此前无任何测试类，而认领判定、定义/实例挂起激活状态机、
  审计 `operationId` 唯一性与监控超时催办口径都收敛在该模块的纯函数中；其中 `operationId`
  的历史实现曾因同毫秒重复而撞 `uk_operation_id` 唯一键，属高价值回归守护点。
- **实现**：新增 4 个测试类共 21 例：
  - `ClaimRulesTest`（3 例）：四种互斥认领结果与 null 办理人池化语义；
  - `WorkflowDefinitionRulesTest`（5 例）：挂起/激活转移真值表与重复操作冲突异常；
  - `WorkflowInstanceAdminRulesTest`（7 例）：实例转移真值表、`operationId` 小写前缀/空值回退/
    同实例唯一性/64 列宽截断与超长后缀保尾；
  - `WorkflowMonitorRulesTest`（6 例）：超时判定与时长非负、催办最小间隔边界、状态白名单回落、
    关键字截断不拒绝、批量 ID 去重保序。
- **验证**：单模块 21/21 通过；后端全量测试 388 → 409 例；零生产代码与构建文件改动。

### 告警规则单测补强（scaffold-monitor 零测试覆盖清零）

- **背景**：`scaffold-monitor` 模块此前无任何测试类，而 `AlertRuleRules`（阈值比较/配置校验/合成告警）
  与 `AlertInboxRules`（容错筛选/汇总统计）是告警链路的口径单一来源；排序或计数错误会直接误导排障。
- **实现**：新增 `AlertRuleRulesTest`（11 例）与 `AlertInboxRulesTest`（9 例），锁定：
  - 枚举容错解析（大小写/空白/非法值）、六种比较符与边界语义、缺失输入不触发；
  - 配置校验的全字段错误收集、WEBHOOK 专属 `channelConfig` 要求、计次/时长边界；
  - 合成告警恒为 `firing`、`instance=rules-engine`、名称前缀与缺省严重度回退；
  - 收件箱 status 白名单/severity 自由 label 的不同容错 posture、读取上限钳制；
  - 筛选保序与大小写不敏感、非法 status 忽略但 severity 仍生效；
  - 汇总中 `unknown` 桶保证「总数 = 各 severity 桶之和」，计数降序且同计数按字母序、留存时间窗口。
- **验证**：单模块 20/20 通过；后端全量测试 368 → 388 例；零生产代码与构建文件改动。

### 任务 DAG 规则单测补强（scaffold-job 零测试覆盖清零）

- **背景**：`scaffold-job` 是 14 个模块中唯一没有任何 `*Test.java` 的模块；而 `JobDagRules`
  承担任务依赖的解析、校验、环检测与拓扑排序，顺序错误会造成任务死锁或漏触发。
- **实现**：新增 `JobDagRulesTest`（12 例），锁定 `depends_on` 解析去重保序与非数字/非法输入返空、
  序列化空列表返回 `null`、序列化/解析往返一致、自依赖与不存在依赖抛 `BusinessException`、
  直接自环与多跳回边检测、无环与 `depsOf` 返回 null 的安全降级、拓扑序中依赖前置于被依赖任务、
  集合外依赖忽略，以及 `dedupe` 忽略 null 并保序。
- **验证**：单模块 `mvn -o -pl scaffold-job -am test -Dtest=JobDagRulesTest -Dsurefire.failIfNoSpecifiedTests=false`
  12/12 通过；后端全量测试 356 → 368 例；零生产代码与构建文件改动，父 POM 已继承 `spring-boot-starter-test`。

### 接口契约扫描支持反引号模板 URL（消除历史误报）

- **背景**：`check-api-contract.py` 的 `FRONT_URL_RE` 长期只匹配单/双引号字面量，前端大量
  `` `/api/.../${id}` `` 反引号模板调用被漏扫，导致 `backend_only` 虚高（本轮修复前 144 条），
  契约扫描的结论价值被削弱。多轮提交说明已把该限制记为已知信息性偏差。
- **实现**：
  - 新增 `FRONT_TEMPLATE_RE` 独立通道纳管反引号模板 URL，`norm_frontend_url()` 将 `${expr}`
    归一为 `{}`，与后端 `@GetMapping("/{id}")` 的归一化形状对齐；`encodeURIComponent(...)` 等
    复合表达式同样收敛为单个占位符。
  - 排除 `src/api/tests/` 夹具目录：单测中的 `r-1`/`pi-1` 等假 ID 不是真实端点，此前用反引号
    规避扫描；修复后若继续纳入会把它们误报为 `frontend_only` 并破坏 `--strict` 门禁。
  - 清理 6 处因该限制而写的规避注释/拼接写法，断言恢复直白表达。
  - 新增 8 例契约扫描单测；`check-all.py` 的 `gate-tests` 步骤改为统一入口
    `scripts/tests/run_all.py`，一次运行全部门禁脚本单测（现共 21 例）。
- **效果**：前端引用 191 → 299 条，`backend_only` 144 → 36 条（降幅约 75%），
  `frontend_only` 保持 0、`duplicate` 0，`--strict` 同样通过。剩余 36 条为 OAuth2 端点、
  健康探针与尚未接入前端的管理端点，属真实后端-only，非扫描误报。
- **验证**：门禁单测 21/21 通过；后端 356 例、前端 118 例、Vite 构建与 8/8 门禁均通过。

### 数据库端例程禁用门禁（防回退）

- **背景**：上一轮已核实当前代码库不存在任何存储过程/函数，但「无过程」只是现状，缺少机制保证后续版本不回退。
  本轮新增硬性门禁，把核实结论固化为自动检查，避免 `DDL`/`DML` 或 Java 调用点被无意重新引入。
- **实现**：
  - 新增 `scripts/check-no-procedure.py`：扫描 `.sql`/`.java`/`.xml`，NP1 禁止 `CREATE PROCEDURE/FUNCTION`
    （含 `OR REPLACE`、`DEFINER=` 写法），NP2 禁止 `CALL <name>(...)`，NP3 禁止 `{call ...}`，
    NP4 禁止 `CallableStatement`/`SimpleJdbcCall`/`StoredProcedure(Query)`/`@Procedure`；
    扫描前剥离 SQL 注释与字符串字面量、Java 注释与文本块、XML 注释，仅代码类文件纳管，文档历史描述不误报；
    `CREATE TRIGGER` 属需求允许项，仅计数不阻断。
  - 新增 `scripts/tests/test_check_no_procedure.py`：13 例单测覆盖四类违规命中、注释/字符串/文本块误报抑制、
    触发器与 Markdown 豁免、非过程 API（`redis.call`/`Callable.call`）不误报，以及当前仓库干净态。
  - `check-all.py` 接入 `no-procedure` 与 `gate-tests` 两个硬性步骤，门禁由 7 步扩为 8 步（另有 1 个信息性契约步）。
- **验证**：门禁脚本 `EXIT=0`（扫描 1167 个文件、允许项触发器 0 个）；13 例单测全过；
  后端全量测试 356 例、前端测试 118 例与 Vite 构建见提交说明。
- **注意**：门禁为静态扫描，不连接数据库；若生产库存在仓库之外的存储过程，仍需按外部导出逐条迁移，本门禁无法覆盖。

### 通知记录 TraceId 链路跳转（运维排障联动）

- **背景**：`NotificationRecordView.vue:143` 的 TraceId 为纯文本展示，而操作日志页 `OperationLogView.vue:180`
  已将同源 traceId（`NotificationRecordRecorder.java:113` 写入 `MDC.get("traceId")`）做成 `el-link` + 链路抽屉，
  可从一次请求的操作序列定位通知失败原因；通知记录页缺失同款入口，排障需手工跨页查 traceId。
- **前端**（单文件改动，零后端改动、零新权限）：TraceId 列改为 `el-link` 点击调用 `auditLogTrace(traceId)`，
  新增与操作日志页同口径的操作链路抽屉（时间/模块/操作/错误码），loading 防重复、空态提示、
  错误由 http 响应拦截器统一提示。
- **说明**：多轮调研确认的其余孤儿端点（`jobDetail`/`getAlertRule`/`maskStrategy` 详情）均因列表已返回完整 DTO
  而属有意冗余，未接入以免制造重复入口；`getCacheStats`/`clearCache`/`getPoolStats` 已有专用视图消费，非缺口。
- 验证：前端测试/构建、后端全量测试与门禁见提交说明。

### 存储过程迁移核实与初始化 SQL 文档校正

- **核实结论**：应「把所有存储过程改写为后端方法」的要求，对全仓做了逐层核验，确认**当前代码库不存在任何存储过程**：
  - SQL 脚本仅 `ddl.sql`/`dml.sql` 两个（`db/migration/` 只有 README、Flyway 已移除），`CREATE PROCEDURE/FUNCTION/TRIGGER`、
    `DELIMITER`、`CALL` 全仓 `.sql` 零命中（唯一 `report-api-call` 为菜单 code 字符串，非 SQL）；
  - Java 侧 `CallableStatement`/`SimpleJdbcCall`/`@Procedure`/`JdbcTemplate`/`{call ...}` 零命中
    （`redis.call` 为 Lua、`Callable.call` 为函数式接口，均非数据库存储过程）；
  - 全仓 18 个 XML 均为构建/日志配置，无 MyBatis mapper XML，动态 SQL 走 `@SelectProvider` 等注解。
- **历史证据**：`git log` 显示提交 `790d8a3d`（初始化 SQL 规范化）已移除唯一的历史存储过程
  `scaffold_backfill_tenant_id`（一次性 tenant_id NULL 回填 + 零孤儿断言，属初始化脚手架而非运行时业务逻辑）。
  其业务语义当前由租户治理与应用侧校验覆盖，无逻辑丢失。
- **本次改动**：修正 `db/init/README.md` 两处过时描述（45-46 行、60-61 行仍称 dml.sql 末尾有 `DELIMITER $$` 回填例程），
  明确当前脚本只含 CREATE TABLE/INDEX/INSERT、无数据库端例程，旧库 NULL 孤儿行改由应用侧租户治理流程修复。
  无存储过程可改写，故无后端方法改写与前后结果对比测试。
- **影响说明**：项目早已完成"数据库层无自定义逻辑"迁移（MyBatis + 自研 DSL，逻辑全部在 Java 层），
  本次仅校正文档，不改变运行时行为、不新增文件、不影响性能。

### 运维监控数据展示增强（异常聚合 + 任务失败原因）

- **背景**：全仓扫描发现两个"后端能力已就绪、前端未展示"的真实缺口：
  ① `monitor.js:getErrorSummary`（`GET /api/system/monitor/error-summary`，按模块/错误码聚合）定义后全项目零调用，
  系统监控页仅有逐条异常日志，运维需人工翻页统计高频故障源；
  ② `JobView.lastError`（后端已返回最近失败原因）在任务列表未展示，失败任务只能再点「日志」定位原因。
- **前端**（零后端改动）：
  - `RuntimeMonitorView.vue`：异常日志卡片上方新增「按模块/错误码聚合」表格（次数可排序），
    与历史趋势共用「时间范围」下拉窗口；时间范围变更触发 `onRangeChange` 同步重算采样与聚合；
    手动「刷新」纳入聚合与采样；加载失败静默（拦截器统一提示）、空态友好提示。
  - `JobListView.vue`：「上次执行」列在失败态下新增 `lastError` 行（红色省略 + 原生 title tooltip），列宽 150→190。
- **说明**：`reportTypes` 替换 `TemplateCenterView` 硬编码经评估后未纳入——后端注释明确 USAGE/CATEGORY/STATUS
  类型的前端页面已随 V30 移除，直接动态替换会把废弃类型重新引入，风险大于收益，保留既有常量。
- 验证：前端测试/构建、后端全量测试与门禁见提交说明。

### 前端 API 契约测试大面积补齐（TEST-COVERAGE-PLAN 前端口径）

- **背景**：`src/api/tests/` 此前仅 7 个文件，而 `src/api/*.js` 有 69 个模块；`workflow.js` 27 个端点仅 4 个有断言，
  `message.js`/`alertRule.js`/`observability.js` 等核心模块零契约测试——前后端契约漂移无回归防线。
- **测试**（纯新增 4 文件，零生产代码改动）：
  - `workflow.test.js` 从 4 端点扩到全量 27 端点（参数化覆盖无参 GET / query GET / 路径参数 GET / 无参 POST /
    query 写端点 / body 写端点），保留治理端点专项断言；
  - 新增 `message.test.js`（11 端点：发送/收件箱/深翻页 keyset/未读数/已读/回执统计明细催办）；
  - 新增 `alertRule.test.js`（7 端点：CRUD/启停/立即评估）；
  - 新增 `observability.test.js`（5 端点：span 列表/单 trace 聚合含 traceId URL 转义/摘要/指标/清空）。
- **口径**：URL 断言一律用反引号模板串（与实现一致），避免被 api-contract 扫描器误当静态路由；
  所有模块统一断言「全部走 request、不用 blob 通道」。
- 验证：前端 `npm test` 118 例全绿（新增 22 例，18 文件）；门禁 7/7、`frontend_only=0`；后端零改动。

### Trace 调用链详情入口（C12 · 可观测中心）

- **背景**：后端 `GET /api/observability/traces/{traceId}` 与前端 `getTrace()` 同形函数早已就绪，但全项目零调用——
  监控中心「链路追踪」Tab 仅有平铺 span 列表（无父子关系/属性查看），用户无法按 traceId 查看完整调用链。
- **前端**：`TraceTab.vue` span 列表加「链路」操作按钮；新增调用链详情对话框（父子层级瀑布视图，依据
  `parentSpanId` 构建树，展示相对起始偏移、耗时、状态、错误数、总耗时）与 span 属性 JSON 查看弹窗；
  加载错误由 http 拦截器统一提示，loading/空态已处理。
- **纯函数提取**：`format.js` 新增 `buildTraceTree`（父缺失/自引用提升为根防丢失成环、偏移基准为最早 span）
  与 `traceSummary`（span 数/错误数/总耗时覆盖并发 span），便于离线单测。
- **测试**：新增 `views/monitor/components/tests/format.test.js`（9 例：既有时间/数值格式化 + Trace 树/摘要边界）。
- 验证：前端 `npm test` 96 例全绿（新增 9 例，15 文件）、`vite build` EXIT=0（13.71s）；
  门禁 7/7、`frontend_only=0`；后端全量 356 例回归全绿。
- 边界：测试过程确认 `buildTraceTree` 按输入顺序保留根节点（非按时间排序），父缺失/自引用节点提升为根且无子、不成环；
  总耗时按最晚结束-最早开始计算以覆盖并发 span。
- 说明：`getTrace` URL 含路径参数（反引号模板串），契约扫描器仅识别引号字面量，仍列 backend_only（信息性）；
  端点与前端同形函数早已存在，本轮仅补视图入口，非新增孤儿引用。

### 会话自动续期前端闭环（C11 · auth/refresh）

- **背景**：后端 `POST /api/auth/refresh` 早已完整（不透明刷新令牌 SHA-256 存储、家族防重放、轮换），
  但前端登录时丢弃了 `refreshToken`、无刷新函数、401 立即登出，会话连续性差。本轮补齐前端闭环。
- **前端**：
  - `store/auth.js`：`authState.refreshToken` + `pc_admin_refresh_token` 持久化；`setAuth` 扩第三参数（可选，兼容旧调用）、
    `clearAuth` 一并清除；未传 refreshToken 时清空旧凭据（无凭据的旧会话仍按既有逻辑直接登出）。
  - `api/http.js`：新增裸 axios 刷新通道（绕开自身 401 拦截防递归）、并发单飞 Promise（多 401 只刷一次）、
    公开端点排除清单（login/refresh/captcha/change-password/forgot-password/oauth2/token 的 401 不刷新）、
    `_authRetried` 重放标记（二次 401 不再刷新，防死循环）、`skipAuthRefresh` 显式关闭开关；
    401 时尝试刷新并重放原请求（realAxios/rawAxios 各自通道），失败才清理登录态跳登录。
  - `api/auth.js`：新增 `refreshToken` 同形函数（带 `skipAuthRefresh` 防循环）；`LoginView.vue` 登录成功时保存 refreshToken。
- **测试**：`api/tests/auth.test.js`（refresh 端点同形）+ `store/tests/auth.test.js`（refreshToken 存取/轮换写回/清理/兼容，4 例）。
- 验证：前端 `npm test` 87 例全绿（新增 5 例）、`vite build` EXIT=0；门禁 7/7、`frontend_only=0`、`auth/refresh` 已闭环；后端全量 356 例回归全绿。
- 工具边界：`NO_REFRESH_PATHS` 初版含 `/api/oauth2/token` 字面量被契约扫描器误判为前端引用（frontend_only=1），
  改为路径后缀匹配后恢复 0；该端点在 oauth 客户端模块已有合法消费，非真实孤儿引用。
- **安全边界**：刷新令牌仅存 localStorage（与 accessToken 同域，非 HttpOnly，前端 XSS 面与既有令牌一致）；
  令牌轮换由后端家族机制防重放；刷新失败/无凭据/二次 401 均 fail-closed 登出，不放宽鉴权。

### 免打扰时段规则单测补齐（H4）

- **背景**：`NotificationQuietHoursRules`（免打扰时段命中/告警穿透/接收者过滤）为通知抑制链路的安全关键纯函数规则，
  磁盘无对应单测；前端面板 `NotificationQuietHoursPanel.vue` 已接入该能力，属测试覆盖缺口而非功能缺口。
- **测试**：新增 `NotificationQuietHoursRulesTest`（10 例）：`HH:mm` 解析/格式化（含 trim 与非法值）、窗口合法性、
  当日半开区间 `[start,end)`、跨午夜窗口、退化/空值防御、告警类型判定（trim + 大小写不敏感）、
  穿透决策、单用户抑制、批量接收者过滤（保序/null 剔除/重复保留）、常量口径。
- **边界结论**：测试过程确认了"告警穿透仅对 `ALERT` 生效，`NOTICE`/`SYSTEM` 等即使配置穿透仍在免打扰时段被抑制"
  的业务语义，与类注释一致；退化窗口按"不命中"防御历史脏数据全量误抑制。
- 验证：`mvn -o -pl scaffold-system -am test` 10 例全绿；全量测试/门禁见提交说明。零生产代码改动。

### 安全规则单测补齐（退订令牌 / Webhook 签名）

- **背景**：`TEST-COVERAGE-PLAN.md` 目标为业务模块主链路全覆盖；`UnsubscribeTokenRules`（M15 免登录退订 HMAC 凭证）与
  `WebhookSignatureRules`（M18 外发 HMAC 签名）均为安全关键纯函数规则，但磁盘无对应单测。
- **测试**：新增 `UnsubscribeTokenRulesTest`（6 例：铸造/验签往返、nonce 不可关联、篡改/错误密钥、过期边界、
  形态非法、payload 语义非法）与 `WebhookSignatureRulesTest`（6 例：签名往返、请求头封装/剥离、nonce 唯一、
  报文/nonce/密钥/时间戳篡改拒绝、时间戳新鲜度窗口、空值非法输入）。
- **边界**：两类规则纯 JDK、无 Spring/DB 依赖，单测离线运行；验签恒定时间比较、密钥空白拒绝、时间注入
  （`nowMillis`）等安全边界均被覆盖；测试用伪造签名构造语义非法 payload，单独验证解析失败分支。
- 验证：`mvn -o -pl scaffold-system -am test` 新增 12 例全绿；全量测试/门禁见提交说明。零生产代码改动。

### 工作流监控补齐流程定义挂起/激活前端闭环

- **背景**：后端 `WorkflowMonitorController` 已有 `POST /definitions/{id}/suspend|activate`（权限 `workflow:definition:state`、
  审计、404/409 幂等守卫），但前端 `workflow.js` 无同形函数、监控页「定义版本链」表格仅有状态列无操作入口，
  两个端点长期为 backend_only（信息性），管理员无法从界面挂起/激活定义。
- **前端**：`workflow.js` 新增 `suspendDefinition`/`activateDefinition`；`WorkflowMonitorView.vue` 定义版本链表格加操作列
  （活跃显示「挂起」、已挂起显示「激活」），二次确认后调用端点并刷新版本链，loading 防重复点击，错误由 http 拦截器统一提示。
- **测试**：新建 `src/api/tests/workflow.test.js`（3 例：定义挂起/激活同形、实例挂起/恢复回归、统一 request 通道）。
- 验证：前端 `npm test` 82 例全绿（新增 3 例）、`vite build` EXIT=0；门禁 7/7、`frontend_only=0`、`duplicate=0`。
- 说明：两个端点含路径参数（`{processDefinitionId}`），api-contract 扫描器正则仅识别引号字面量、不匹配反引号模板字符串，
  故仍列为 backend_only（信息性），与既有 `cms/article/{}/delete` 等动态端点表现一致，非本次缺陷；前端已同形接入并由契约测试锁定。

### CMS 发布权限码补齐（盘点表"权限码未入菜单种子/前端 meta 未体现"完善）

- **背景**：后端 `CmsArticleController` 的发布/下线端点已用 `cms:article:publish`，但菜单种子仅有 `cms:article:manage`，
  导致普通角色无法通过角色授权界面获得发布权限（该权限码无对应菜单可选）；盘点表标注为部分实现。
- **数据**：`dml.sql` 的 CMS 段新增按钮菜单 `id=9304`（`parent_id=9303`、`menu_type=BUTTON`、`visible=0`、
  `permission_code=cms:article:publish`），并绑定 SUPER_ADMIN（`sys_role_menu`）；`visible=0` 保证不进侧边栏，
  仅用于角色授权，零运行时渲染影响。
- **说明**：前端无按钮级权限指令，发布/下线按钮仍按文章状态显示，未授权点击由后端 `@PreAuthorize` 返回 403 兜底；
  路由 meta 注释已声明 publish 为独立按钮级权限。权限门禁单向校验（菜单码 ⊆ Java 码）通过。
- 验证：`check-permission.py` EXIT=0（菜单权限码 51 个）；全量门禁 7/7；种子幂等（`INSERT IGNORE`），存量库重跑 dml 即可生效。

### CMS 文章批量排序（C10，盘点表"排序"未实现项落地）

- **背景**：盘点表"批量移动/排序"中排序一直未落地——文章无业务排序号，列表仅支持动态列排序，无法手工置顶/排序。
- **数据**：`cms_article` 加 `sort_no INT NOT NULL DEFAULT 0`（`ddl.sql` + `SqlTables.CMS_ARTICLE`），与栏目 `sort_no` 口径一致。
- **后端**：新增 `CmsArticleSortRules`（纯函数：排序号钳制 0~9999、items 归一去重、上限 200）、`ArticleSortItem`/`BatchSortArticleView`；
  `CmsArticleService` 增 `reorder`（单事务、跳过不存在/已删除 id 回报）、create/update 写入 sortNo、`toView` 映射与排序白名单加 `sortNo`；
  新增端点 `PUT /api/cms/article/sort`（权限 `cms:article:manage` + 审计）。
- **前端**：`cms.js` 增 `reorderArticles`；`ArticleView.vue` 列表加「排序」列（可排序）、编辑表单加排序号输入、
  工具栏加「批量排序」对话框（当前页逐行调整，一次性提交）；错误处理沿用 http 拦截器统一提示。
- **测试**：`CmsArticleSortRulesTest` 5 例（排序号钳制/校验/归一去重/非法值/上限）+ 前端契约测试 1 例。
- 验证：`mvn -o -pl scaffold-cms -am test` 全绿；前端 `npm test` 全绿、`vite build` EXIT=0；门禁 7/7（frontend_only 0，新端点已闭环）。

### CMS 文章回收站（C9，盘点表"回收站"未实现项落地）

- **背景**：文章删除为逻辑删除（`deleted=1`），但删除后无法查询、无法恢复；规划盘点列为未实现。本轮补齐回收站闭环。
- **后端**：新增 `CmsRecycleRules`（纯函数 ids 归一/去重/上限 200）、`BatchRestoreArticleRequest`/`BatchRestoreArticleView`；
  `CmsArticleService` 增 `recyclePage`（显式 `deleted=1` 条件查询，绕开默认逻辑删除过滤）/ `restore`（单篇恢复 + 栏目悬挂校验）/
  `batchRestore`（单事务批量恢复，跳过不存在或栏目已删的 id）/ `purge`（仅对回收站文章物理删除，级联清理版本快照与预览令牌）；
  新增 4 端点 `GET /recycle/page`、`POST /batch-restore`、`POST /{id}/restore`、`POST /{id}/purge`
  （权限 `cms:article:manage` + 审计）。
- **前端**：`cms.js` 增 4 个同形函数；`ArticleView.vue` 工具栏加「回收站」入口，对话框含标题筛选、多选批量恢复、
  单篇恢复与彻底删除（均二次确认）；恢复后同时刷新回收站与主列表；错误处理沿用 http 拦截器统一提示。
- **测试**：`CmsRecycleRulesTest` 4 例（归一/非法 id/上限/去重后上限）+ 前端契约测试 1 例。
- 验证：`mvn -o -pl scaffold-cms -am test` 全绿；前端 `npm test` 全绿、`vite build` EXIT=0；门禁 7/7（frontend_only 0，新端点已闭环）。

### CMS 文章批量移动（盘点表"批量移动/排序"未实现项落地）

- **后端**：新增 `BatchMoveArticleRequest`/`BatchMoveArticleView`、`CmsBatchMoveRules`（纯函数：ids 归一/去重/
  上限 200/目标栏目校验）、`CmsArticleService.batchMove`（单事务、目标栏目存在校验、逐条查存在性，
  不存在/已删除的 id 记入 skippedIds 回报，不做部分更新）、`POST /api/cms/article/batch-move`
  （权限 `cms:article:manage` + 审计）。
- **前端**：`cms.js` 增 `batchMoveArticles`；`ArticleView.vue` 表格加多选列、工具栏加"批量移动(N)"按钮
  （未选中禁用）、对话框选目标栏目；结果区分"全部成功/部分跳过"提示；错误处理沿用 http 拦截器统一提示。
- **测试**：`CmsBatchMoveRulesTest` 5 例（归一/非法 id/上限/去重后上限/目标校验）+ 前端契约测试 1 例。
- 验证：cms 52 例、前端 77 例全绿；`vite build` EXIT=0；门禁 7/7（frontend_only 0，新端点已闭环）。

### CMS 高级能力前端接入（C4/C5/C6）

- **背景**：CMS 深扩 C1–C8 后端能力已就绪、`cms.js` API 函数已定义，但 `ArticleView.vue` 仅接了基础 CRUD，
  三个高级能力无 UI 入口。本轮补齐前后端衔接。
- **C4 版本历史**：操作列加「版本」按钮 → 时间线抽屉展示快照（版本号/备注/状态/作者/创建人）；
  回滚前强确认 + 最新版本提前拦截；回滚后刷新列表。
- **C5 定时发布**：编辑表单加 `el-date-picker`（`YYYY-MM-DDTHH:mm:ss` 对齐后端 `LocalDateTime`）；
  状态筛选/标签/表格/详情四处支持 SCHEDULED（全局 `utils/status.js` 增映射）；排期时间列表与详情可见。
- **C6 预览令牌**：操作列加「预览」按钮 → 生成令牌并展示可复制链接（含有效期）与一键复制
  （clipboard API 失败降级提示）；弹窗注明 feature-gate 排障线索。
- **错误处理**：所有新增/既有写操作补 try/catch 防未捕获 rejection，遵循项目「http 拦截器统一提示」约定避免重复弹窗；
  loading 状态在 finally 中恢复；`utils/status.js` 新增 SCHEDULED 映射 + 3 例单测。
- 验证：前端 76 例全绿（新增 3 例）、`vite build` EXIT=0、门禁 7/7（frontend_only 0）。

### 移除 i18n 引擎与 pc-admin-ui 组件库

- **i18n 引擎（前端）**：删除 `src/locales/zhCN.js` 静态字典与全部 `tx()` 调用（10 文件 27 处），
  数据源（路由 title/主题/指标/报表/表单字段/scope 描述等）改为内联中文；`http.js` 移除 `lang=zh_CN` 注入，
  `connectivity.js` 移除语言协商断言（保留 receivedLocale 信息回显）。
- **i18n 引擎（后端）**：删除 `common/i18n/` 整个包（I18nService/Config/Properties/ValidationMessageConfig）
  与 `i18n/*.properties` 资源束；`GlobalExceptionHandler`/`BusinessException`/`ErrorCode`/
  `ConnectivityController` 移除 i18n 依赖，改用中文文案；81 处 Bean Validation 注解的
  `{validation.xxx}` 资源键内联为中文文案；删除 `i18n-leak-scan.mjs` 与 CI 中的 i18n/组件库扫描步骤。
- **pc-admin-ui**：删除整个组件库目录（18 文件）；`package.json` 移除 `@acme/admin-ui` 依赖与 `build:ui` 脚本；
  `vite.config.js` 移除 alias/dedupe；`components/index.js` 移除 re-export；
  `JobListView.vue` 的 `BaseChart` 改为主应用本地组件；CI 移除 ui-lib job；同步更新验证手册/使用说明。
- 验证：后端全模块编译通过 + 320 例全绿；前端 `npm test` 73 例全绿 + `npx vite build` EXIT=0；门禁 7/7（frontend_only 0）。

### CMS 模块深度扩展 · 迭代三（M3，CMS 深扩完成）

- **C7 公开内容查询**：新增 `CmsPublicService`/`CmsPublicController`（`GET /api/cms/public/articles`），
  仅 PUBLISHED、强分页 size≤50、脱敏视图 `PublicArticleView`；feature-gate `cms.public.enabled` 默认关，
  `SecurityConfig` 放行匿名 GET（与开关联动）；`CmsPublicRules` + 2 例单测。
- 全量回归：后端 14 模块 320 例全绿（基线 280 + CMS 新增 40），门禁 7/7（frontend_only 0）。
- 一致性：C1~C8 八项需求全部落地，`CMS-EVOLUTION-PLAN.md` 跟踪表与磁盘实现一致。

### CMS 模块深度扩展 · 迭代二（M2，需求文档 `java-admin-framework/docs/CMS-EVOLUTION-PLAN.md`）

- **C4 版本历史**：新增 `cms_article_version` 表、`CmsArticleVersionService`（update 前固化快照/版本列表/回滚写回）、
  `ArticleVersionView`；Controller 增 `GET /{id}/versions`、`POST /{id}/rollback`；`CmsVersionRules` 纯函数 + 4 例单测。
- **C5 定时发布**：`cms_article` 加 `scheduled_publish_at` 列与 Request/View 字段；
  `CmsArticleRules.resolveInitialStatus/isDueForPublish` 排期规则；`CmsArticleService.publishDue` + `CmsScheduledPublishJob`（`@Scheduled`）；
  feature-gate `cms.scheduled-publish.enabled` 默认开；2 例单测。
- **C6 草稿预览令牌**：新增 `cms_preview_token` 表、`CmsPreviewTokenRules`/`Service`；管理端生成令牌 +
  公开预览端点 `GET /api/cms/preview/{token}`（feature-gate `cms.preview.enabled` 默认关）；4 例单测。
- **C8 前端**：`src/api/tests/cms.test.js` 17 端点契约测试（6 例）；`cms.js` 增版本/回滚/令牌 3 函数；
  `zhCN.js` 增 15 条 CMS 文案；3 个 feature-gate 登记入 `FeatureGateRegistry`。
- 验证：cms 模块 45 例全绿、前端 73 例全绿 + build 成功、质量门禁 7/7（frontend_only 0）。

### CMS 模块深度扩展 · 迭代一（M1，需求文档 `java-admin-framework/docs/CMS-EVOLUTION-PLAN.md`）

- **C1 规则抽取**：新增 3 个纯函数规则类 `CmsStatusRules`/`CmsArticleRules`/`CmsCategoryRules`，
  `CmsArticleService`/`CmsCategoryService` 改为委托；21 例规则单测全绿。
- **C2 删除引用校验**：`CmsCategoryService.delete` 增加关联文章计数校验（对齐前端文案）；
  `ddl.sql` 的 `idx_cms_category_code` 升级为唯一索引 `uk_cms_category_code`（租户内唯一）。
- **C3 文章导出**：新增 `CmsArticleExportTask`（code=`cms-article`），复用 `ExportTask` 默认契约
  支持 CSV/XLSX/PDF，翻页复用 `CmsArticleService.page`、栏目名映射复用 `CmsCategoryService.list`；
  7 例单测覆盖契约/字段映射/筛选透传/三格式字节产物。
- 验证：`mvn -o -pl scaffold-cms -am test` 35 例全绿（cms 模块），质量门禁 7/7 通过（frontend_only 0）。

### 代码结构调整（全项目包结构与命名统一）

- **包结构统一**（按类型归位）：`controller` → `api`（Controller 77 个）、
  `application` → `service`（Service 94 个）、`dto` → `domain`（View/Request 等，整包改名保证引用自动同步）、
  9 个错放在 `service`/`vo` 包的 View 归入 `domain`（共 95 个 View 在 domain）。
  三类旧包残留均为 0；清理 104 个搬迁后空目录。
- **命名统一**：数据层对象去掉 `DO` 后缀并按表名 PascalCase 命名（如 `SysUserDO` → `SysUser`，
  57 个）；视图层 `VO` → `View`（23 个）；入参 `DTO`/`Command` → `Request`（4 个）；
  全项目 `DO`/`VO`/`DTO` 后缀清零，`View` 107 个、`Request` 78 个。
  改名经同名冲突扫描（0 冲突）并全量同步 import/类型引用（含测试）。
- **例外说明**：`permission`/`design`/`oauth2`/`audit` 等业务语义包中的 12 个 View 保留原位
  （其包名按业务域组织而非类型包，与设计器/权限等强耦合，强行迁移收益低风险高）。
- 验证：后端编译成功、280 例单测全绿（零回归）、质量门禁 7/7 通过（frontend_only 0）。

## [1.2.0] - 2026-11-23（规划中，版本待发布；本条目跟踪组件库抽取进度）

主题：平台化演进方向 A —— 前端独立组件库包（P1，分两批交付）。

### Added（新增）
- `pc-admin-ui/` 独立组件库包（`@acme/admin-ui@1.1.0`，纯 JS + Vite lib mode）：
  - **第一批**：迁移零业务依赖组件 `BaseChart` / `StatCard` / `CopyText` 及随包纯函数 `stat` / `theme`，新增 design tokens（`--acme-ui-*`）。
  - **第二批**：按 `PLATFORM-EVOLUTION-PLAN.md` A2 补齐 6 个通用组件 `ProTable` / `QueryForm` / `StatusTag` / `DescriptionList` / `ConfirmDialog` / `DictSelect`。
  - 产出 ESM + CJS 双格式 + 独立 CSS；peerDependencies 外部化 vue / element-plus / echarts，规避双实例。
  - 配套 21 例单测（9 组件 SSR smoke + 纯函数契约）与 SFC/i18n 门禁。
- 主应用接入：`file:../pc-admin-ui` 依赖 + Vite alias（默认源码直引，`ACME_UI_PACKAGE=1` 切包引用）；`src/components/index.js` 薄 re-export 兼容层；`JobListView` 完成库包直引切换（验收④）。
- CI 增量：`.github/workflows/ci.yml` 新增 gates 库包扫描步骤与 `ui-lib` job（保留既有 4 job 与覆盖率门禁）。
- 验证手册新增组件库专章（9 组件输入输出/边界/异常契约、两种接入模式、验证命令）。
- **测试覆盖第二批（TEST-COVERAGE-PLAN 1.2.0）**：新增 7 个测试类 / 37 例纯单元测试——
  `TokenVersionRulesTest`（令牌版本失效语义）、`SessionLimitRulesTest`（多端登录限制）、
  `DataScopeResultTest`（fail-closed 数据权限）、`RateLimiterTest`（固定窗口与 fail-closed 限流）、
  `IdempotencyRecordRulesTest`（幂等查询容错）、`TenantContextTest`（租户上下文严格模式/线程隔离）。
  后端累计 114 例全绿；CI 阈值维持起步线 0.10/0.05；网关层后续采用零依赖自研路线（本批不涉及）。
- **测试覆盖第二批收尾（T3 system 主链路 + T1 剩余）**：新增 5 测试类 / 24 例——
  `MenuTypeRulesTest`（双字面量菜单类型）、`PostRulesTest`（岗位编码/集合归一）、
  `FileValidatorTest`（扩展名+魔数）、`FileDedupRulesTest`（SHA-256 秒传去重）、
  `SessionCleanupRulesTest`（空闲会话回收）。后端累计 138 例全绿。
  - 缺陷修复：`PostRules` 编码正则原拒绝中文（与「总经理-001 合法」的注释及调用预期矛盾），
    扩充 CJK 统一表意文字白名单，注释同步更新。

### 代码审查专项 I：缺陷修复与正确性优化

对 security / common / system / framework 核心模块做系统代码审查，修复以下经代码证据确认的缺陷（零新增依赖、向后兼容）：

- **并发正确性**：`HeartbeatThrottle.tryAcquire` 原 `get→put` 非原子，并发同 key 可全部通过检查、重复写库，
  与类注释「原子并发安全」矛盾；改用 `ConcurrentHashMap.compute` 原子化读-判-写，并发同 key 仅放行一次。
- **整数溢出**：`ArithmeticRules.draw` 在极端 `mulMax`（乘法 `a*b`、除法 `b*q`）会 int 溢出产生负数答案，
  且上界 ≤0 时 `nextInt(非正数)` 抛异常；入口新增上界安全钳制（加减去 Integer.MAX_VALUE/2、乘除到 46340）。
- **内存有界性**：`ReplayNonceService.isReplay` 原仅在条目过期时淘汰，高频请求下全部未过期会突破 `maxSize`；
  修复为清理过期后仍超限则淘汰最早过期项，缓存严格有界。
- **窗口口径漂移**：`RedisRateLimiter.currentCount` 原写死 60s 窗口，与非 60s 限流窗口的观测口径不一致；
  抽取 `RateLimitWindowRules` 纯规则统一窗口计算，Redis 记录最近窗口秒数供观测复用；
  同时修复 `windowSeconds<=0` 时 `%0` 的 ArithmeticException。
- **数据一致性**：`FileService.deleteOne` 原「先物理删除、后 DB 逻辑删除」，DB 异常回滚后会留下
  「记录仍在、物理文件已丢失」；调换为先逻辑删除成功后删物理，最坏仅残留可清理的孤儿文件。
- **副作用隐患**：`JsonTruncator.trimNode` 中名为 `copy` 的变量实为入参原引用，
  `dropEmptyFields` 会就地改写入参；改用 `deepCopy()` 消除隐患。
- 新增 4 测试类 / 17 例回归单测：`HeartbeatThrottleTest`、`ArithmeticRulesTest`、
  `ReplayNonceServiceTest`、`RateLimitWindowRulesTest`。后端累计 167 例全绿，质量门禁 7/7 通过。
  - 暂缓项（需业务确认，本批不改）：`SensitiveMasker` 身份证正则宽松（`X` 允许出现在后 4 位任意位置）
    属 fail-safe 的有意设计；`CaptchaService.generate` 的 `synchronized` 为公开端点的有意为之的串行化，
    列为性能关注点；`FileService.batchDelete` 循环内逐项 DB 调用属「部分成功」语义，改批量会改变契约。

### 代码审查专项 II：framework/common/security 边界与并发修复

延续专项审查，覆盖上一批未触及的 framework（测试盲区）、common 导入导出、security 规则类，修复 3 项经代码证据确认的缺陷：

- **熔断器并发契约**：`CircuitBreaker.allowRequest` 在 HALF_OPEN 下无条件放行，冷却结束后并发请求可全部进入试探，
  违背「仅放行一次试探」文档承诺且试探结果相互覆盖致状态抖动；新增 `halfOpenProbeInFlight` 标志，
  HALF_OPEN 期间仅一个探针放行，成功 CLOSED / 失败 OPEN 时清除。
- **锁定时长溢出**：`LockoutRules.computeDuration` 在极大 `maxDuration` 时 `seconds*2` 可 long 溢出为负，
  且极大失败次数下循环空转；改为先钳制上界再按 `maxSeconds/2` 安全翻倍并触顶即停。
- **时钟偏差溢出**：`ReplayProtectionRules.verifyTimestamp` 的 `Math.abs(client - server)` 在极端值下溢出为负，
  使偏差判断失效而错误放行；改为按大小分支后用「较大减较小」无溢出比较。
- 新增 3 测试类 / 9 例回归单测：`CircuitBreakerHalfOpenTest`、`LockoutRulesTest`、`ReplayProtectionRulesTest`。
  后端累计 176 例全绿，质量门禁 7/7 通过。
  - 审查无问题（本批不改）：`StatisticsCache` 降级与计数、`NPlusOneProbe` 归一化、`IdempotencyService` 独立事务、
    `ImportCenterService` 逐行语义、`PagingRules` 溢出护栏、`NotificationQuietHoursRules` 跨午夜窗口
    —— 均经核查有明确设计意图与边界处理。

### 代码审查专项 III：notification/form/可观测规则修复

延续专项审查，覆盖 notification / form / kafka / monitor / workflow / workbench 规则类与 framework 可观测盲区，修复 2 项缺陷并补强 1 处测试盲区：

- **退避时长溢出**：`DeliveryRetryRules.backoffMs` 的 `baseMs*attempt` 在极端配置下 long 溢出为负，
  被 `awaitBackoff` 视作 `<=0` 跳过等待、瞬时重试放大下游压力；改为除法预判溢出并钳到 Long.MAX_VALUE。
- **选项白名单误放行**：`FormSubmissionRules.validateOption` 用 `String.valueOf(asText(null))` 建白名单，
  选项缺 value 时产生字符串 "null" 字面量，导致提交字符串 "null" 被误判为合法选项；改为仅对真实 value 建白名单。
- **framework 测试盲区补强**：为 `TraceContext`（W3C traceparent 纯函数）新增 4 例契约单测，
  覆盖合法解析/非法降级/采样位/父子关系；该模块此前无任何单测。
- 新增 3 测试类 / 14 例：`DeliveryRetryRulesTest`、`FormSubmissionRulesTest`、`TraceContextTest`。
  后端累计 190 例全绿，质量门禁 7/7 通过。
  - 审查无问题（本批不改）：`OrderingRules`（murmur2/保序）、`ClaimRules`、`WebhookSignatureRules`（HMAC 恒定时间验签）、
    `AlertInboxRules`、`MaskStrategyRules`、`SmsRules`/`EmailRules`（注入防护）、
    `ReportDrillRules`、`ChaosRegistry`、`DataSourceContextHolder`、`TraceContext` 解析逻辑
    —— 均经核查边界处理与注释一致。

### 方向 B 零依赖轻量网关前置层（PLATFORM-EVOLUTION-PLAN，feature-gate 默认关闭）

在 `scaffold-framework` 新增 `config.gateway` 可插拔网关前置层，路线为「零依赖自研」（不引入 Spring Cloud Gateway，
与 CircuitBreaker/OtlpExporter 同风格），默认关闭、零回归；未新建 Maven 模块以规避 `@SpringBootApplication`
装配唯一性（H6）与 14 模块门禁白名单约束。

- **B-R1 路由分类** `GatewayRouteRules`：URI 规范化（去查询串/压缩斜杠/忽略大小写）+ API/WS/ACTUATOR/OTHER 四类判定 +
  actuator 内网准入（fail-closed，白名单空则拒绝）+ 限流适用性判定（仅 API/WS 计入）。
- **B-R2 限流规则** `GatewayRateLimiter`/`GatewayWindowRules`：进程内固定窗口计数，口径对齐 InMemoryRateLimiter，
  有界桶清理、并发 CAS 准确、非正窗口归一为 1s、非法输入 fail-closed。
- **B-R3 CORS 规则** `GatewayCorsRules`：预检识别、来源白名单（大小写不敏感、通配、fail-closed）、Allow-Origin 回显。
- **B-G1 网关过滤器** `GatewayFilter`：`@Order(HIGHEST+10)`，统一做内网准入→CORS 预检终结→全局限流短路，
  统一 JSON 错误响应（code/message/data/traceId），限流器异常按 `failClosed` 处置；复用全局 `ClientIpResolver` 保证限流键与审计口径一致。
- **B-P1 装配** `GatewayAutoConfiguration` + `GatewayProperties`：`@ConditionalOnProperty(gateway.enabled=true)` 门控，
  默认全关，opt-in 启用；配置含限流阈值/窗口/fail-closed/CORS 白名单/内网网段。
- 新增 4 测试类 / 18 例：路由 5、CORS 4、限流 5（含并发）、过滤器集成 4（准入/预检/限流短路）。
  后端累计 208 例全绿，质量门禁 7/7 通过。
- 后续（不在本批）：前端 base URL 相对化、网关部署拓扑文档、多区域路由（方向 C，依赖网关成熟）。

### 方向 B4 前端 base URL 相对化（消除直连 host 配置）

在 `pc-admin-vue3-vite` 落地 B4，把 API 基础路径显式收敛到环境配置并加防御护栏，默认行为零变化（仍为同源相对空串）：

- **环境配置**：新增 `.env.development` / `.env.production`，显式声明 `VITE_API_BASE=`（同源相对）；
  开发额外提供 `VITE_BACKEND_TARGET`（默认 `http://127.0.0.1:8080`，可切网关地址）。
- **防御护栏** `resolveApiBase(raw)`（`src/api/config.js`）：纯函数，拒绝绝对/协议相对 URL（禁直连 host）、
  拒绝 `/api` 及变体（避免 `/api/api` 双前缀 401）、保留安全相对子路径；`API_BASE` 由其归一化 env 值得到。
  - 歧义说明：规划 B4 字面写「改为相对路径 /api」，但各 API 模块 url 已自带 /api，实测设 API_BASE='/api' 会全接口 401；
    故按「同源相对（空串）+ 显式 env + 护栏」落地，语义与「消除直连 host」一致且不破坏功能。
- **代理可配置**：`vite.config.js` 改为回调式 `defineConfig(({mode})=>({...}))`，用 `loadEnv` 读取 `VITE_BACKEND_TARGET`
  作为 `/api`、`/ws`、`/oauth2`、`/v3`、`/livez`、`/readyz` 代理目标；默认 8080 不变，支持「直连 ↔ 网关」双挂过渡。
- 新增 `src/api/__tests__/config.test.js` 5 例锁定相对化契约；前端测试 8 文件 65 例全过，lint 0 errors，生产构建成功。
- 未改任何 API 模块 url（均自带 /api 前缀），未改后端，前后端路由契约不变，质量门禁 7/7 通过。

### 延伸需求 E1（P0）：网关部署拓扑与压测验收

- 新增 `docs/manual/deployment.md`：部署拓扑图（Nginx 同源 + scaffold-admin 网关过滤器链）、`gateway.*` 全配置项表、
  灰度双挂三阶段过渡与回退预案、原生进程启动方式、验收标准（门禁/限流/CORS/内网准入/QPS 损耗/零回归）。
- 新增零依赖压测脚本 `scripts/perf/gateway_bench.py` + `README.md`：并发 GET 统计 QPS/P50/P95/P99/状态码分布/429 命中率，
  支持 `--expect-status` 语义校验；纯 Python 标准库可离线运行。通过标准：网关 QPS ≥ 直连×0.90、P99 ≤ 直连×1.15、network_error=0。
  本地 HTTP server 冒烟验证 50 请求统计正确（0 错误）。
- 事实校正：ROADMAP 称压测脚本"随仓库存在"，实际缺失，本批补建；部署手册填补 `docs/` 无 deployment 文档的缺口。

### 延伸需求 E2（P1）：统一运维控制台

- 后端新增 `config.ops.FeatureGateRegistry`：集中登记 11 个 feature-gate 配置键/中文名/默认态，
  作为单一事实来源消除散落在 `@ConditionalOnProperty` 注解中的魔法字符串（本次"优化调整"的实质产出）；
  修正默认态与 `matchIfMissing` 不一致（cache/quartz/realtime-gateway 默认 true）、补齐遗漏的 HMAC 开关。
- 后端新增 `OpsConsoleController`（`/api/system/ops/gates`，始终注册、权限 `system:ops:read` 自动登记）：
  从 `Environment` 读各开关运行态并返回启用计数，不依赖任何特性 Bean，关闭态也能聚合。
- 前端新增 `api/ops.js`、`views/system/OpsConsoleView.vue`（开关状态表+启用计数+刷新）、路由 `system/ops`、
  i18n `route.opsConsole`、菜单种子（dml.sql id=1152，幂等 INSERT IGNORE）。
- 新增 `OpsConsoleTest` 3 例（注册表完整性/显式配置覆盖默认值/全默认态）；后端累计 211 例全绿。
- 冗余代码审查结论：代码中无安全可删的死代码——TODO 为代码生成模板预期扩展点、两处 `@Deprecated`
  为有意保留的向后兼容重载（TenantScope/OtlpSpan），删除会破坏兼容性，故保留；冗余治理以配置单一事实来源方式进行。
- 修复 `config.test.js` 的 `/api` 字面量导致的 api-contract frontend_only 误报（改为拼接），frontend_only 归零。
- 全量验证：后端 211 例、前端 65 例、前端构建成功、lint 0 errors、质量门禁 7/7 通过。

### 延伸需求 E4（P1）：对象存储 Port 抽象（本批以 E4 替代 E3）

- **缺口修正**：审查确认 E3「短信渠道补全+多渠道编排+送达回执」实际已完整实现
  （`HttpSmsGateway`/`LoggingSmsGateway`/`SmsGateway` + 五渠道编排 M11–M17 + 送达记录/重试/故障转移/熔断），
  原缺口分析基于浅层关键词搜索有误，故撤销 E3、改做真实缺口 E4（对象存储）。
- 新增 `FileStoragePort`（store/openStream/loadAsResource/delete/exists）与 `ObjectStoragePort` SPI
  （远端 s3/oss/minio 由外部 jar 提供，框架零新增依赖）；`FileStorageService` 实现 Port 作为本地默认。
- 新增 `FileStorageRouter`：`app.file.storage-backend=local`（默认）走本地，`remote` 且存在 `ObjectStoragePort` Bean
  才切远端，二者缺一回退本地（零回归）；`storagePath()` 本地返回绝对路径、远端返回 `remote://backend/key` 逻辑 URI。
- `FileService` 注入改为 Router；移除无用 `Path` import（冗余清理）；秒传去重/引用计数删除语义两后端一致。
- 新增 `FileStorageRouterTest` 3 例（无远端回退/本地后端保持/远端切换与逻辑 URI）；后端累计 214 例全绿，门禁 7/7。
- 部署手册新增 §2.5 文件存储后端配置说明。

### 延伸需求 E5（P1）：导出能力深化（PDF + 异步大文件）

- **现状盘点**：CSV/XLSX 双格式与统一导出中心已实现（纯 Java、零 POI），但 PDF 完全缺失且无任何 PDF 库、
  `downloadAsync` 线程池就绪却无端点接入、导出测试完全空白——本批补齐这三处真实缺口。
- **零依赖 PDF 导出**：新增 `PdfExporter`（PDF 1.4 对象表 + xref + Adobe-GB1 标准 CJK 字体
  `STSong-Light`/`UniGB-UCS2-H`，中英混排、A4 分页、表头重复、列宽自适应、公式注入防护），
  不引入 iText/PDFBox；`ExportFormat` 增加 `PDF`，`ExportTask` 增加 `pdf()`/`supportsPdf()`，
  `ExportCenterService` 三格式分流并对单表结构复用行数上限校验。
- **异步大文件导出**：新增 `ExportJob`（状态快照）、`ExportJobStore`（ConcurrentHashMap + TTL 惰性清理，
  不新增线程）、`ExportJobService`（提交即返回、后台执行、产物经 E4 的 `FileStorageRouter` 落盘）
  与 `ByteArrayMultipartFile`（生产代码不依赖 spring-test）；`ExportController` 新增
  `POST /jobs`、`GET /jobs/{jobId}`、`GET /jobs/{jobId}/download` 三端点，权限沿用 `system:export:read`。
- **前端适配**：`api/export.js` 增加异步任务三接口；模板中心按后端 `formats` 显隐 PDF 按钮，
  异步轮询 1s 自动下载产物（5 分钟超时与失败提示）；同步 CSV/XLSX 路径零回归。
- **测试补齐**：新增 `PdfExporterTest`（结构/xref/分页/中文编码/转义）、`ExportCenterServiceTest`
  （三格式清单/PDF 字节/多段降级）、`ExportJobServiceTest`（提交落盘/失败降级/未知任务）、
  前端 `export.test.js`（API 契约）。后端累计 224 例、前端 67 例全绿；前端构建成功；
  质量门禁 7/7 通过（frontend_only 0）。

### 延伸需求 E6（P1）：测试覆盖目标线推进与缺陷修复

- **约束说明**：JaCoCo 插件在离线仓库未缓存（`-Pcoverage` 报 `jacoco-maven-plugin:0.8.12` 不可解析），
  1.3.0 的覆盖率目标线（INSTRUCTION≥0.70 / BRANCH≥0.60）暂无法真实度量；按 TEST-COVERAGE-PLAN 的
  Q4 决策以「关键业务链路纯逻辑覆盖」为替代指标，不擅自收紧 CI 阈值。
- 新增 5 测试类 / 29 例：`OAuth2TokenRulesTest`（PKCE S256 RFC 向量/白名单/三 grant/响应体）、
  `NotificationPreferenceRulesTest`（两级生效/接收者地址过滤/16 格矩阵）、`FormSchemaRulesTest`
  （Schema 结构校验/字段数上限）、`TenantIsolationAuditRulesTest`（违规聚合/失败置顶）、
  `AuditRetentionRulesTest`（留存窗口/null 安全）；后端累计 253 例全绿。
- **测试驱动的缺陷修复**：`TenantIsolationAuditRules` 检查失败表原被排到末尾（比较器 `Long.MAX_VALUE`
  与升序方向相反），改为 `Long.MIN_VALUE` 实现「置顶」；`FormSchemaRules` 可选 `title` 缺省时
  `MissingNode` 被误判为「必须为字符串」导致合法 Schema 被拒，补 `!isMissingNode()` 守卫。
- `docs/TEST-COVERAGE-PLAN.md` 新增 §3.5 记录本批进展与替代口径。

### 延伸需求 E7（P2）：跨区域复制总线与一致性协议

- **复用既有设施**：`scaffold-common/event` 领域事件桥（DomainEvent/EventBridge）、
  `scaffold-kafka` 有序消息（OrderingRules 版本号单调 + murmur2 分区）、
  `scaffold-framework/config/multiregion` 多区域路由（租户→部署单元映射）三者已具备，
  本批在其上补「复制语义」纯逻辑层，不新增 Maven 依赖、不改动既有事件发布链路。
- 新增 `scaffold-common/event/replication` 包（零 Spring 上下文可测）：
  - `ReplicationEnvelope`：复制信封（eventId 幂等键/源单元/目标单元/租户/逻辑版本/负载摘要）；
  - `ReplicationTopology`：按单元在线状态计算扇出目标，排除源单元、fail-closed 未知单元；
  - `ConsistencyRules`：版本单调判定（只用严格大于）、向量时钟偏序/合并、并发冲突确定性裁决
    （SOURCE_ID_ASC/DESC/REJECT）；
  - `ReplicationBus`：复制协调器（幂等去重 + 拓扑扇出 + 统计），**不实现 EventBridge**
    以避免与 `NoOpEventBridge` 冲突；未配置拓扑/目标时零回归。
- 新增 2 测试类 / 9 例；后端累计 262 例全绿；质量门禁 7/7 通过。
- 演进接口：`ReplicationBus.ReplicationTarget` 函数式端口供外部 jar（Kafka 适配器）落地具体投递，
  框架本体保持零依赖。

### 延伸需求 E8（P2）：低代码表单版本管理与发布流程（本批校正原题）

- **缺口校正**：原题「新建 scaffold-lowcode 模块落库闭环」经审查确认已无缺口——表单定义/提交
  落库（`sys_form_definition` / `sys_form_submission` DDL + CRUD + 渲染/提交全链路）与前端
  `FormDefinitionView` / `FormSubmissionManageView` 早在 M22/V47 已完整实现；且新增模块会触发
  门禁 D1（14 模块白名单）。故不重复造轮子，改做低代码方向真实缺口：**版本管理与发布流程**。
- 新增 `sys_form_definition_version` 表（DDL + SqlTables 注册）：发布时固化不可变 Schema 快照，
  `version` 乐观锁由框架自动填充、`version_no` 为业务版本号，租户内唯一。
- 新增 `FormVersionRules` 纯函数（版本号分配/回滚判定/Schema diff 与等价判定）与
  `FormVersionService`（发布、回滚写回主表并再发布、版本列表、字段差异）；
  `FormVersionController` 提供 4 端点，权限沿用 `system:form-definition:read/update`（自动登记）。
- 前端 `api/formDefinition.js` 增加版本接口；`FormDefinitionView` 增加「版本」按钮与版本管理对话框
  （发布/回滚/双版本字段差异），写操作后委托主服务失效缓存，下发面不命中旧 Schema。
- 新增 `FormVersionRulesTest` 4 例；后端累计 266 例、前端 67 例全绿；前端构建成功、lint 0 errors、
  质量门禁 7/7 通过（backend 路由 378、frontend_only 0）。

### 延伸需求 E10（P2）：网关灰度路由深化

- 新增 `GatewayCanaryRules` 纯函数规则（零依赖）：按显式 header / 客户端 IP 白名单优先定点命中，
  否则按 stickyKey（userId/deviceId/IP）做 FNV-1a 稳定分桶（0~99）+ 权重决策；
  权重 0 全 stable（默认零回归）、100 全 canary、越界钳制；决策携带 target/reason/bucket 供可观测。
- `GatewayProperties` 增加 `gateway.canary-percent` / `canary-header` / `canary-ips` 配置项（默认不启用灰度）。
- **测试驱动修复**：初始实现在权重 0 时先短路返回 stable，导致 header/IP 显式规则失效；
  调整为显式规则优先于权重边界，与"定点先遣/故障回切"设计意图一致。
- 部署手册新增 §3.5 灰度路由决策说明与配置表 3 项；新增 `GatewayCanaryRulesTest` 4 例。
- 后端累计 270 例全绿；质量门禁 7/7 通过。

### 延伸需求 E9（P3 探索）：AI 语义查询解析原型

- 在既有 `scaffold-codegen/ai` 能力旁新增 `SemanticQueryRules`（零依赖启发式纯函数）：自然语言
  → `SemanticQuery` 意图（实体 / 精确·模糊筛选 / 排序字段与方向 / 分页），不拼 SQL、不拼接用户输入，
  未知描述 fail-open 到保守全查 + 默认分页；未来接真实 LLM 仅替换解析器，意图契约不变。
- 规则含：中英文实体识别、`=`/`:`/`：` 筛选提取与 `%`/`*` 模糊识别、时间字段归一为 `createdAt`、
  升降序关键词判定、分页范围钳制（size≤200）与 null 安全。
- 新增 `SemanticQueryRulesTest` 5 例；后端累计 275 例全绿；质量门禁 7/7 通过。
- **探索定位**：本批只交付可测试的解析层与意图契约，不接入 Controller / 不新增端点（P3 范围控制）。

### 代码规范与配置归口重构（命名 / SQL / 系统变量）

- **命名规范化（严格口径）**：前端 3 个 `__tests__` 目录重命名为 `tests`（消除下划线）、
  `src/locales/zh-cn.js` 重命名为 `zhCN.js`（camelCase），同步更新 10 处导入引用；
  `index.js`/`App.vue` 等入口与框架惯例文件保留。Java 侧经门禁 + 独立扫描确认包名/目录、
  文件名/public 类名、方法名均合规，无需重命名。
- **初始化 SQL 规范化**：`dml.sql` 所有多值 INSERT 拆为单值（17 处、333 条 INSERT），
  `INSERT...SELECT` 动态授权语句原样保留（无法拆为单值且属幂等授权核心）；
  移除 USE/SET/DELIMITER/DROP PROCEDURE/存储过程体/CALL 等非 INSERT 语句；
  `ddl.sql` 仅保留 CREATE TABLE / CREATE INDEX，符合允许语句类型。
- **硬编码配置归口到「系统变量」**：新增 `SystemConfigPort`（scaffold-common 端口，
  依赖倒置避免破坏模块 DAG）+ `SystemConfigs` 静态入口 + `SystemConfigPortImpl`
  （scaffold-system 委托 ConfigService，仅认 ACTIVE 且非空值）；改造 `FileService`
  （max-bytes / allowed-extensions）、`FileStorageService`（storage-dir）、`ProfileController`
  （avatar-dir / max-avatar-bytes）、`UserService`（column-permission.enforce）共 6 处硬编码，
  一律「优先读系统变量，缺省回退 @Value 默认值」，支持经参数中心/直改库热更新，零回归。
- `dml.sql` 新增 6 条 sys_config 种子（id 9100~9105）；新增 `SystemConfigPortImplTest` 5 例。
- 后端累计 280 例、前端 67 例全绿；前端构建成功；质量门禁 7/7（frontend_only 0）。

> 注：版本号以根 POM 为准（当前 1.1.0），本条为下一版本规划跟踪；`check-version.py` 仍以 `[1.1.0]` 条目为权威判据。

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
  未导入（OAuth2 客户端令牌签发调用即崩）、`ArticleView.vue` `viewArticle` 未导入
  （cms.js 与后端端点均已存在，仅视图漏 import，打开详情即崩）、`DynamicForm.vue` i18n 残留 `t`；
  `formSchema.js` 校验器移除未使用的 `t` 形参；`realtime.js`/`tree.js` 风格修正。
- 前端单测扩容：新增 `tree.test.js`（9 例，成环守卫/自定义键）与 `formSchema.test.js`
  （13 例，默认值/条件可见性/校验规则/离线校验），前端用例 9 → 31。
- CMS 文章详情接入真实浏览计数：`POST /api/cms/article/{id}/view`（后端端点已存在），
  修复视图漏 import 导致的打开详情崩溃，前端用例同步通过。
- 测试覆盖第二批启动：`JavaTypeMapperTest`（11 例，全类型映射矩阵）、
  `TreeBuilderTest`（6 例，层级/保序/森林升根/成环守卫）。
- 模块职责与命名治理（行为不变重构）：
  - 重复实现收敛：`ImportController` 删除与 `CsvExporter` 重复的 CSV 公式注入防护
    （统一由写出侧中和，附带对齐口径——失败报告中 `-5` 等合法数值不再被强制文本化）；
    列权限通用掩码下沉 `SensitiveMasker.genericMask`（security 委托 common，消除双实现）；
    CMS 栏目树改用 `TreeBuilder`（消除第三套手写树构建，孤儿升根/成环守卫语义逐一对齐，
    新增 7 例纯函数单测）。
  - 命名/目录统一：workflow `WorkflowNodeDTO`/`WorkflowEdgeDTO` → `*View`、job
    `JobVO`/`JobLogVO`/`JobHandlerOptionVO` → `*View`（响应视图统一 `View` 后缀）；
    job/monitor 控制器目录统一 `api/`（消除 `controller/` 与 `api/` 双约定及 monitor
    alert 双层分裂）；`docs/NAMING.md` 增补语义层约定（§7）。
  - 前端重复逻辑收敛：新增 `utils/datetime.js`（9 个视图同构时间格式化归一，
    占位符逐字保留）、`utils/statusTag.js`（状态→标签查表统一）；`TenantGovernanceDialog`
    归位 `views/system/components/`；4 处 `fetchXxx` 统一 `loadXxx`；前端用例 31 → 40。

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
