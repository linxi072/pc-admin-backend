# 缺陷修复与优化验证手册

> 适用范围：`pc-admin-backend`（java-admin-framework + pc-admin-vue3-vite）。i18n 引擎与 pc-admin-ui 组件库已移除。
> 目的：为每轮缺陷修复与后续优化提供**可执行的验证步骤**与**预期结果**，确保行为兼容、回归可追溯。

---

## 1. 验证环境前置

| 项 | 命令 | 预期 |
|---|---|---|
| Java | `java -version` | JDK 17 |
| Maven | `mvn -version` | 3.x（离线需本地仓库已缓存依赖；本项目使用 Spring Boot 3.3.4 parent） |
| Node | `node -v && npm -v` | Node 18+ / npm 9+ |
| Python | `python3 --version` | 3.10+（门禁脚本零第三方依赖） |

后端 Maven 可执行文件若不在 PATH，可使用本地安装：`/Users/athena/Documents/localRepository/maven/bin/mvn`（按实际环境替换）。

---

## 2. 快速全量回归（推荐每次提交前执行）

```bash
# 后端：编译 + 测试 + 静态门禁
cd java-admin-framework
mvn -q clean test                       # 预期 BUILD SUCCESS，Tests run 全部 Failures=0 Errors=0
python3 scripts/check-all.py            # 预期 check-all EXIT=0，8/8 通过

# 前端：规范 + 单测 + 构建
cd ../pc-admin-vue3-vite
npm run lint                            # 预期 0 errors
npm test                                # 预期 Test Files 10 passed / Tests 73 passed
npm run build                           # 预期 ✓ built in ...s
```

> 门禁 `no-procedure`（禁止数据库端存储过程/函数定义与调用）与 `gate-tests`（门禁脚本单测）已计入上述 8 步。
> 单独复核：`python3 scripts/check-no-procedure.py`、`python3 scripts/tests/test_check_no_procedure.py`。

---

## 3. 分模块验证清单

### 3.1 质量门禁 / 接口契约

**优化目标**：契约扫描覆盖类级 `@RequestMapping` 数组形式、前端拼接 URL 与反引号模板串 `${...}`；
在路径口径之外按 `(method, path)` 比对 `request/requestRaw`、axios sugar 与本地 helper；
`frontend_only`、`method_mismatch` 均归零，排除 `src/api/tests/` 夹具目录避免假 ID 误报。
**验收标准**：`python3 scripts/check-api-contract.py --strict` → `EXIT=0`，输出 `frontend_only 0；method_mismatch 0；duplicate 0`。

```bash
cd java-admin-framework
python3 scripts/check-api-contract.py --strict
# 预期末行：[check-api-contract] EXIT=0
# 预期汇总：后端路由 389 条；前端路径 299 条；方法级调用 353 条；frontend_only 0；method_mismatch 0；duplicate 0
# 参考：backend_only 36 条（修复前 144），剩余为 OAuth2/探针/未接入端点
python3 scripts/check-all.py --strict
# 预期 check-all EXIT=0（契约步升级为阻断同样通过）
python3 scripts/tests/run_all.py
# 预期 33 例门禁脚本单测全过（契约扫描 8 + 存储过程禁用 13 + 前端分页/搜索一致性 8 + 导出一致性 4）
```

### 3.2 安全模块（JWT 租户 / 验证码 / 防重放 / 登录锁定）

**优化目标**：验证码容量上限配置化、并发容量控制原子化；补充离线单测。
**验收标准**：CaptchaServiceTest 5 例全过（含并发容量用例）；对外方法签名不变。

```bash
cd java-admin-framework
mvn -q -pl scaffold-security -am test
# 预期 CaptchaServiceTest、PasswordPolicyTest 全部通过
```

配置项：`auth.captcha.max-pending`（默认 1024），小于 1 时按 1 处理。

### 3.3 公共模块（幂等 / 游标分页）

**验收标准**：幂等过期记录在读路径被兜底清理；非法游标返回 400 而非 500。

```bash
cd java-admin-framework
mvn -q -pl scaffold-common -am test
# 预期 ResultTest / CircuitBreakerTest 全部通过
```

### 3.4 业务模块（任务日志 / 工作流委派 / 角色权限）

**验收标准**：多租户下任务日志非空（租户条件单一来源）；委派办结后任务回到原审批人；角色权限变更后持有者旧令牌即时失效。

```bash
cd java-admin-framework
mvn -q test       # 全模块回归
python3 scripts/check-permission.py   # 预期 EXIT=0（菜单权限码 ⊆ 接口权限码）
```

### 3.5 前端核心（401 / 路由鉴权 / 实时通道）

**优化目标**：路由鉴权决策抽取为纯函数，补 13 例单测防 fail-open 回归。
**验收标准**：`authGuard.test.js` 13 例全过。

```bash
cd pc-admin-vue3-vite
npm test    # 预期 Test Files 7 passed / Tests 60 passed
npm run build
```

### 3.6 第三轮优化：游标 / 幂等规则 / Result 拆包（纯函数测试补强）

**优化目标**：为三个高频核心纯函数补齐契约测试，锁定行为防回归。
**验收标准**：后端 common 模块 45 例全过（新增 CursorCodecTest 7 例 + IdempotencyRulesTest 7 例）；前端 60 例全过（新增 result.test.js 7 例）。

| 模块 | 测试锁定点 | 行为兼容性 |
|---|---|---|
| `CursorCodec` | 空列表编码、多值往返、null 空段、非法 base64 降级首页、URL 安全字符集 | 未改 `encode/decode` 实现，纯测试 |
| `IdempotencyRules` | 键长度边界、URL 安全字符、作用域优先级、SHA-256 指纹敏感性、状态机 PROCEED/REPLAY/CONFLICT/MISMATCH | 未改规则实现，纯测试；注释说明「指纹算法变更会破坏历史记录，需单独评估」 |
| 前端 `result.js` | 成功码 `"0"` 与 `0` 双兼容、`ResultError` 携带 code/data、失败默认文案 | 未改拆包实现，纯测试 |

```bash
cd java-admin-framework
mvn -q -pl scaffold-common -am test    # 预期 CursorCodecTest / IdempotencyRulesTest 全过
cd ../pc-admin-vue3-vite
npm test                                 # 预期 Test Files 7 passed / Tests 60 passed
```

---

## 3.6a 覆盖率第二批（TEST-COVERAGE-PLAN 1.2.0）

**优化目标**：补齐安全核心与公共件的纯规则单测，推进后端测试覆盖。
**验收标准**：新增 37 例（7 测试类）全过；后端累计 114 例全绿；CI 阈值维持起步线不变。
**决策记录**：Q1 选覆盖率第二批；Q2 网关层后续走零依赖自研路线（本批不涉及）；Q3 不改 CI 阈值；Q4 集成测试用纯单测 + 内存 fake（零新依赖）；Q5 不涉及前端。

| 测试类 | 模块 | 锁定的契约（输入输出/边界/异常） |
|---|---|---|
| `TokenVersionRulesTest` | security | claim 缺失默认版本 1；版本 `>=` 判定（人为下调不锁死）；库中版本 null（用户删除）一律失效；TTL 边界含等号 |
| `SessionLimitRulesTest` | security | maxSessions<=0 不限制；达上限按 REJECT/EVICT_OLDEST 策略；淘汰按登录时间升序、同时间按最近使用兜底；不修改入参 |
| `DataScopeResultTest` | security | fail-closed 的 SELF 兜底；ofOrgs 返回不可变副本；空集合降级 ALL；SELF 机构集合为空 |
| `RateLimiterTest` | security | 固定窗口计数与重置；不同 key 独立；并发放行不超阈值（50 线程/max=20）；Deny 恒拒绝（fail-closed） |
| `IdempotencyRecordRulesTest` | common | 容错查询：非法状态/用户 ID 忽略（返回 null）；scope/keyword 截断；时间窗默认值与倒置钳制；null 不过期 |
| `TenantContextTest` | common | 未设置时 requireTenantId 抛异常（严格模式）；嵌套作用域恢复（含异常路径）；旁路需先设上下文；线程隔离 |

### 3.6b 覆盖率第二批收尾（T3 system + T1 剩余）

**验收标准**：新增 24 例（5 测试类）全过；后端累计 138 例全绿；修复 PostRules 中文编码缺陷 1 处。

| 测试类 | 模块 | 锁定的契约（输入输出/边界/异常） |
|---|---|---|
| `MenuTypeRulesTest` | system | 后端全名 CATALOG/MENU/BUTTON 与前端单字母 C/M/B 双字面量兼容；大小写敏感；null/空白拒绝 |
| `PostRulesTest` | system | 编码 trim 归一、中文/字母/数字/_/- 合法、空白与特殊字符拒绝；岗位集合去重保序、上限 10（去重后计数） |
| `FileValidatorTest` | system | 扩展名小写归一与白名单；png/jpg/gif/webp/pdf 魔数校验；不足 4 字节判损坏；未知类型按扩展名放行 |
| `FileDedupRulesTest` | system | SHA-256 摘要（含空内容常量）；64 位十六进制校验；批量 ID 去重保序；refCount≤1 才删物理文件 |
| `SessionCleanupRulesTest` | security | last_used 优先/issued 兜底；无基准保守不回收；禁用阈值不回收；恰好等于超时不回收 |

**缺陷修复**：`PostRules` 正则原仅允许 `[A-Za-z0-9_-]`，与类注释「总经理-001 这类中文编码合法」矛盾——
中文岗位编码被误拒。扩充为 `[\u4e00-\u9fffA-Za-z0-9_-]`，同步更新类/字段注释；测试锁定。

```bash
cd java-admin-framework
mvn -q test    # 预期 138 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0
```

> 注：JaCoCo 插件在离线仓库不可用，`mvn jacoco:report` 会报 `No plugin found for prefix 'jacoco'`；
> 覆盖率数值以 CI（联网环境）的 coverage-gate 为准，本批不改其阈值。

### 3.6c 代码审查专项：缺陷修复与正确性优化

**验收标准**：新增 17 例（4 测试类）全过；后端累计 167 例全绿；质量门禁 7/7 通过。每项修复均由代码证据确认，并配回归单测锁定契约。

| 缺陷 / 优化 | 生产类（模块） | 根因 | 修复后契约（改动前 → 改动后） | 回归测试 |
|---|---|---|---|---|
| 并发重复放行（写放大） | `HeartbeatThrottle`（security） | `get→put` check-then-act 非原子，并发同 key 全部通过检查 | 并发同 key 可多次返回 true → 仅一次 true（compute 原子读-判-写） | `HeartbeatThrottleTest` |
| 整数溢出 / 非法参数 | `ArithmeticRules`（security） | 极端 mulMax 时 `a*b`、`b*q` int 溢出为负；上界≤0 抛 IllegalArgumentException | 负数答案/抛异常 → 上界钳制后答案恒正、算式自洽、非法归一为 1 | `ArithmeticRulesTest` |
| 缓存上限突破 | `ReplayNonceService`（security） | 仅过期时淘汰，全未过期时无界增长 | size 可超 maxSize → 严格 ≤ maxSize（淘汰最早过期项） | `ReplayNonceServiceTest` |
| 窗口口径漂移 / 除零 | `RedisRateLimiter` / `RateLimitWindowRules`（security） | currentCount 写死 60s；windowSeconds≤0 时 `%0` | 观测与实际窗口不一致/抛异常 → 统一规则、记录最近窗口、归一为 1s | `RateLimitWindowRulesTest` |
| 删除数据不一致 | `FileService`（system） | 先物理删后 DB 删，DB 回滚后「记录存在但文件丢失」 | 可能的文件丢失 → 最坏仅残留可清理孤儿文件（先逻辑删后物理删） | （集成语义，代码审查 + 既有测试守护） |
| 入参被改写隐患 | `JsonTruncator`（common） | `copy` 实为入参原引用，dropEmptyFields 就地改写 | 入参节点被修改 → deepCopy 后入参不变 | （既有审计测试守护） |

**改动前后对比要点**：

- 全部改动零新增依赖，方法签名与对外行为保持兼容（仅修复异常/错误路径与并发正确性）。
- 未改项（需业务确认）：`SensitiveMasker` 身份证正则宽松属 fail-safe 有意设计；`CaptchaService.generate` 的 synchronized 为公开端点有意为之的串行化；`FileService.batchDelete` 逐项 DB 调用属「部分成功」语义，改批量会改变契约。

```bash
cd java-admin-framework
mvn -q test    # 预期 167 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，7/7 通过
```

### 3.6d 代码审查专项 II：framework/common/security 边界与并发修复

**验收标准**：新增 9 例（3 测试类）全过；后端累计 176 例全绿；质量门禁 7/7 通过。

| 缺陷 | 生产类（模块） | 根因 | 修复后契约（改动前 → 改动后） | 回归测试 |
|---|---|---|---|---|
| HALF_OPEN 并发多放行 | `CircuitBreaker`（common） | `allowRequest` 在 HALF_OPEN 无条件 true，并发探针全部进入、结果互相覆盖 | 冷却后 n 个请求全部试探 → 仅一个探针放行，其余快速失败 | `CircuitBreakerHalfOpenTest` |
| 锁定时长溢出/空转 | `LockoutRules`（security） | 极大 maxDuration 时 `seconds*2` long 溢出为负，极大失败次数循环空转 | 可能为负时长 → 先钳制上界再安全翻倍、触顶即停、恒非负 | `LockoutRulesTest` |
| 时钟偏差溢出 | `ReplayProtectionRules`（security） | `Math.abs(client-server)` 极端值溢出为负，偏差判断失效 | 极端偏差被错误放行 → 按大小分支用无溢出差值判定 | `ReplayProtectionRulesTest` |

**改动前后对比要点**：

- 三处均为异常路径/并发正确性修复，正常路径行为不变，方法签名与对外契约兼容。
- `CircuitBreaker` 新增 `halfOpenProbeInFlight` 标志，仅在 HALF_OPEN 期间生效，成功/失败/复位三条出口均清除，不影响 CLOSED 无限放行与 OPEN 快速失败语义。
- 经审查确认无问题、本批不改：`StatisticsCache`（降级与计数）、`NPlusOneProbe`（归一化）、`IdempotencyService`（独立事务）、`ImportCenterService`（逐行语义）、`PagingRules`（溢出护栏）、`NotificationQuietHoursRules`（跨午夜窗口）。

```bash
cd java-admin-framework
mvn -q test    # 预期 176 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，7/7 通过
```

### 3.6e 代码审查专项 III：notification/form/可观测修复与盲区补强

**验收标准**：新增 14 例（3 测试类）全过；后端累计 190 例全绿；质量门禁 7/7 通过。

| 缺陷/盲区 | 生产类（模块） | 根因 | 修复后契约（改动前 → 改动后） | 回归测试 |
|---|---|---|---|---|
| 退避时长溢出 | `DeliveryRetryRules`（system） | `baseMs*attempt` 极端配置下 long 溢出为负，被 awaitBackoff 视作 <=0 跳过等待 | 溢出负值致瞬时重试 → 钳到 Long.MAX_VALUE，退避恒非负 | `DeliveryRetryRulesTest` |
| 选项白名单误放行 | `FormSubmissionRules`（system） | `String.valueOf(asText(null))` 把缺失 value 变成字符串 "null" 混入白名单 | 提交字符串 "null" 被误判合法 → 仅为真实 value 建白名单 | `FormSubmissionRulesTest` |
| 测试盲区补强 | `TraceContext`（framework） | framework 模块此前无任何单测，W3C traceparent 解析契约无回归守护 | 无覆盖 → 4 例覆盖合法解析/非法降级/采样位/父子关系 | `TraceContextTest` |

**改动前后对比要点**：

- 两处均为异常/边界路径修复，正常路径行为不变，方法签名与对外契约兼容。
- `TraceContext` 仅新增测试，未改生产代码；确认其解析、全零拒绝、采样位与父子 span 语义符合 W3C 规范。
- 经审查确认无问题、本批不改：`OrderingRules`、`ClaimRules`、`WebhookSignatureRules`、`AlertInboxRules`、
  `MaskStrategyRules`、`SmsRules`/`EmailRules`、`ReportDrillRules`、`ChaosRegistry`、`DataSourceContextHolder`。

```bash
cd java-admin-framework
mvn -q test    # 预期 190 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，7/7 通过
```

### 3.6f 方向 B 零依赖轻量网关前置层（feature-gate 默认关闭）

**功能范围与优先级**（承接 PLATFORM-EVOLUTION-PLAN 方向 B）：

| 优先级 | 功能 | 输入 → 输出 | 边界 / 异常处理 | 集成约定 |
|---|---|---|---|---|
| P0 | B-R1 路由分类 | URI → API/WS/ACTUATOR/OTHER + 是否限流 + actuator 准入 | null/空/查询串/大小写/重复斜杠；白名单空 fail-closed | 纯函数，过滤器复用 |
| P0 | B-R2 限流 | key+max+window → 放行/拒绝 | max≤0 拒绝；窗口≤0 归一 1s；key 空拒绝；并发 CAS | 口径对齐 InMemoryRateLimiter |
| P0 | B-G1 前置过滤器 | 请求 → 透传/403/429 短路 | 默认关闭；限流异常按 failClosed；错误响应统一 JSON | `@Order(HIGHEST+10)`，鉴权前 |
| P1 | B-R3 CORS | origin/method → 预检终结/Allow-Origin | 大小写不敏感/通配/白名单空拒绝 | 纯函数 |
| P1 | B-P1 装配 | `gateway.*` → Bean | 默认关闭，opt-in | `@ConditionalOnProperty` |

**验收标准**：新增 4 测试类 / 18 例全过；后端累计 208 例全绿；质量门禁 7/7 通过。

| 测试类 | 覆盖契约 |
|---|---|
| `GatewayRouteRulesTest` | 四类路由、URI 规范化、限流适用性、actuator 内网准入 fail-closed |
| `GatewayCorsRulesTest` | 预检识别、来源白名单（大小写/通配）、Allow-Origin 回显、非法拒绝 |
| `GatewayRateLimiterTest` | 固定窗口计数/重置、key 隔离、非法输入、非正窗口归一、并发不超上限 |
| `GatewayFilterTest` | actuator 公网拒绝/内网放行、CORS 预检终结、限流 429 短路（无真实容器） |

**关键逻辑与前后对比**：

- **默认零回归**：`gateway.enabled=false`（默认）→ 不注册 `GatewayFilter` Bean，链路与旧版完全一致；此前无网关能力 → 置 true 后启用准入/限流/CORS。
- **限流键口径一致**：注入全局 `ClientIpResolver`，网关限流键 = 后端审计 IP，避免「按 A 限流、按 B 审计」错位。
- **内网准入 fail-closed**：actuator 白名单为空或 IP 为空 → 拒绝；非 actuator 不受限。
- **预检终结**：合法来源的 OPTIONS 由网关直接回 204 并写 CORS 头，不转发业务；非法来源 403。
- **错误响应同形**：`{"code","message","data":null,"traceId"}`，与 `Result` 契约一致；traceId 做转义防注入。
- **无新增 Maven 模块**：落在 `scaffold-framework/config/gateway`，规避 H6 装配唯一性与 14 模块门禁白名单约束；零外部依赖。

**opt-in 配置示例**（写入 `application-prod.yml`，仅在需要网关前置层时开启）：

```yaml
gateway:
  enabled: true
  rate-limit-max: 120          # 单 IP 每窗口最大请求数；<=0 关闭限流
  rate-limit-window-seconds: 60
  fail-closed: true            # 限流器异常时拒绝
  allowed-origins:             # 为空则不处理 CORS
    - https://admin.example.com
  internal-cidrs:              # actuator 内网网段前缀
    - 127.
    - 10.
    - 192.168.
```

**后续（不在本批）**：前端 base URL 相对化、网关部署拓扑文档、多区域路由（方向 C，依赖网关成熟）。

```bash
cd java-admin-framework
mvn -q test    # 预期 208 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，7/7 通过
```

### 3.6g 方向 B4 前端 base URL 相对化

**目标**：消除直连后端 host 配置，API 基础路径统一为同源相对；默认行为零变化（空串），与轻量网关「双挂过渡」兼容。项目位置 `pc-admin-vue3-vite`。

**歧义澄清**：规划 B4 字面写「base URL 改为相对路径 `/api`」，但各 API 模块 url 已自带 `/api` 前缀，实测 `API_BASE='/api'` 会拼出 `/api/api/...` 导致全接口 401；故按「同源相对（空串）+ 显式 env 配置 + 防御护栏」落地，语义与「消除直连 host」一致且不破坏功能。

| 改动 | 文件 | 改动前 → 改动后 | 验证 |
|---|---|---|---|
| 环境配置 | `.env.development` / `.env.production`（新增） | 无 env 文件、base 靠注释约定 → 显式 `VITE_API_BASE=`（空=同源相对），dev 另有 `VITE_BACKEND_TARGET` | 构建读取正常 |
| 相对化护栏 | `src/api/config.js` | 硬编码 `API_BASE=''` → `resolveApiBase(raw)` 纯函数 + env 驱动 `API_BASE` | `config.test.js` 5 例 |
| 代理可配置 | `vite.config.js` | `defineConfig({...})` 代理目标硬编码 8080 → 回调式 `loadEnv` 读取 `VITE_BACKEND_TARGET`，默认仍 8080 | 生产构建成功 |
| 测试 | `src/api/__tests__/config.test.js`（新增） | 无 → 5 例锁定相对化契约 | 前端 8 文件 65 例全过 |

**护栏契约**（`resolveApiBase`）：

- null/undefined/空白/非字符串 → `''`；绝对 URL（`http(s)://`）与协议相对（`//`）→ `''`（禁直连 host）；
- `/api` 及 `/api/`、`/API` → `''`（避免 `/api/api` 双前缀 401）；
- 安全相对子路径（如 `/console`、`/gateway/`）→ 去尾斜杠后保留（支持网关子路径部署）。

**集成约定**：未改任何 API 模块 url（均自带 `/api`）、未改后端、前后端路由契约不变；dev 代理 `VITE_BACKEND_TARGET` 默认 8080，切网关只改 env，前端请求路径不变，实现「直连 ↔ 网关」双挂过渡。

```bash
cd pc-admin-vue3-vite
npm run lint    # 预期 0 errors（历史 warnings 为非本批）
npm test        # 预期 8 文件 / 65 例全过
npm run build   # 预期 built in ~13s，产物完整
cd ../java-admin-framework
python3 scripts/check-all.py   # 预期 EXIT=0，7/7 通过（前端路由未改，api-contract 不受影响）
```

**后续（不在本批）**：网关部署拓扑文档（B5）、多区域路由（方向 C）。

### 3.6h 任务 DAG 规则单测补强

**目标**：为 `scaffold-job`（14 个模块中唯一零测试模块）补上 DAG 核心契约回归，防止环检测/拓扑序错误导致任务死锁或漏触发。

**验收标准**：`JobDagRulesTest` 12 例全过；后端累计 368 例全绿；质量门禁 8/8 通过。

| 契约 | 覆盖点 |
|---|---|
| `parseDependsOn` / `serializeDependsOn` | 去重保序、非数字元素忽略、非法输入返空、空列表序列化为 null、往返一致 |
| `validateDependencies` | 合法/空/null 输入放行、自依赖与不存在依赖抛 `BusinessException`、`existingIds=null` 跳过存在性检查 |
| `hasCycle` / `topologicalOrder` | 直接自环与多跳回边检出、无环放行、`depsOf` 返回 null 安全降级、依赖前置于被依赖任务、集合外依赖忽略 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-job -am test -Dtest=JobDagRulesTest -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 12, Failures: 0, Errors: 0
mvn -o test          # 预期 368 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，8/8 通过
```

### 3.6i 告警规则单测补强

**目标**：为 `scaffold-monitor`（此前零测试模块）补齐告警口径回归，防止阈值/排序/计数错误误导排障。

**验收标准**：`AlertRuleRulesTest` 11 例 + `AlertInboxRulesTest` 9 例全过；后端累计 388 例全绿；质量门禁 8/8。

| 契约 | 覆盖点 |
|---|---|
| `AlertRuleRules` | 枚举容错解析、六种比较符与边界、null 不触发、全字段校验、WEBHOOK 渠道配置、合成告警状态/实例/缺省值 |
| `AlertInboxRules` | status 白名单 vs severity 自由 label、上限钳制、筛选保序与大小写不敏感、汇总 unknown 桶与稳定排序、留存时间窗口 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-monitor -am test -Dtest='AlertRuleRulesTest,AlertInboxRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 20, Failures: 0, Errors: 0
mvn -o test          # 预期 388 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，8/8 通过
```

### 3.6j 工作流规则单测补强

**目标**：为 `scaffold-workflow`（此前零测试模块）补齐认领/状态机/审计 ID/监控筛选的回归，防止状态误判与审计唯一键冲突回归。

**验收标准**：4 个测试类共 21 例全过；后端累计 409 例全绿；质量门禁 8/8。

| 测试类 | 覆盖契约 |
|---|---|
| `ClaimRulesTest` | 可认领/已认领/被他人认领/池化四种互斥结果 |
| `WorkflowDefinitionRulesTest` | 挂起/激活转移真值表与重复操作 `CONFLICT` 异常 |
| `WorkflowInstanceAdminRulesTest` | 实例转移真值表、`operationId` 唯一后缀与 64 列宽截断 |
| `WorkflowMonitorRulesTest` | 超时/停留时长非负、催办间隔边界、状态/关键字归一、批量 ID 去重 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest='ClaimRulesTest,WorkflowDefinitionRulesTest,WorkflowInstanceAdminRulesTest,WorkflowMonitorRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 21, Failures: 0, Errors: 0
mvn -o test          # 预期 409 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，8/8 通过
```

### 3.6k 报表下钻规则单测补强

**目标**：为 `scaffold-workbench`（此前零测试模块）补齐下钻谓词与日期解析回归，防止跨表 SQL 或错误筛选。

**验收标准**：`ReportDrillRulesTest` 10 例全过；后端累计 419 例全绿；质量门禁 8/8。

| 契约 | 覆盖点 |
|---|---|
| `dimensionApplies` | 维度 × 报表类型适用性矩阵 |
| `parentCondition` | 空值/不适用维度退化、模块/路径/登录方式/状态的 SQL 与绑定、耗时分桶 |
| `resolveDay` | 完整日期 → 窗口内 MM-dd → 今日的回落 |
| `drillTitle` | 六种维度的标题模板与 null 父级 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workbench -am test -Dtest=ReportDrillRulesTest -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 10, Failures: 0, Errors: 0
mvn -o test          # 预期 419 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，8/8 通过
```

> 注意：`JOB_EXEC + STATUS` 下钻已修复（见后续批次）——`dimensionApplies` 已放行 JOB_EXEC，
> 测试锁定 `sys_job_log.status` 的 `SUCCESS`/`FAILED` 参数绑定；本批次的历史断言描述已失效。

### 3.6l 实时网关单测补强

**目标**：为 `scaffold-realtime`（此前零测试模块）补齐心跳/慢消费者/背压/令牌单测，防止误断链、误告警或令牌校验绕过。

**验收标准**：4 个测试类共 19 例全过；后端累计 438 例全绿；质量门禁 8/8。

| 测试类 | 覆盖契约 |
|---|---|
| `HeartbeatPolicyTest` | 构造时序约束、ping/空闲/路由 TTL 边界（路由用严格大于） |
| `SlowConsumerPolicyTest` | 队列上限边界、L1 丢弃 vs L2 断链、节点熔断严格高水位 |
| `BackpressureCounterTest` | 七类事件独立计数、不可变快照、并发原子性 |
| `TokenCodecTest` | 签发/解析往返、篡改与错误密钥拒绝、畸形输入、`verify` 仅验签职责 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-realtime -am test -Dtest='HeartbeatPolicyTest,SlowConsumerPolicyTest,BackpressureCounterTest,TokenCodecTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 19, Failures: 0, Errors: 0
mvn -o test          # 预期 438 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，8/8 通过
```

### 3.6m Kafka 保序与拓扑单测补强

**目标**：为 `scaffold-kafka`（此前零测试模块）锁定 murmur2 位级兼容、版本乱序兜底与分区/扇出拓扑。

**验收标准**：3 个测试类共 18 例全过；后端累计 456 例全绿；质量门禁 8/8。

| 测试类 | 覆盖契约 |
|---|---|
| `OrderingRulesTest` | murmur2 独立实现交叉参考向量、`toPositive`、分区稳定与 UTF-8、版本严格大于才处理 |
| `TopologyRulesTest` | acks 白名单、分区推导公式与向上取整、热点严格大于 2× 均值 |
| `FanoutRouterTest` | 64 分片、统一哈希复用、广播全量/单播归属、null 键回退 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-kafka -am test -Dtest='OrderingRulesTest,TopologyRulesTest,FanoutRouterTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 18, Failures: 0, Errors: 0
mvn -o test          # 预期 456 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，8/8 通过
```

### 3.6n 站内消息规则层抽取与单测

**目标**：为 `scaffold-im`（此前零测试模块）抽出纯规则层并清零测试盲区，防止会话创建/已读游标口径漂移。

**验收标准**：`ImRulesTest` 10 例全过；后端累计 466 例全绿；质量门禁 8/8。

| 契约 | 覆盖点 |
|---|---|
| `validateCreateConversation` | 类型白名单、空成员、P2P 人数、创建者本人入会 |
| `resolveMemberIds` | 创建者置首、按入参顺序去重 |
| `normalizeMsgType` / `preview` | 空值回退 TEXT、超长截断省略号与边界 |
| `shouldAdvanceReadCursor` | 无消息/重复/回退均跳过，仅向前推进 |
| `compareLastMessageAt` | 最近消息倒序、无消息排末尾 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-im -am test -Dtest=ImRulesTest -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 10, Failures: 0, Errors: 0
mvn -o test          # 预期 466 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，8/8 通过
```

### 3.6o 装配模块单测补强（14 模块全覆盖）

**目标**：为最后一个零测试模块 `scaffold-admin` 补齐时区守卫与 JSON 日志编码回归。

**验收标准**：2 个测试类共 11 例全过；后端累计 477 例全绿；质量门禁 8/8。

| 测试类 | 覆盖契约 |
|---|---|
| `DataSourceTimeZoneGuardTest` | 时区参数解析、偏移换算、fail-fast 与只告警分支、URL 回落 |
| `JsonLogEncoderTest` | 标准字段、MDC 透出与冲突保护、异常扁平化、单行换行 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin -am test -Dtest='DataSourceTimeZoneGuardTest,JsonLogEncoderTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 11, Failures: 0, Errors: 0
mvn -o test          # 预期 477 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，8/8 通过
```

### 3.6p 开放平台令牌自测错误提示

**目标**：令牌签发失败（如密钥错误返回 401 `invalid_client`）必须在页面显式提示，不得静默。

**验收标准**：`openApiClient.test.js` 4 例全过；前端累计 122 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `issueClientToken` | form-urlencoded 请求体、`skipAuthErrorHandling: true`（不跳登录） |
| `resolveOAuthErrorMessage` | `error_description → message → error → Error.message → 兜底` 优先级 |

```bash
cd pc-admin-vue3-vite
npm test -- --run
# 预期 Test Files 19 passed / Tests 122 passed
```

### 3.6q 前端 CSV 公式注入防护

**目标**：前端「导出当前页」与后端 CSV 导出采用同一套公式注入中和口径（CWE-1236）。

**验收标准**：`csv.test.js` 8 例全过；前端累计 130 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `neutralizeFormula` | `= + - @` Tab/CR 六类危险首字符、数值例外（`-5`/`+3.14`）、仅判定首字符 |
| `escapeCsvField` | 先中和后 RFC 4180 加引号、CR 前缀的引号包裹 |
| `toCsv` / BOM | 逐单元格防护与 UTF-8 BOM |

```bash
cd pc-admin-vue3-vite
npm test -- --run
# 预期 Test Files 20 passed / Tests 130 passed
```

### 3.6r 报表导出失败状态隔离

**目标**：导出失败只提示，不得写入页面主错误状态而抹掉已加载的报表正文。

**验收标准**：导出一致性静态测试 4 例全过；门禁单测累计 33 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `ReportPanel.download()` | 四类失败分支改用 `ElMessage.error`，保留 `error.value` 给主加载流程 |
| 静态检测 | `download`/`onExport*`/`export*` 函数体禁止 `error.value =`；`load()` 不受限 |

```bash
cd java-admin-framework
python3 scripts/tests/test_frontend_export_consistency.py
# 预期 Ran 4 tests ... OK
python3 scripts/check-all.py   # 预期 EXIT=0，9/9 通过
```

### 3.6s 游标分页页栈回退再前进

**目标**：深翻页回看后必须能再次前进，回看重载失败也不得让「下一页」永久禁用。

**验收标准**：`keyset.test.js` 10 例全过；前端累计 140 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `canGoNext` / `goNext` | `nextCursor` 优先，否则用 `cursors[index+1]` 保留游标；无游标原样返回 |
| `goPrev` / `canGoPrev` | 只回退下标、保留更深层游标 |
| 其余纯函数 | OFFSET 软阈值、护栏错误识别、非法栈归一、页码 |

```bash
cd pc-admin-vue3-vite
npm test -- --run
# 预期 Test Files 21 passed / Tests 140 passed
```

### 3.6t 健康探针错误文案

**目标**：i18n 引擎已移除，健康探针失败必须返回可直接展示的中文诊断，不得泄漏 i18n key。

**验收标准**：`health.test.js` 4 例全过；前端累计 144 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `fetchProbe` | `/livez`、`/readyz` 路径，`validateStatus` 全放行（503 DOWN 合法） |
| 失败文案 | 格式异常含 HTTP 状态码；网络失败含原始错误；两者都不以 `health.` 开头 |

```bash
cd pc-admin-vue3-vite
npm test -- --run
# 预期 Test Files 22 passed / Tests 144 passed
```

### 3.6u 生产外部密钥 fail-fast 守卫

**目标**：生产环境漏配 `JWT_SECRET` / `APP_OAUTH2_PRIVATE_KEY` 时不得「正常」启动并使用临时密钥。

**验收标准**：`ProductionSecretsGuardTest` 8 例全过；后端累计 485 例全绿；前端与门禁不受影响。

| 契约 | 覆盖点 |
|---|---|
| `ProductionSecretsGuard` | `@Profile("prod")`、`ApplicationRunner`、默认启用、逃生开关 |
| 缺失校验 | JWT 单项缺失、OAuth2 单项缺失、双缺失、空白字符串视作缺失 |
| 错误信息 | 只列环境变量名/配置键与关闭开关，不输出密钥内容 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin -am test -Dtest='ProductionSecretsGuardTest,DataSourceTimeZoneGuardTest,JsonLogEncoderTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 19, Failures: 0, Errors: 0
mvn -o test          # 预期 485 例全过，BUILD SUCCESS
python3 scripts/check-all.py   # 预期 EXIT=0，门禁全过
```

### 3.6v 前端下载通道收敛与门禁补强

**目标**：视图/组件不得手写 Blob 下载链路，空内容、JSON 业务错误与文件名解析统一由 `utils/download` 负责。

**验收标准**：`download.test.js` 10 例全过；前端累计 154 例、门禁累计 37 例、后端 485 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `parseFileName` | `filename*` 优先并解码、普通 `filename`、非法编码与回退名 |
| `saveBlob` | 创建临时链接、点击、`removeChild`、`revokeObjectURL` 生命周期 |
| `saveBlobFromResponse` | 空响应、空 Blob、JSON 错误 message、非 JSON 兜底、正常文件、非 Blob 包装 |
| 导出门禁 | `onDownload*`/箭头函数识别；视图/组件禁止直接 `URL.createObjectURL` |

```bash
cd pc-admin-vue3-vite
npm test -- --run src/utils/tests/download.test.js
# 预期 Test Files 1 passed / Tests 10 passed
npm test -- --run
# 预期 Test Files 23 passed / Tests 154 passed
npm run build
cd ../java-admin-framework
python3 scripts/tests/test_frontend_export_consistency.py
# 预期 Ran 8 tests / OK
python3 scripts/check-all.py   # 预期 EXIT=0，gate-tests 37/37
```

### 3.6w 操作日志游标降级摘要复用

**目标**：OFFSET 分页触发游标降级时不得重复请求统计摘要，也不得丢弃首屏已成功的摘要结果。

**验收标准**：`auditLogSummary.test.js` 4 例全过；前端累计 158 例、后端 485 例、门禁 37 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `settlePageWithSummary` 正常路径 | 分页与摘要并行结算，两者均返回 fulfilled |
| 成功预取复用 | 降级时不再调用 `fetchSummary`，直接返回首屏已结算结果 |
| 失败预取重试 | 预取 rejected 时在游标模式重试一次并采用新结果 |
| 分页失败隔离 | 分页 rejected 不阻断摘要结算，错误对象原样返回 |

```bash
cd pc-admin-vue3-vite
npm test -- --run src/utils/tests/auditLogSummary.test.js
# 预期 Test Files 1 passed / Tests 4 passed
npm test -- --run
# 预期 Test Files 24 passed / Tests 158 passed
npm run build
```

### 3.6x API 契约门禁方法级比对

**目标**：前后端契约校验不得因路径相同而忽略 HTTP 方法漂移；`--strict` 必须能拦截 method_mismatch。

**验收标准**：`test_check_api_contract.py` 14 例全过；门禁累计 43 例全绿；真实仓库
`frontend_only 0`、`method_mismatch 0`。

| 契约 | 覆盖点 |
|---|---|
| `frontend_calls_from_text` | `request/requestRaw` 对象字面量、跨行与嵌套花括号、模板串、尾斜杠拼接 |
| 方法来源 | axios sugar（`.post(...)`）、本地 helper（函数体含 method、调用点传 url） |
| 忽略项 | 注释 URL、缺少 method 的调用不进入方法级判定 |
| 真实仓库 | 方法级调用 353 条、未识别方法 0 条、方法级差异为 0 |

```bash
cd java-admin-framework
python3 scripts/tests/test_check_api_contract.py
# 预期 Ran 14 tests / OK
python3 scripts/check-api-contract.py --strict
# 预期 method_mismatch 0；EXIT=0
python3 scripts/check-all.py --strict   # 预期 EXIT=0
python3 scripts/tests/run_all.py        # 预期 Ran 43 tests / OK
```

### 3.6y 企业微信机器人签名 URL 编码

**目标**：标准 base64 签名中的 `+ / =` 必须先 URL 编码再拼入 query，避免接收方把裸 `+` 解为空格导致偶发验签失败。

**验收标准**：`RobotSigningRulesTest` 5 例全过；后端累计 490 例、前端 158 例、门禁 43 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `sign` | 固定 timestamp/secret 产出原始 base64（含 `+ / =`），HMAC 原语不变 |
| `signWecom` / `signDingtalk` | 两平台均返回 URL 编码签名，编码结果一致 |
| `buildWecomUrl` | query 仅含 `%2B/%2F/%3D`，不出现裸 base64；无 query 基址用 `?` 拼接 |
| 参数边界 | 空/空白 secret 被拒绝 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='RobotSigningRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 5, Failures: 0, Errors: 0
mvn -o test          # 预期 490 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6z OAuth2 redirect_uri IPv6 回环支持

**目标**：注释声明允许的 `http://[::1]` 必须通过校验，同时不得因括号解析放宽 userinfo 或非回环主机。

**验收标准**：`OpenApiClientRulesTest` 4 例全过；后端累计 494 例、前端 158 例、门禁 43 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 合法 URI | https 任意主机；http 的 localhost / 127.0.0.1 / `[::1]`（含端口与路径） |
| 拒绝项 | 非回环 http、`[::1]@evil.com`、畸形 IPv6、非法端口、`https://` |
| 错误文案 | 允许形态提示包含 `[::1]` |
| 白名单匹配 | 非空白名单精确匹配；空白名单保持向后兼容 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='OpenApiClientRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 494 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6aa 通知渠道归一锁定 Locale.ROOT

**目标**：渠道名大小写归一不得受 JVM 默认 Locale 影响，避免 `tr-TR` 下 `in_app` / `dingtalk` 静默筛选失败。

**验收标准**：`ChannelNormalizeRulesTest` 3 例全过；后端累计 497 例、前端 158 例、门禁 43 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 全渠道归一 | 所有 `Channel` 枚举名以 ROOT Locale 小写后均可还原 |
| Locale 隔离 | 默认 `tr-TR` 时 `in_app` / `dingtalk` 仍归一为枚举名 |
| 边界值 | null、空白、未知值返回 null |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='ChannelNormalizeRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 497 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ab 渐进式锁定到期放行

**目标**：带 `lockedUntil` 的临时锁到期后账号可重新登录，不得因残留 `status=LOCKED` 永久锁定。

**验收标准**：`LockoutRulesTest` + `AuthServiceLockoutTest` 9 例全过；后端累计 502 例、前端 158 例、门禁 43 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `LockoutRules.isLocked` | 临时锁未到期/到期/边界；人工锁无到期时间；ACTIVE + 未来到期 |
| `AuthService.isLocked` | 登录/改密/忘记密码统一调用到期感知判定 |
| `resetLoginFailure` | 成功登录两个分支均把 `status` 归一为 `ACTIVE` 并清空计数/到期时间 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='LockoutRulesTest,AuthServiceLockoutTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 9, Failures: 0, Errors: 0
mvn -o test          # 预期 502 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ac WebP 上传魔数校验补齐 fourcc

**目标**：webp 扩展名上传必须校验 `RIFF....WEBP`，不得让 WAV/AVI 等 RIFF 容器改扩展名绕过。

**验收标准**：`FileValidatorTest` 4 例、`test_file_upload_security.py` 3 例全过；后端 502 例、前端 158 例、门禁 46 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `FileValidator.verifyContent` | 合法 `RIFFxxxxWEBP` 放行；`RIFFxxxxWAVE` 与 11 字节截断头拒绝 |
| `ProfileController.validateImageContent` | 头像上传同步校验偏移 8~11 与读取长度 |
| 静态门禁 | 生产 Java 源码禁止 RIFF-only WebP 判定 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='FileValidatorTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
python3 scripts/tests/test_file_upload_security.py
# 预期 Ran 3 tests / OK
python3 scripts/check-all.py --strict   # 预期 EXIT=0，gate-tests 46/46
```

### 3.6ad OAuth2 授权码并发兑换防双花

**目标**：同一授权码的「检查 → 校验 → 标记已使用」必须原子化，并发兑换只能成功一次；非法请求不得消耗授权码。

**验收标准**：`OAuth2AuthorizationCodeServiceTest` 3 例全过；后端累计 505 例、前端 158 例、门禁 46 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 顺序重放 | 同一 code 首次兑换成功，第二次抛出 INVALID_GRANT |
| 并发兑换 | 4 线程栅栏同步兑换，成功数恰为 1 |
| 非法请求 | client_id 不匹配抛错且不消耗，原 code 仍可正常兑换 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='OAuth2AuthorizationCodeServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 505 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ae 规则层枚举归一锁定 Locale.ROOT

**目标**：规则层所有枚举/状态码大小写归一不受 JVM 默认 Locale 影响，`tr-TR` 下合法值仍可解析。

**验收标准**：新增 7 例 tr-TR 回归测试与 3 例静态门禁全过；后端累计 512 例、前端 158 例、门禁 49 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 告警规则 | `INFO` / `CRITICAL` / `DISK_USAGE` / `ONLINE_USERS` / `INBOX` 解析；`FIRING` 状态与 severity 归一 |
| 幂等与内容 | `PROCESSING`、发布态 `PUBLISHED` / `OFFLINE` 归一 |
| 日志与租户 | `SKIPPED` / `DIGEST_PENDING` / `SUCCESS`；租户编码 `TENANT_ADMIN_INVY` |
| 工作流 | `RATIO` / `INITIATOR` / `PREVIOUS` 审批配置在 tr-TR 下校验通过 |
| 静态门禁 | 规则包禁止无参 `toUpperCase()` / `toLowerCase()` |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common,scaffold-monitor,scaffold-cms,scaffold-system,scaffold-workflow -am test -Dtest='RuleLocaleTest,IdempotencyLocaleTest,CmsStatusRulesLocaleTest,LogAndTenantLocaleTest,WorkflowDesignValidatorLocaleTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 BUILD SUCCESS
python3 scripts/tests/test_rule_locale_security.py
# 预期 Ran 3 tests / OK
mvn -o test          # 预期 512 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0，gate-tests 49/49
```

### 3.6af 审计摘要凭证别名与银行卡脱敏

**目标**：审计落库/查询共用的 `maskSummary()` 必须抹除常见凭证别名与银行卡号，避免明文泄漏。

**验收标准**：`SensitiveMaskerTest` 15 例全过；后端累计 515 例、前端 158 例、门禁 49 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 凭证键别名 | apiKey / api_key / x-api-key / accessKey / secretKey / idToken / sessionId / cookie / previewToken |
| 银行卡 | 16 位卡号保留后 4 位、等长星号；重复调用幂等 |
| 顺序安全 | 已掩码的 18 位身份证不会被银行卡规则二次处理 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='SensitiveMaskerTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 15, Failures: 0, Errors: 0
mvn -o test          # 预期 515 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ag 生产代码大小写归一锁定 Locale.ROOT

**目标**：全部生产 Java 源码中的标识符/枚举/状态码归一不受 JVM 默认 Locale 影响，门禁不留规则包盲区。

**验收标准**：新增 4 例 tr-TR 回归测试与 4 例静态门禁全过；后端累计 519 例、前端 158 例、门禁 50 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 任务与报表 | `minutes` / `simple` 解析；`api_call` 不回落 `USAGE` |
| 配置与口令 | `inactive` 判定为停用；`ADMIN123` 仍命中弱口令 |
| 静态门禁 | 扫描所有 `src/main/java`，排除 `src/test`；仅允许带 `Locale.ROOT` 的大小写转换 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-job,scaffold-workbench,scaffold-system,scaffold-security -am test -Dtest='JobLocaleTest,ReportExportTaskLocaleTest,SystemConfigPortLocaleTest,PasswordPolicyLocaleTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 BUILD SUCCESS
python3 scripts/tests/test_rule_locale_security.py
# 预期 Ran 4 tests / OK
mvn -o test          # 预期 519 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0，gate-tests 50/50
```

### 3.6ah 列权限脱敏 fail-open 修复

**目标**：开启列级权限后，任何未声明敏感类型、字段读写失败或 record 重建失败都不得返回受控字段明文。

**验收标准**：`ColumnPermissionApplierTest` 3 例全过；后端累计 522 例、前端 158 例、门禁 50 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `maskValue` | null / NONE 走 `genericMask`，两条脱敏路径口径一致 |
| record 副本 | 按组件类型定位规范构造器，原 record 不变、副本已脱敏 |
| 失败安全 | 紧凑构造器拒绝掩码值时抛 `IllegalStateException`，不回落原对象 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='ColumnPermissionApplierTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 522 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ai 脱敏策略中心 fail-open 与租户默认策略

**目标**：判定要脱敏就必须产出掩码；租户 0 的平台默认策略对业务租户生效，租户同优先级策略可覆盖。

**验收标准**：策略中心 9 例全过；后端累计 531 例、前端 158 例、门禁 50 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 策略命中 | 平台默认继承；租户同优先级覆盖；更高优先级仍胜出 |
| fail-closed | 非法/空类型 + fallbackType；非法/空类型 + NONE 走通用掩码 |
| 保持不变 | 角色豁免分支仍返回明文 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='MaskStrategyRulesTest,MaskStrategyResolverTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 9, Failures: 0, Errors: 0
mvn -o test          # 预期 531 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6aj 权限门禁仅从生产源码采集权限码

**目标**：P1 菜单权限码一致性门禁不得把 `src/test` 夹具中的 `hasAuthority` 当作生产接口实现。

**验收标准**：`test_check_permission.py` 3 例全过；门禁累计 53 例、后端 531 例、前端 158 例全绿。

| 契约 | 覆盖点 |
|---|---|
| `permission_codes_from_text` | 单双引号 `hasAuthority('...')` 提取 |
| `is_production_java` | 仅 `src/main/java` 放行；`src/test` 与 `src/main/resources` 拒绝 |
| 真实仓库扫描 | 生产源码提取结果非空 |

```bash
cd java-admin-framework
python3 scripts/tests/test_check_permission.py
# 预期 Ran 3 tests / OK
python3 scripts/check-permission.py
# 预期 EXIT=0
python3 scripts/check-all.py --strict   # 预期 EXIT=0，gate-tests 53/53
```

### 3.6ak 告警 Webhook 令牌恒定时间比较

**目标**：匿名可达的 webhook 端点不得用 `String.equals` 比较共享令牌，统一走 `ConstantTime.equals`。

**验收标准**：`AlertWebhookControllerTest` 4 例、`test_token_comparison.py` 3 例全过；后端 535 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 鉴权结果 | 匹配 202；错误/空令牌 401 且服务不被调用；空配置 503 |
| 比较原语 | `ConstantTime.equals(expected, token)`，无 `String.equals(token)` 短路比较 |
| 静态门禁 | 生产 Java 禁止直接比较 token/secret/signature |

```bash
cd java-admin-framework
mvn -o -pl scaffold-monitor -am test -Dtest='AlertWebhookControllerTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
python3 scripts/tests/test_token_comparison.py
# 预期 Ran 3 tests / OK
mvn -o test          # 预期 535 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0，gate-tests 56/56
```

### 3.6al XLSX 导出净化 XML 非法控制字符

**目标**：任意导出字段含 C0 控制字符时仍生成可被 Excel/WPS 打开的工作簿，合法文本与实体转义不丢失。

**验收标准**：`XlsxDataExporterTest` 2 例全过；后端累计 537 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 单表导出 | `\u0001/\u000B/\u001F` 被剔除；`& < > "`、中文与合法空白保留 |
| 多 Sheet 导出 | 每个 sheet XML part 均可被 `DocumentBuilder` 解析 |
| XML part | ZIP 内全部 `.xml` / `.rels` 无 `SAXParseException` |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='XlsxDataExporterTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 2, Failures: 0, Errors: 0
mvn -o test          # 预期 537 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6am 告警 severity 筛选与汇总口径统一

**目标**：同一 severity label 在汇总里可见时，使用展示值筛选必须命中，不再出现「汇总可见、筛选为空」。

**验收标准**：`AlertInboxRulesTest` 新增 2 例全过；后端累计 539 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 首尾空格 | 条目 `"  CRITICAL  "` 用 `critical` 筛选命中，汇总桶键为 `critical` |
| 超长值 | 50 字符自定义 severity 与 32 字符截断桶键筛选/汇总一致 |
| 兼容 | 标准短 severity 与空值 `unknown` 桶行为不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-monitor -am test -Dtest='AlertInboxRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 11, Failures: 0, Errors: 0
mvn -o test          # 预期 539 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6an OAuth2 password 授权补齐锁定到期语义

**目标**：临时锁到期后，`grant_type=password` 与交互式登录口径一致，不再要求用户先做一次前端登录解锁。

**验收标准**：`OAuth2UserAuthenticatorTest` 4 例全过；后端累计 543 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 临时锁 | `LOCKED` + 过期 `lockedUntil` 放行 |
| 长期锁 | `LOCKED` + `lockedUntil=null` 拒绝 |
| 其他状态 | 未来临时锁拒绝；`DISABLED` 拒绝 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='OAuth2UserAuthenticatorTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 543 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ao OAuth2 自省端点畸形 Basic 头返回 401

**目标**：公开自省端点遇到畸形 Basic Base64 头时不再穿透为 500，与调用方未认证统一返回 401 `invalid_client`。

**验收标准**：`OAuth2IntrospectionEndpointTest` 9 例全过；后端累计 552 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 畸形 Basic | `Basic !!!` 返回 401 `invalid_client`，不触达 JWT 解码器与客户端端口 |
| 凭证形态 | 无冒号 Basic、错误 Basic 凭证、缺失 Authorization 均返回 401 |
| 合法调用方 | 合法 Basic / Bearer 可继续自省；非法 Bearer 返回 401 |
| 自省语义 | 调用方合法但 token 为空返回 400 `invalid_request`；token 无效仍返回 200 + `active=false` |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='OAuth2IntrospectionEndpointTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 9, Failures: 0, Errors: 0
mvn -o test          # 预期 552 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ap 租户请求头覆盖收敛为平台管理员专用

**目标**：普通租户用户即使伪造 `X-Tenant-Id`，执行作用域仍以已签名 Token Claim 为准，避免跨租户越权读写。

**验收标准**：`TenantResolverTest` 5 例与 `TenantInterceptorTest` 3 例全过；后端累计 560 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 普通用户 | 请求头覆盖被忽略，使用 Claim `tid=2`；非法覆盖尝试记录告警且不输出头值 |
| 平台管理员 | 请求头可覆盖 Claim，租户上下文同时保留 `platformAdmin=true` |
| 回落语义 | 非法头回落 Claim；隔离关闭回落默认租户；匿名请求回落默认租户 |
| 兼容 | `resolveTenantIdFromClaims` 仍按配置 Claim 名解析，异步任务调用方式不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common,scaffold-framework -am test -Dtest='TenantResolverTest,TenantInterceptorTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 TenantResolverTest 5 例、TenantInterceptorTest 3 例，Failures: 0, Errors: 0
mvn -o test          # 预期 560 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6aq 全局异常映射补齐 415/406

**目标**：媒体类型不匹配属于调用方用法错误，不再被兜底 handler 记为 500「系统内部错误」。

**验收标准**：`GlobalExceptionHandlerTest` 4 例全过；后端累计 564 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| Content-Type | `HttpMediaTypeNotSupportedException` → 415 + `COMMON_415` |
| Accept | `HttpMediaTypeNotAcceptableException` → 406 + `COMMON_406` |
| 兼容 | 请求体不可读仍为 400 + `COMMON_001`；未知异常仍为 500 + `COMMON_500` |
| 响应包络 | 返回统一 `Result`，中文文案固定，不回传底层异常细节 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -Dtest='GlobalExceptionHandlerTest' test
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 564 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ar 强隔离无租户上下文时按默认租户收紧

**目标**：`enforce=true` 但线程未设置 `TenantContext` 时不再绕过行级隔离，读取/写入按配置默认租户收紧，并给出一次性告警。

**验收标准**：`TenantEnforcementTest` 5 例全过；后端累计 569 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 无作用域 | 强隔离开启时 `shouldEnforce(businessTable)=true`，`currentTenantId()` 返回 `defaultTenantId` |
| 显式作用域 | 已设置 `TenantContext` 时优先使用作用域租户，行为不变 |
| 豁免 | 平台共享维表与 bypass 作用域仍不强制；写入侧继续写平台租户 0 |
| 关闭隔离 | `enforce=false` 时不强制；无作用域调用 `currentTenantId()` 仍严格抛异常 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -Dtest='TenantEnforcementTest' test
# 预期 Tests run: 5, Failures: 0, Errors: 0
mvn -o test          # 预期 569 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6as 会话无关改密补齐防爆破防护

**目标**：公开 `change-password` 端点不再成为登录限流/锁定绕过入口，旧密码猜解同样受 IP 限流与渐进式锁定约束。

**验收标准**：`AuthChangePasswordSecurityTest` 3 例与 `RateLimitFilterChangePasswordTest` 2 例全过；后端累计 574 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 失败计数 | 旧密码错误累计失败次数并写审计日志；达到阈值后置 `LOCKED` 并设置 `lockedUntil` |
| 成功路径 | 正确旧密码走独立短事务写入，密码哈希/tokenVersion 更新且刷新令牌与在线会话失效 |
| IP 限流 | 改密端点使用独立 `change-password:<ip>` 键，第 11 次请求返回 429 |
| 兼容 | 登录继续使用 `login:<ip>` 键；请求体未新增验证码字段，错误文案仍统一 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='AuthChangePasswordSecurityTest,RateLimitFilterChangePasswordTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 5, Failures: 0, Errors: 0
mvn -o test          # 预期 574 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6at XLSX 导入解压增加压缩炸弹边界

**目标**：XLSX 解析前的解压阶段不再无界分配堆内存，高压缩比文件在表头/行数校验前即被拒绝。

**验收标准**：`XlsxDataReaderSafetyTest` 3 例全过；后端累计 577 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 单 entry 超限 | 单个 sheet XML 解压 > 32 MB 时抛 `IllegalArgumentException` |
| 累计超限 | 多个 entry 单个未超限但累计 > 32 MB 时同样拒绝 |
| 兼容 | 正常内联字符串工作簿仍可解析出表头与数据行 |
| 条目数 | 单工作簿 ZIP entry 上限 200，防止海量小条目攻击 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -Dtest='XlsxDataReaderSafetyTest' test
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 577 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6au 异步导出继承租户与认证上下文

**目标**：异步导出在独立线程内仍按提交者的租户与数据权限执行，不再因 ThreadLocal 丢失而回落到默认租户/无限制范围。

**验收标准**：`ExportContextPropagationTest` 3 例全过；后端累计 580 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 跨线程继承 | 导出任务读到的 `TenantContext` 与主体用户 ID 与提交线程一致 |
| 工作线程清理 | 任务结束后同一worker线程不再持有租户/认证上下文，避免串台 |
| 无上下文 | 提交方无登录主体/租户时导出仍能完成，不抛空指针 |
| 数据权限 | 不传播 `DataScopeContext`，由切面在导出线程基于传播后的主体重新解析 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='ExportContextPropagationTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 580 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6av OAuth2 password 授权补齐强制改密门禁

**目标**：`password_expired=1` 的用户不能通过匿名 OAuth2 password 授权绕过交互式登录的强制改密门禁。

**验收标准**：`OAuth2UserAuthenticatorTest` 7 例全过；后端累计 583 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 需改密 | `passwordExpired=1` 且密码正确时抛 `AUTH_014`，令牌端点映射为 400 `invalid_grant` |
| 无需改密 | `passwordExpired=0` 或 `null` 时认证通过，旧用户数据兼容 |
| 判定位置 | 在密码匹配后判定，未认证方无法借此探测账号状态 |
| 闭环 | 公开改密端点仍可使用，改密后 OAuth2 授权可正常重试 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='OAuth2UserAuthenticatorTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 7, Failures: 0, Errors: 0
mvn -o test          # 预期 583 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6aw 刷新令牌轮换改为原子占用防并发双花

**目标**：同一 refresh token 并发刷新时只有一个请求能成功轮换；落败请求按重放吊销家族且不签发新令牌。

**验收标准**：`RefreshTokenRotationConcurrencyTest` 4 例全过；后端累计 587 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 占用顺序 | 先以 `id + revoked_at IS NULL` 条件更新占用，成功后才签发新令牌 |
| 占用失败 | 影响行数 0 时吊销家族并返回 `TOKEN_REVOKED`，不产生新凭证 |
| 已吊销 | 已吊销令牌直接进入重放检测，不触发占用与签发 |
| 并发 | 双线程同时轮换，仅一个成功、仅一次插入、家族吊销一次 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='RefreshTokenRotationConcurrencyTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 587 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ax 文件管理直连 DSL 补齐租户隔离

**目标**：`app.tenant.enforce=true` 时，文件统计、共享标记引用数与下载计数更新都必须受当前租户约束，不能从列表过滤外的直连查询泄露或改写跨租户数据。

**验收标准**：`FileServiceTenantScopeTest` 4 例全过；后端累计 591 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 统计聚合 | `stats()` 的 GROUP BY 查询注入 `tenant_id = 7` |
| 共享标记 | `toViewsWithSharedFlag()` 的 stored_name 引用计数查询注入租户条件 |
| 计数更新 | `download()` 的 `download_count + 1` UPDATE 注入租户条件 |
| 兼容 | `enforce=false` 时不注入租户条件，单租户部署行为不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='FileServiceTenantScopeTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 591 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ay XLSX 稀疏列引用增加逻辑列数上限

**目标**：极小 XLSX 中的超长列引用不能放大为数亿个逻辑列并耗尽堆内存，必须在解析阶段快速失败为 400。

**验收标准**：`XlsxDataReaderSafetyTest` 6 例全过；后端累计 594 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 超长列引用 | `r="ZZZZZZ1"` 在 `read()` 中抛“列数超过上限（16384）” |
| 合法边界 | 最大合法列 `XFD1` 正常解析，表头长度为 16384 |
| 多段路径 | `readWorkbook()` 经 workbook/rels 解析时同样拒绝超长列引用 |
| 纵深防御 | `putCell` 与 `toTabular` 均保留上限校验，列号解析用 long 防溢出 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -Dtest='XlsxDataReaderSafetyTest' test
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 594 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6az 强制下线补齐访问令牌即时失效

**目标**：强制下线、限制登录与登出后，旧 access token 在下一个请求即失效，客户端不能靠省略/伪造 X-Device-Id 绕过在线会话校验。

**验收标准**：`OnlineKickTokenVersionTest` 3 例全过；后端累计 597 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 定向强退 | `forceLogout()` 递增受影响用户 tokenVersion 并按设备吊销刷新令牌 |
| 全量下线 | `markOfflineByUser()` 覆盖登出、密码变更与用户禁用等调用方 |
| 限制登录 | `restrict()` 持久化限制记录、置离线并递增 tokenVersion |
| 兼容 | 在线会话表与刷新令牌表原有语义不变；tokenVersion 校验在原请求链自动生效 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='OnlineKickTokenVersionTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 597 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ba 在线用户管理补齐数据权限

**目标**：在线会话/登录限制的分页与写操作必须叠加 `system:online` 数据权限，不能只靠功能权限放行全量目标。

**验收标准**：`DataScopeConditionsUserIdTableTest` 3 例与 `OnlineUserScopeTest` 3 例全过；后端累计 603 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 条件构造 | 带 `user_id` 无机构列的表支持 SELF 与机构用户集合过滤；无上下文仍不限制 |
| 查询 | 在线会话分页与登录限制分页注入作用域条件 |
| 写操作 | 强制下线目标会话按作用域过滤；限制/解除目标用户越权返回 `COMMON_404` |
| 兼容 | 超管与显式 ALL 规则保持全量；未配置规则沿用默认 SELF 兜底 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security,scaffold-system -am test -Dtest='DataScopeConditionsUserIdTableTest,OnlineUserScopeTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 603 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bb 机构树缓存键加入租户维度

**目标**：强隔离开启时，不同租户的机构树缓存互不命中，尤其是数据范围同为 `ALL` 的超管请求。

**验收标准**：`OrgCacheKeyTenantTest` 3 例全过；后端累计 606 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 跨租户 | 租户 1/2 的 ALL 范围键分别为 `T1|ALL` / `T2|ALL` |
| 权限隔离 | 同租户 SELF 键为 `T<tenantId>|SELF:<userId>` 且稳定 |
| 兼容 | `enforce=false` 时固定 `T0` 前缀，单租户部署行为不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='OrgCacheKeyTenantTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 606 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bc 幂等记录写路径补齐租户隔离

**目标**：强隔离下相同 `(key, scope)` 的幂等记录按租户互不干扰，读写口径一致。

**验收标准**：`IdempotencyTenantScopeTest` 4 例全过；后端累计 610 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 成功写回 | `markSuccess` 的 UPDATE 带 `tenant_id` 条件，不写他租户响应快照 |
| 失败写回 | `markFailed` 仅更新本租户记录的状态与错误码 |
| 释放 | `release` 只删除本租户在途记录 |
| 兼容 | `enforce=false` 时不注入租户条件；`purgeExpired` 仍为全局清理 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -Dtest='IdempotencyTenantScopeTest' test
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 610 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bd 异步导出任务补齐归属校验

**目标**：仅任务提交人在同一租户下可查询状态或下载导出产物；越权与不存在统一返回 404。

**验收标准**：`ExportJobServiceTest` 6 例全过；后端累计 613 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 归属固化 | 提交时记录 `submitterUserId` 与 `tenantId`，异步回调沿用快照 |
| 本人访问 | 提交人可查询状态、读取产物字节 |
| 越权 | 其他用户、其他租户、匿名主体均返回 `COMMON_404` |
| 兼容 | 状态响应新增两个归属字段；未实现管理员代查，需显式授权后再扩展 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='ExportJobServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 613 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6be 配置中心快照补齐敏感键脱敏

**目标**：配置中心快照不回显 `app.security.*` 及口令/密钥类配置值；空前缀或显式安全前缀不能绕过。

**验收标准**：`ConfigCenterSnapshotSafetyTest` 6 例全过；后端累计 619 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 本地适配器 | `app.*` 范围内的 `jwt-secret` / `private-key` 掩码，非 `app.*` 系统配置不进入快照 |
| 服务层兜底 | 先脱敏再过滤，远端端口实现也必须经同一门禁 |
| 绕过防护 | `snapshot-prefix` 置空、`prefix=app.security` 均不能取回明文 |
| 审计兼容 | 敏感键保留键名、值固定为 `******`；普通键原值不受影响 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-framework -am test -Dtest='ConfigCenterSnapshotSafetyTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 619 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bf 代码生成模板补齐不可信文本转义

**目标**：管理端传入的功能名/作者与表列注释不能注入生成的 Java / Vue / JS 源码；类名不得穿越 zip 路径。

**验收标准**：`CodeTemplatesInjectionTest` 6 例全过；后端累计 625 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| Java 上下文 | `*/` 被拆开，`@Tag` 字符串中的引号被收敛，作者不会闭合块注释 |
| Vue / JS 上下文 | `-->`、`"`、`<script>`、`{{...}}` 均被收敛，注释与模板结构不被打破 |
| 标识符与路径 | `SqlTables` 引用仅含大写字母/数字/下划线；元信息推导的非法类名 fail-fast |
| 兼容性 | 普通中文/ASCII 文本原样保留；文件数量、命名与 API 响应结构不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-codegen -am test -Dtest='CodeTemplatesInjectionTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 625 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bg 短信长度预算改为按含签名报文计算

**目标**：短信长度门禁校验最终报文（含签名）；签名自身按含方括号总长不超过 32 字。

**验收标准**：`SmsRulesContentBudgetTest` 7 例全过；后端累计 632 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 长度预算 | 先拼接签名再校验 500 字上限；超限文案含当前长度 |
| 签名上限 | 先剥离方括号与控制符，再按含括号 32 字截断，括号完整保留 |
| 边界 | 含签名恰好 500 字放行，501 字（含签名）拒绝，无签名 500/501 仍按原口径 |
| 回归 | 退订链接追加继续复用 `MAX_CONTENT_LEN`；手机号归一与去重不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='SmsRulesContentBudgetTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 7, Failures: 0, Errors: 0
mvn -o test          # 预期 632 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bh OAuth2 用户令牌补齐租户与角色声明

**目标**：password / authorization_code 用户令牌携带 `tenantId` / `roles` / `client_id`，上下文还原后不再回落默认租户。

**验收标准**：`OAuth2UserTokenTenantClaimTest` 6 例全过；后端累计 638 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 令牌声明 | 用户令牌写入 `tenantId`、`roles`、`client_id`；客户端令牌保持无租户 |
| 授权码 | `CodeContext.tenantId` 随授权码签发/兑换往返，不依赖客户端回传 |
| 端点透传 | password 取认证用户租户，authorization_code 取兑换上下文租户 |
| 上下文转换 | `JwtAuthConverter` 同时兼容 `client_id` / `clientId`，无租户时不硬编码 0 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='OAuth2UserTokenTenantClaimTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 638 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bi 防重放缓存饱和改为 fail-closed

**目标**：缓存满时不淘汰仍有效的重放历史；饱和请求返回 429，命中重放仍返回 409。

**验收标准**：`ReplayNonceServiceTest` 7 例 + `AntiReplayFilterCacheFullTest` 2 例全过；后端累计 643 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 有界与可信 | 缓存严格 ≤ maxSize；满时新 nonce 被拒而非挤掉有效记录 |
| 过期语义 | 只清理过期项；过期 nonce 复用由条件覆盖保证并发只放行一次 |
| 过滤器 | `CACHE_FULL` → 429 / AUTH_014；`REPLAY` → 409 / AUTH_013；均不执行后续链路 |
| 兼容 | `isReplay()` 在缓存满时也返回 true（fail-closed），配置键不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='ReplayNonceServiceTest,AntiReplayFilterCacheFullTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 9, Failures: 0, Errors: 0
mvn -o test          # 预期 643 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bj 幂等记录补齐数据库唯一约束

**目标**：新库 DDL 与存量库升级脚本都提供 `(tenant_id, api_scope, idempotency_key)` 唯一键，兜底并发同键登记。

**验收标准**：`IdempotencyUniqueIndexDdlTest` 3 例全过；后端累计 646 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 新库 | `ddl.sql` 内联 `uk_idem_tenant_scope_key`，字段与 `keyCondition()` 一致 |
| 存量库 | 升级脚本先按 SUCCESS > FAILED > PROCESSING 去重，再建同名唯一索引 |
| 口径 | 唯一键不含 `user_id`；跨用户共享同 key/scope 仍视为同一幂等请求 |
| 运维 | 停写窗口 + 备份后执行；脚本无索引存在性守卫，重复执行会报错 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin -am test -Dtest='IdempotencyUniqueIndexDdlTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 646 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bk WebSocket 握手补齐 tokenVersion 校验

**目标**：强退/禁用后旧 JWT 不得再通过 WebSocket 握手建立连接；历史令牌按默认版本 1 兼容。

**验收标准**：`JwtHandshakeAuthenticatorTokenVersionTest` 5 例全过；后端累计 651 例、前端 158 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 版本门禁 | 解析 JWT 后校验 `tokenVersion`，与 HTTP 链路共用 `TokenVersionService` |
| 兼容 | 无 `tokenVersion` 声明的历史令牌按版本 1 处理，仍受库内版本约束 |
| 拒绝语义 | 版本过期 / 用户不存在 / 非法令牌均返回 null，由握手方拒绝 |
| 副作用 | 非法令牌不触发版本查询；配置与 HTTP 端点不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='JwtHandshakeAuthenticatorTokenVersionTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 5, Failures: 0, Errors: 0
mvn -o test          # 预期 651 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bl CSV 公式防护补齐前导空白绕过

**目标**：跳过前导空白后判定公式首字符，前后端导出口径一致；Tab / CR 与数值例外保持历史行为。

**验收标准**：`CsvExporterFormulaWhitespaceTest` 5 例 + `csv.test.js` 11 例全过；后端累计 656 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 空白绕过 | 空格 / 换行 / NBSP / 全角空格 + `= + - @` 均前置单引号 |
| 兼容 | Tab / CR 仍按危险首字符；`-5` / `+3.14`（含前导空格）不被中和 |
| 双端一致 | Java `CsvExporter` 与前端 `csv.js` 用同一判定顺序与例外口径 |
| 端到端 | `CsvExporter.write()` 与 `toCsv()` 均逐单元格生效 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='CsvExporterFormulaWhitespaceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 5, Failures: 0, Errors: 0
cd ../pc-admin-vue3-vite
npx vitest run src/utils/tests/csv.test.js   # 预期 11 例全过
cd ../java-admin-framework
mvn -o test          # 预期 656 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bm 脱敏策略写操作改为全量失效缓存

**目标**：任一策略写操作后，所有租户的启用策略缓存均失效；平台租户策略变更也必须清掉业务租户缓存。

**验收标准**：`MaskStrategyCacheInvalidationTest` 3 例全过；后端累计 659 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 全量失效 | create / update / delete / toggle 统一调用 `refreshCache()`，不再只清租户 0 |
| 平台继承 | 租户 0 策略被业务租户继承，变更时业务租户缓存也必须清空 |
| 可观测 | `cacheVersion()` 每次写操作递增；缓存无 TTL 的语义不变 |
| 代价 | 写后首次解析回查一次数据库；管理写低频，可接受 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='MaskStrategyCacheInvalidationTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 659 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bn 幂等 FAILED 重试补齐状态 CAS

**目标**：同 key 指纹的并发重试只有一个能进入 PROCESSING；CAS 落败方只能重放或冲突，不得重复执行业务。

**验收标准**：`IdempotencyFailedRetryConcurrencyTest` 4 例全过；后端累计 663 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 状态 CAS | FAILED→PROCESSING 的 UPDATE 带旧状态条件并按影响行数裁决 |
| 落败映射 | 重查 PROCESSING → CONFLICT；SUCCESS → REPLAY + 快照；FAILED → CONFLICT |
| 唯一索引边界 | DDL 唯一键只防首次 INSERT，状态跃迁由 CAS 兜底 |
| 口径复用 | 最新状态仍由 `IdempotencyRules.decide()` 判定，不复制规则 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='IdempotencyFailedRetryConcurrencyTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 663 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bo 实时推送管理补齐租户可见范围

**目标**：在线会话、在线数与推送目标按当前主体租户收敛；越权用户推送整单拒绝且无主体 fail-closed。

**验收标准**：`RealtimeAdminScopeTest` 5 例 + `RealtimeUserDirectoryAdapterTest` 2 例全过；后端累计 670 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 端口倒置 | realtime 定义 `RealtimeUserDirectoryPort`，system 适配器查用户表，不引入反向模块依赖 |
| 会话与计数 | 在线列表只含可见用户；在线总数按可见会话数求和 |
| 推送边界 | 广播按可见用户逐人推送；定向推送含范围外用户即 403，不执行任何投递 |
| 隔离与兜底 | 强隔离下用户查询带 `tenant_id`；无主体 / 无端口时 fail-closed |

```bash
cd java-admin-framework
mvn -o -pl scaffold-realtime,scaffold-system -am test -Dtest='RealtimeAdminScopeTest,RealtimeUserDirectoryAdapterTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 7, Failures: 0, Errors: 0
mvn -o test          # 预期 670 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bp 表单定义缓存键补齐租户维度

**目标**：强隔离下同名表单编码按租户分键缓存，避免跨租户渲染错误 Schema / 提交到错误目标。

**验收标准**：`FormDefinitionCacheKeyTenantTest` 3 例全过；后端累计 673 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 租户分键 | `T{tenantId}|{formCode}`；不同租户同名编码产生两个独立缓存条目 |
| 单租户兼容 | 隔离关闭时固定 `T0|{formCode}`，行为不变 |
| 写路径 | create / update / delete 继续 `refreshCache()` 全量失效，覆盖所有租户 |
| 边界 | 旧无前缀条目不会被命中，重启或写操作后清理 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='FormDefinitionCacheKeyTenantTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 673 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bq 表单编码补齐数据库唯一约束

**目标**：同一租户内未删除表单编码唯一；并发创建/改码由数据库兜底并返回清晰 409。

**验收标准**：`FormDefinitionUniqueIndexDdlTest` 3 例 + `FormDefinitionCodeConflictTest` 2 例全过；后端累计 678 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `form_code_active` 使逻辑删除行退出唯一键，允许删除后同编码重建 |
| 新库 | `ddl.sql` 内联生成列与 `uk_form_tenant_code_active(tenant_id, form_code_active)` |
| 存量库 | 升级脚本按「加列 → 去重（version/id）→ 建索引」顺序执行 |
| 冲突映射 | 服务层捕获 `DataIntegrityViolationException` → 409「表单编码已存在」 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='FormDefinitionUniqueIndexDdlTest,FormDefinitionCodeConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 5, Failures: 0, Errors: 0
mvn -o test          # 预期 678 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6br TokenVersion 缓存回填补齐失效代际

**目标**：回源加载期间发生强退/改密 bump 时，旧版本不得回填缓存；下一次校验必须看到新版本。

**验收标准**：`TokenVersionCacheFillRaceTest` 4 例全过；后端累计 682 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 代际推进 | `invalidate()` / `clear()` 先自增 generation，再移除条目 |
| 条件回填 | `putIfUnchanged(userId, version, generation)` 仅代际一致时写入 |
| 服务路径 | `currentVersion()` 回源前记录代际，读旧值期间 bump 则丢弃该次结果 |
| 兼容 | TTL、hit/miss/evict 统计与公开缓存 API 不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='TokenVersionCacheFillRaceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 682 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bs 系统变量管理端补齐配置值脱敏

**目标**：系统参数管理端点不回显 Webhook/口令类配置值；内部业务读取仍拿原文。

**验收标准**：`ConfigListSecretMaskTest` 4 例全过；后端累计 686 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 共用判定 | common `SensitiveConfigKeys` 统一键名语义；配置中心快照委托同一实现 |
| 管理出口 | 列表 / 分组 / 按键三类只读端点掩码 `configValue` 与 `defaultValue` |
| 内部读取 | `getByKey()` 保持原文，机器人适配器与系统配置端口行为不变 |
| 兼容 | 普通配置空值不抛异常；端点、请求字段与权限码不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='ConfigListSecretMaskTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 686 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bt 用户名补齐数据库唯一约束

**目标**：同一租户内未删除用户名唯一；并发创建同名账号由数据库兜底并返回清晰 409。

**验收标准**：`UserUsernameUniqueIndexDdlTest` 3 例 + `UserServiceUsernameConflictTest` 2 例全过；后端累计 691 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `username_active` 使逻辑删除行退出唯一键，允许删除后同用户名重建 |
| 新库 | `ddl.sql` 内联生成列与 `uk_user_tenant_username_active(tenant_id, username_active)` |
| 存量库 | 升级脚本按「加列 → 去重（version/id）→ 建索引」顺序执行 |
| 冲突映射 | 服务层捕获 `DataIntegrityViolationException` → 409「用户名已存在」，正常路径不受影响 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='UserUsernameUniqueIndexDdlTest,UserServiceUsernameConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 5, Failures: 0, Errors: 0
mvn -o test          # 预期 691 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bu 用户手机号 / 邮箱补齐数据库唯一约束

**目标**：同一租户内未删除且已绑定的手机号 / 邮箱唯一；并发绑定由数据库兜底并返回可读 409。

**验收标准**：`UserContactUniqueIndexDdlTest` 3 例 + `UserServiceContactConflictTest` 3 例 +
`ProfileServiceContactConflictTest` 3 例全过；后端累计 700 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `mobile_active` / `email_active` 使逻辑删除行与未绑定（NULL）退出唯一键，解绑后原值可复用 |
| 新库 | `ddl.sql` 内联生成列与 `uk_user_tenant_mobile_active` / `uk_user_tenant_email_active` |
| 存量库 | 升级脚本按「加列 → 手机号去重 → 邮箱去重 → 建索引」顺序执行 |
| 冲突定位 | 四处写路径捕获唯一键冲突后重查定位（用户名 → 手机 → 邮箱），返回与预校验一致的 409 文案 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='UserContactUniqueIndexDdlTest,UserServiceContactConflictTest,ProfileServiceContactConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 9, Failures: 0, Errors: 0
mvn -o test          # 预期 700 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bv 系统参数配置键补齐数据库唯一约束

**目标**：未删除配置键全局唯一；并发创建/改键由数据库兜底并返回清晰 409。

**验收标准**：`ConfigKeyUniqueIndexDdlTest` 3 例 + `ConfigServiceKeyConflictTest` 3 例全过；
后端累计 706 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `config_key_active` 使逻辑删除行退出唯一键，删除后可用同键重建 |
| 全局单列 | `sys_config` 为平台维表，唯一索引 `uk_config_key_active(config_key_active)` 不含 tenant 维度 |
| 存量库 | 升级脚本按「加列 → 去重（version/id）→ 建索引」顺序执行 |
| 冲突映射 | 服务层 create/update 捕获 `DataIntegrityViolationException` → 409「配置键已存在」，旧缓存无需补偿 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='ConfigKeyUniqueIndexDdlTest,ConfigServiceKeyConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 706 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bw 租户编码补齐数据库唯一约束

**目标**：未删除租户编码全局唯一；并发创建同名租户由数据库兜底并返回清晰 409。

**验收标准**：`TenantCodeUniqueIndexDdlTest` 3 例 + `TenantServiceCodeConflictTest` 2 例全过；
后端累计 711 例、前端 161 例、门禁 56 例全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `tenant_code_active` 使逻辑删除行退出唯一键，删除后可用同编码重建 |
| 全局单列 | `sys_tenant` 为平台维表，唯一索引 `uk_tenant_code_active(tenant_code_active)` 不含 tenant 维度 |
| 存量库 | 升级脚本按「加列 → 去重（version/id）→ 建索引」顺序执行 |
| 冲突映射 | create 捕获 `DataIntegrityViolationException` → 409「租户编码已存在」；tenant_code 不可变更，冲突面仅创建路径 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='TenantCodeUniqueIndexDdlTest,TenantServiceCodeConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 5, Failures: 0, Errors: 0
mvn -o test          # 预期 711 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bx 角色编码补齐数据库唯一约束

**目标**：未删除角色编码全局唯一；并发创建同编码角色由数据库兜底并返回清晰 409；
`existsByCode` 查重口径与唯一索引一致（显式全局，不被租户隔离收窄）。

**验收标准**：`RoleCodeUniqueIndexDdlTest` 3 例 + `RoleServiceCodeConflictTest` 2 例全过；
后端累计 716 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `role_code_active` 使逻辑删除行退出唯一键，删除后可用同编码重建 |
| 全局单列 | `sys_role` 为平台维表，唯一索引 `uk_role_code_active(role_code_active)` 不含 tenant 维度，与租户开通前缀规则的全局绑定键语义一致 |
| 存量库 | 升级脚本按「加列 → 去重（version/id）→ 建索引」顺序执行 |
| 冲突映射 | create 捕获 `DataIntegrityViolationException` → 409「角色编码已存在」；update 不改 `role_code`，冲突面仅创建路径 |
| 查重口径 | `existsByCode` 改用 `SqlWriters.countGlobal` 显式全局，避免强隔离开启时被隐式收窄导致跨租户同编码漏检 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='RoleCodeUniqueIndexDdlTest,RoleServiceCodeConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 5, Failures: 0, Errors: 0
mvn -o test          # 预期 716 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6by 开放平台客户端 ID 补齐数据库唯一约束

**目标**：未删除客户端 ID 全局唯一；并发注册同 `client_id` 由数据库兜底并返回清晰 409；
`existsByClientId` 查重口径与 OAuth2 全局认证链路、唯一索引一致。

**验收标准**：`OpenApiClientIdUniqueIndexDdlTest` 3 例 + `OpenApiClientServiceIdConflictTest`
2 例全过；后端累计 721 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `client_id_active` 使逻辑删除行退出唯一键，删除后可用同 ID 重建 |
| 全局单列 | OAuth2 授权服务器按 `client_id` 无租户维度全局认证，唯一索引 `uk_openapi_client_id_active(client_id_active)` 不含 tenant 维度 |
| 存量库 | 升级脚本按「加列 → 去重（version/id）→ 建索引」顺序执行；被去重行须重新注册换发密钥 |
| 冲突映射 | create 捕获 `DataIntegrityViolationException` → 409「客户端 ID 已存在」；update 不改 `client_id`，冲突面仅创建路径 |
| 查重口径 | `existsByClientId` 改用 `SqlWriters.countGlobal` 显式全局（含逻辑删除过滤），避免强隔离开启时被隐式收窄导致跨租户同 ID 漏检 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='OpenApiClientIdUniqueIndexDdlTest,OpenApiClientServiceIdConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 5, Failures: 0, Errors: 0
mvn -o test          # 预期 721 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6bz 机构编码补齐数据库唯一约束

**目标**：同租户内未删除机构编码唯一；并发创建/改码由数据库兜底并返回清晰 409。

**验收标准**：`OrgCodeUniqueIndexDdlTest` 3 例 + `OrgServiceCodeConflictTest` 3 例全过；
后端累计 727 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `org_code_active` 使逻辑删除行退出唯一键，删除后可用同编码重建 |
| 租户内唯一 | `sys_org` 为业务表（各租户独立机构树），唯一索引 `uk_org_tenant_code_active(tenant_id, org_code_active)` 含 tenant 维度，与 `existsByCode` 租户隔离查重口径一致 |
| 存量库 | 升级脚本按「加列 → 去重（tenant + version/id）→ 建索引」顺序执行 |
| 冲突映射 | create/update 捕获 `DataIntegrityViolationException` → 409「机构编码已存在」；`update` 允许改写 `org_code`，冲突面含更新路径 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='OrgCodeUniqueIndexDdlTest,OrgServiceCodeConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 727 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ca 字典编码补齐数据库唯一约束

**目标**：未删除字典编码全局唯一；并发创建/改码由数据库兜底并返回清晰 409。

**验收标准**：`DictCodeUniqueIndexDdlTest` 3 例 + `DictTypeServiceCodeConflictTest` 3 例全过；
后端累计 733 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `dict_code_active` 使逻辑删除行退出唯一键，删除后可用同编码重建 |
| 全局单列 | `sys_dict_type` 为平台维表，唯一索引 `uk_dict_code_active(dict_code_active)` 不含 tenant 维度，与 `existsByCode` 全局口径一致 |
| 存量库 | 升级脚本按「加列 → 去重（version/id）→ 建索引」顺序执行；被去重类型的字典数据须先归并 |
| 冲突映射 | create/update 捕获 `DataIntegrityViolationException` → 409「字典编码已存在」；`update` 允许改写 `dict_code`，冲突面含更新路径 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='DictCodeUniqueIndexDdlTest,DictTypeServiceCodeConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 733 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6cb 脱敏策略编码补齐数据库唯一约束

**目标**：同租户内未删除策略编码唯一；并发创建/改码由数据库兜底并返回清晰 409。

**验收标准**：`MaskStrategyCodeUniqueIndexDdlTest` 3 例 +
`MaskStrategyServiceCodeConflictTest` 3 例全过；后端累计 739 例、前端 161 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `strategy_code_active` 使逻辑删除行退出唯一键，删除后可用同编码重建 |
| 租户内唯一 | `sys_mask_strategy` 为业务表，解析面按 tenant_id 加载启用策略，唯一索引 `uk_mask_strategy_code_active(tenant_id, strategy_code_active)` 含 tenant 维度，与 `existsByCode` 租户隔离查重口径一致 |
| 存量库 | 升级脚本按「加列 → 去重（tenant + version/id）→ 建索引」顺序执行 |
| 冲突映射 | create/update 捕获 `DataIntegrityViolationException` → 409「策略编码已存在」；`update` 允许改写 `strategy_code`，冲突面含更新路径；冲突发生在 refreshCache 之前，解析面缓存无需补偿 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='MaskStrategyCodeUniqueIndexDdlTest,MaskStrategyServiceCodeConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 739 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6cc 通知模板编码补齐数据库唯一约束

**目标**：同租户内未删除模板编码唯一；并发创建/改码由数据库兜底并返回清晰 409。

**验收标准**：`NotificationTemplateCodeUniqueIndexDdlTest` 3 例 +
`NotificationTemplateServiceCodeConflictTest` 3 例全过；后端累计 745 例、前端 161 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `template_code_active` 使逻辑删除行退出唯一键，删除后可用同编码重建 |
| 租户内唯一 | `sys_notification_template` 为业务表，发送侧经租户隔离查询取模板，唯一索引 `uk_notification_template_code_active(tenant_id, template_code_active)` 含 tenant 维度，与 `existsByCode` 租户隔离查重口径一致 |
| 存量库 | 升级脚本按「加列 → 去重（tenant + version/id）→ 建索引」顺序执行 |
| 冲突映射 | create/update 捕获 `DataIntegrityViolationException` → 409「模板编码已存在」；`update` 允许改写 `template_code`，冲突面含更新路径 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='NotificationTemplateCodeUniqueIndexDdlTest,NotificationTemplateServiceCodeConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 745 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6cd 工作流流程编码补齐数据库唯一约束

**目标**：同租户内未删除流程编码唯一；并发创建同 key 由数据库兜底并按幂等语义返回既有设计。

**验收标准**：`WorkflowProcessKeyUniqueIndexDdlTest` 3 例 +
`WorkflowDesignServiceKeyConflictTest` 3 例全过；后端累计 751 例、前端 161 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `process_key_active` 使逻辑删除行退出唯一键；墓碑改名 + 生成列双重退出，删除后同 key 可重建 |
| 租户内唯一 | `wf_workflow_design` 为业务表（每租户一个 process_key 一条设计行，版本原地递增），唯一索引 `uk_tenant_key(tenant_id, process_key_active)` 含 tenant 维度，索引名与 delete 墓碑注释假设一致 |
| 存量库 | 升级脚本按「加列 → 去重（tenant + version/id）→ 建索引」顺序执行；被去重行草稿须人工归并 |
| 冲突映射 | create 捕获 `DataIntegrityViolationException` 后重查返回既有设计（幂等语义）；重查为空才 409「流程编码已存在」；update（save）不改 process_key，冲突面仅创建路径 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-workflow -am test -Dtest='WorkflowProcessKeyUniqueIndexDdlTest,WorkflowDesignServiceKeyConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 751 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ce 岗位编码补齐数据库唯一约束

**目标**：同租户内未删除岗位编码唯一；并发创建/改码由数据库兜底并返回清晰 409。

**验收标准**：`PostCodeUniqueIndexDdlTest` 3 例 + `PostServiceCodeConflictTest` 3 例全过；
后端累计 757 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `post_code_active` 使逻辑删除行退出唯一键，删除后可用同编码重建 |
| 租户内唯一 | `sys_post` 为业务表，唯一索引 `uk_post_tenant_code_active(tenant_id, post_code_active)` 含 tenant 维度，与 `assertCodeAbsent` 租户隔离查重口径一致 |
| 存量库 | 升级脚本按「加列 → 去重（tenant + version/id）→ 建索引」顺序执行 |
| 冲突映射 | create/update 捕获 `DataIntegrityViolationException` → 409「岗位编码已存在」；`update` 允许改写 `post_code`，冲突面含更新路径 |
| 负向结论 | `sys_job.task_key` 为处理器路由键（Quartz 注册键按 jobId 构造），不加唯一约束 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='PostCodeUniqueIndexDdlTest,PostServiceCodeConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 757 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6cf 字典数据值补齐数据库唯一约束

**目标**：同一租户同一字典类型下未删除字典值唯一；并发创建/改值由数据库兜底并返回清晰 409。

**验收标准**：`DictDataValueUniqueIndexDdlTest` 3 例 + `DictDataServiceValueConflictTest`
3 例全过；后端累计 763 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 唯一口径 | 生成列 `dict_value_active` 使逻辑删除行退出唯一键，删除后可用同值重建 |
| 三元组唯一 | `sys_dict_data` 为业务表，唯一索引 `uk_dict_tenant_type_value_active(tenant_id, dict_type_code, dict_value_active)` 含 tenant + type 维度，与 `existsByTypeAndValue` 租户隔离查重口径一致 |
| 存量库 | 升级脚本按「加列 → 去重（tenant + type + version/id）→ 建索引」顺序执行；被去重行须人工确认标签归并 |
| 冲突映射 | create/update 捕获 `DataIntegrityViolationException` → 409「该字典类型下字典值已存在」；`update` 允许改写 `dict_type_code` / `dict_value`，冲突面含更新路径；冲突发生在缓存更新前，`dict-data` 缓存无需补偿 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='DictDataValueUniqueIndexDdlTest,DictDataServiceValueConflictTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 763 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6cg 升级脚本统一存在性守卫

**目标**：全部 `upgrade_*.sql` 加列 / 建索引带存在性守卫，可安全重复执行，不绕过 no-procedure 门禁。

**验收标准**：`UpgradeScriptGuardDdlTest` 3 例 + 既有 15 个 `*UniqueIndexDdlTest`（45 例）
全过；后端累计 766 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 守卫必在 | 每个脚本至少一个 `information_schema` 存在性守卫块（列：COLUMNS 按表+列；索引：STATISTICS 按表+索引名） |
| 执行方式 | `IF(...)` 动态 SQL + `PREPARE stmt / EXECUTE stmt / DEALLOCATE PREPARE stmt`，标准 SQL 非存储过程 |
| 无裸 DDL | 行首不得直接出现 `ALTER TABLE` / `CREATE UNIQUE INDEX` 语句（守卫字符串内除外） |
| 脚本头注释 | 「执行约束」行说明守卫语义与可重复执行；init README 同步更新 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin -am test -Dtest='UpgradeScriptGuardDdlTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 766 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0（no-procedure 检查确认动态 SQL 合规）
```

### 3.6ch 清理遗留工作流死表

**目标**：`wf_definition_ext` / `wf_node_config` 两张被 `wf_workflow_design` 取代的死表
从 DDL 与 `SqlTables` 移除；存量库提供带守卫的清理脚本。

**验收标准**：`LegacyWorkflowTablesRemovalDdlTest` 3 例全过；后端累计 769 例、
前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| DDL 收敛 | 新库 DDL 不再声明两张死表；接代表 `wf_workflow_design`（含 `uk_tenant_key`）完整保留 |
| 常量移除 | `SqlTables` 删除 `WF_DEFINITION_EXT` / `WF_NODE_CONFIG`，编译通过即证明无引用残留 |
| 存量库 | `upgrade_drop_legacy_workflow_tables.sql` 按 `information_schema.TABLES` 精确守卫，可安全重复执行，空库双双跳过 |
| 防御保留 | `TenantIsolationAuditService` 的「无 tenant_id 列跳过租户过滤」守卫语义不变，注释示例泛化 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin -am test -Dtest='LegacyWorkflowTablesRemovalDdlTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 769 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

### 3.6ci SqlTables ↔ DDL 结构一致性回归

**目标**：`SqlTables` 的 `TableRef` 常量与 `db/init/ddl.sql` 建表声明双向一致，
防止「删表忘删常量 / 加常量忘建表」复发。

**验收标准**：`SqlTablesDdlConsistencyDdlTest` 2 例全过；后端累计 771 例、前端 161 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 双向一致 | TableRef 表名集合 == DDL CREATE TABLE 集合 − 白名单（`schema_baseline` 部署校验元数据表） |
| 抽样锚点 | 接代表 `wf_workflow_design` 必须有常量且列集含 `process_key` |
| 漂移报错 | 断言消息区分两个方向（缺 DDL / 缺常量），并提示排查路径 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin -am test -Dtest='SqlTablesDdlConsistencyDdlTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 2, Failures: 0, Errors: 0
mvn -o test          # 预期 771 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

---

### 3.6cj 通知多渠道规则链纯函数回归

**目标**：通知链路两端纯函数的直接回归——发送记录摘要/脱敏口径
（`NotificationRecordRules`）与短信/邮件发送前校验（`SmsRules` / `EmailRules`）——
确保掩码、截断、注入净化与上限拒绝不静默漂移。

**验收标准**：3 个测试类 16 例全过；后端累计 787 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 筛选归一 | 渠道/结果值大小写不敏感；非法或空白返回 null（调用方忽略该条件，不带入 SQL） |
| 摘要口径 | 控制符折叠 + 连续空格合并 + 截断省略号；extra 最多 5 键、单值 32 字符 |
| 脱敏同源 | 手机 `138****8000` / 邮箱 `z***@example.com` / webhook 抹 query 为 `?***`；IN_APP 按用户/角色/机构维度（全空「未知」）；WEBSOCKET 空为「广播」；接收数与摘要同源（广播 0、WEBHOOK 1） |
| 短信约束 | 号码容忍 +86/86 前缀与分隔符；批量保序去重、超 100 拒绝；签名剔除控制符按含括号总长 32 截断；内容含签名超 500 拒绝 |
| 邮件约束 | 地址须点号后缀且 ≤254；报文头 CRLF/TAB 净化折叠（防邮件头注入）；收件人超 50 拒绝；发件人/收件人/主题/正文逐项 400 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='NotificationRecordRulesTest,SmsRulesTest,EmailRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 16, Failures: 0, Errors: 0
mvn -o test          # 预期 787 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：断言须与实现精确对齐——`TextUtils.truncate` 为纯截断（省略号由 `summarize`
流水线拼接）；`appendSignature` 控制符为剔除而非替换空格；`List.of` 不接受 null
（含 null 入参须用 `Arrays.asList`）。

---

### 3.6ck 安全域规则链纯函数回归

**目标**：安全域 4 个纯函数规则类（忘记密码核验 / 密码历史复用与裁剪 / OAuth2 自省
响应 / 列权限码与校验）的直接回归，锁定防账号枚举、null 安全、裁剪排序与非法码拒绝口径。

**验收标准**：4 个测试类 17 例全过；后端累计 804 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 防账号枚举 | 库中字段全空与凭据错误同口径拒绝；空值永不匹配（防空串撞空库）；失败原因不区分 |
| 密码历史 | 任一历史哈希命中即复用；null 候选/空列表/null 项容错不误报；按 createdAt 降序保留最近 N 条，createdAt null 视为最旧优先裁剪 |
| OAuth2 自省 | RFC 7662 标准声明映射；username 缺省回退 sub；可选声明缺省不进响应体；失效令牌仅 `{active:false}` |
| 列权限 | `<resourceCode>:column:<field>` 派生/解析互逆；非法码（缺分隔符/段空/段纯空白）返回 null；合并去重保留首次声明、strategy 回退 MASK；注解校验错误聚合 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='ForgotPasswordRulesTest,PasswordHistoryRulesTest,OAuth2IntrospectRulesTest,ColumnPermissionRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 17, Failures: 0, Errors: 0
mvn -o test          # 预期 804 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`idsToPrune` 返回待删 id 的顺序为「从新到旧」（javadoc 已由「从旧到新」修正
对齐实现，删除顺序对调用方无语义影响）。

---

### 3.6cl 基础层规则链纯函数回归

**目标**：scaffold-common / scaffold-framework 5 个纯函数规则类（分页护栏 / 消息信封 /
网关窗口 / 租户校验 / 租户隔离态势）的直接回归，锁定「前后端阈值同源、幂等补洞口径、
静态快照组装」三处易漂移点。

**验收标准**：5 个测试类 22 例全过；后端累计 826 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 分页护栏 | page<1 归 1、size 钳制 [1,100]；负页码 long 防溢出；OFFSET 上限 5000 严格大于；文案逐字模板（与前端 keyset 阈值同源） |
| 消息信封 | `seq > lastAcked+1` 补洞计数；重复/滞后幂等丢弃；水位单调不减防回退 |
| 网关窗口 | 窗口长度非正归一 1s（防取模除零）；起点对齐窗口整数倍 |
| 租户校验 | ID 非负 + 0 号平台租户；归一拒绝负数/非数字（不静默回落）；编码 3–64 大写白名单；联系人空值视为未填；全字段错误聚合 |
| 隔离态势 | DISABLED（enforce=false 或快照未注入）/ OK（自洽+作用域字段）/ INVALID（platform-tables 空，含修正建议）；`@AfterEach` 复位静态快照防残留 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common,scaffold-framework -am test -Dtest='PagingRulesTest,EnvelopeRulesTest,GatewayWindowRulesTest,TenantRulesTest,TenantIsolationRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 22, Failures: 0, Errors: 0
mvn -o test          # 预期 826 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`TenantIsolationRules` 依赖 `TenantEnforcement` 静态快照与 `TenantContext`
线程作用域，测试结束必须复位（`configure(null)` + `clear()`），否则静态态会跨测试残留。

---

### 3.6cm 通知治理规则链纯函数回归

**目标**：通知治理链 4 个纯函数规则类（退订追加 / 聚合摘要 / 通知中心 / 模板）的
直接回归，锁定「退订尾注回落、聚合补洞保留、条目合并排序、模板变量安全渲染」口径。

**验收标准**：4 个测试类 20 例全过；后端累计 846 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 退订追加 | null 链接原样返回；正常追加尾注；追加后超长整体回落原正文（不拦长度门） |
| 聚合摘要 | 白名单大小写不敏感、空白 msgType 归一 NOTICE；单行摘要标题优先/截 80 无省略号；保留最新 N 条不改入参；渲染「…共N条」补偿后缀 |
| 通知中心 | 条目数收敛 [1,50] 而非拒绝；公告+站内信合并 occurredAt 倒序、null 沉底、稳定同序 |
| 模板 | `${var}` 提取保序去重、非法变量名不提取；渲染缺变量原样保留、quoteReplacement 防注入；编码/名称/渠道/内容错误聚合 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='UnsubscribeAppendRulesTest,NotificationDigestRulesTest,NotificationCenterRulesTest,NotificationTemplateRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 20, Failures: 0, Errors: 0
mvn -o test          # 预期 846 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`UnsubscribeAppendRules` 以 null 为「不追加」信号（调用方 `links.get(...)`
缺省即 null），空白链接不在铸造产物中出现，回归锁定该口径。

---

### 3.6cn 已读回执与在线会话规则链纯函数回归

**目标**：催办收敛共享规则、公告/站内信已读回执（两种投递模型的分母口径）、
在线会话展示状态优先级与心跳节流、登录限制白名单与生效判定的直接回归。

**验收标准**：5 个测试类 18 例全过；后端累计 864 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 催办收敛 | null 取默认 100；越界收敛 [1,500] 而非报错（公告/站内信委托同一共享规则） |
| 公告回执 | 分母缺失返回 0 不造分母；已读率一位小数、分子钳制；仅 PUBLISHED 可催办 |
| 站内信回执 | eager 模型分母天然存在；`hasUnread` 门控无未读不催办 |
| 会话状态 | RESTRICTED > IDLE > ONLINE 优先级；null 活跃时间显示 ONLINE；空闲「严格大于」阈值；心跳恰等间隔视为到点 |
| 登录限制 | 时长白名单 7 档拒绝任意数值；长期(0) 不到期；生效判定 ACTIVE 且未过期（isAfter 严格），到期未扫到亦放行 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='RemindLimitRulesTest,AnnouncementReadRulesTest,MessageReadRulesTest,OnlineSessionRulesTest,RestrictionRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 18, Failures: 0, Errors: 0
mvn -o test          # 预期 864 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：公告（懒插入，分母为发布时活跃用户快照）与站内信（eager 投递，分母为回执
行数）分母口径不同，测试分别锁定防互串；`RestrictionRules.isActive` 与
`OnlineSessionRules.displayStatus` 共用同一限制生效判定来源，防口径分裂。

---

### 3.6co 参数分组与运营总览规则链纯函数回归

**目标**：收官规则类覆盖缺口——配置分组、运营总览/趋势、短信记录、租户开通管理员
校验四个纯函数规则类的直接回归。

**验收标准**：4 个测试类 20 例全过；后端累计 884 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 配置分组 | 首个 `.` 前缀派生分组，无前缀归 other；import/export 同组；分组字典不可变视图 |
| 运营总览 | 计数与可观测快照负值归零；趋势天数收敛 [1,90]；稀疏点补齐连续日期（缺失 0、重复取首个、null 跳过）；metricOrder 稳定序 |
| 短信记录 | 号码掩码/保序拼接；摘要控制符折叠 + 截 200 省略号；状态仅 SUCCESS/FAILED；网关按枚举名匹配未知忽略 |
| 租户开通 | 角色/部门编码大写派生；管理员五项结构错误聚合；用户名空白回落 admin；密码复杂度结构通过后兜底、结构不通过短路 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='ConfigGroupRulesTest,DashboardRulesTest,SmsRecordRulesTest,TenantProvisioningRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 20, Failures: 0, Errors: 0
mvn -o test          # 预期 884 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`PasswordPolicy.validate` 逐条校验（长度→大小写→数字→特殊字符→弱口令库），
首条失败即抛出，断言按拦截顺序取首条文案；`List.of` 不接受 null 元素（含 null 入参
须用 `Arrays.asList`）。至此全仓 `*Rules` 纯函数规则类均已具备直接回归。

---

### 3.6cp 基础件纯逻辑回归（文本/客户端 IP/消息编解码）

**目标**：`TextUtils`（截断单一事实来源）、`ClientIpResolver`（可信跳数取值）、
实时通道二进制协议 `ControlCodec` / `FrameCodec` 的直接回归，锁定线编码契约与
防伪造/防恶意大帧的协议防御。

**验收标准**：4 个测试类 21 例全过；后端累计 905 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 文本截断 | 纯截断无省略号；null 原样；max≤0 空串（四处规则类收敛来源） |
| 客户端 IP | 跳数 0 不采信 XFF；自右向左取倒数第 k 段；伪造超长链路回落 remoteAddr；IPv4 端口/IPv6 方括号剥离、IPv6 原文不动 |
| 控制帧 | ACK zigzag64 全值域往返；PING/PONG 4 字节裸帧；魔数/版本/类型/帧尾残留四类违规拒绝 |
| 数据帧 | Envelope 含/缺 traceId 对称往返；UTF-8 载荷无损；payload 声明 >1MB 拒绝；looksComplete 预检 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='TextUtilsTest,ClientIpResolverTest,ControlCodecTest,FrameCodecTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 21, Failures: 0, Errors: 0
mvn -o test          # 预期 905 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：XFF 链路语义——右侧 `trustedProxyCount` 跳为可信代理，remoteAddr 本身不入
XFF；客户端取倒数第 k 段。双级代理下 XFF 末段亦为可信代理，客户端即首段。

---

### 3.6cq 校验器原语回归（导入字段/领域校验/定时任务参数）

**目标**：`ImportValidators`（错误收集式导入校验）、`DomainValidators`（Service 入口
校验原语）、`JobValidator`（定时任务三触发类型分支）的直接回归。

**验收标准**：3 个测试类 16 例全过；后端累计 921 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 导入校验 | `collect` 过滤 null/空白、不可变返回；必填/长度/整数范围/枚举/正则五原语的可空语义与错误文案（附当前长度、列出合法值） |
| 领域校验 | 白名单通过返回原值；枚举名精确匹配（优于 valueOf）；闭区间范围与非负，统一抛 400 |
| 任务校验 | 公共字段守卫顺序；CRON 复用 Quartz 解析器（5 段归一 6 段）；SIMPLE 5 秒下界；ONE_TIME 须未来；params JSON 上限 2048 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common,scaffold-job -am test -Dtest='ImportValidatorsTest,DomainValidatorsTest,JobValidatorTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 16, Failures: 0, Errors: 0
mvn -o test          # 预期 921 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`JobValidator.validate` 校验顺序为 名称 → taskKey → 触发类型 → 分支 →
params；`QuartzCron.SMALLEST_SCHEDULE_IN_SECONDS = 5` 为 SIMPLE 与
`JobIntervalUnit` 共享下界。

---

### 3.6cr 密钥解析与租户启动护栏回归

**目标**：`SecretResolver`（JWT 密钥轮换入口）与 `TenantEnforcementValidator`
（M19 启动护栏 fail-fast）的直接回归。

**验收标准**：2 个测试类 6 例全过；后端累计 927 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 密钥解析 | 双键覆盖写入；部分提供仅覆盖提供键；空密钥源不动原值（轮换初值/随机临时密钥保持） |
| 启动护栏 | 默认 enforce=false 零回归放行 + run 时防御性注入快照；合法配置通过；platform-tables 为空抛「应用启动中止」含修正建议 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security,scaffold-framework -am test -Dtest='SecretResolverTest,TenantEnforcementValidatorTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 927 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`SecretResolver` 仅应在 `resolveSigningKey()` 首次调用前执行（经
`@DependsOn` 保证顺序）；`TenantEnforcementValidator` 依赖静态快照，测试结束须
`configure(null)` 复位防跨测试残留。

---

### 3.6cs 工作流设计图校验回归

**目标**：`WorkflowDesignValidator`（发布前图结构校验）的直接回归，锁定
「BPMN 合法、可部署、可流转到底」的全部校验分支。

**验收标准**：1 个测试类 11 例全过；后端累计 938 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 图完整性 | 唯一 START、至少一个 END、连线非 null、节点 id 唯一且标识符形态（友好 400 优先于 NPE） |
| 审批配置 | 审批模式/受让人类型/驳回策略白名单；RATIO 比例 ∈ (0,1]；USER 必填表达式 |
| 拓扑约束 | 连线引用存在性；END 无出边；非分支节点单出边（带驳回策略审批豁免）；START 恰一出边；无死路；自环必须可达 END |
| 分支约束 | GATEWAY 出边须有条件或单条默认边；默认边至多一条 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest='WorkflowDesignValidatorTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 11, Failures: 0, Errors: 0
mvn -o test          # 预期 938 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：校验顺序固定（key → 节点 → 起止 → 审批配置 → 连线 → 出度 → 默认边 →
可达性），断言按该顺序取首个错误。

---

### 3.6ct BPMN 编译器回归

**目标**：`BpmnWorkflowBuilder`（设计图 → BPMN XML）的直接回归，锁定节点映射、
驳回网关自动插入、条件/默认流写法——防改动静默破坏 Flowable 部署。

**验收标准**：1 个测试类 7 例全过；后端累计 945 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 节点映射 | SERVICE/CC → serviceTask + 委托类；START 固定 `start`；flow id = 设计边 id；审批 → userTask 多实例（assignees 变量注入 + 阈值完成条件） |
| 驳回机制 | 带策略审批自动插 `<id>_rejectgw`；出边改源网关；条件边 `${rejected_<id> == true}`；END/SPECIFIC/PREVIOUS 分派；SPECIFIC 指向 START 回落 |
| 分支 | 设计边裸表达式经 `${}` 包裹；默认边写网关 `default` 属性 |
| 防御 | 构建前先经结构校验，非法图 400 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest='BpmnWorkflowBuilderTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 7, Failures: 0, Errors: 0
mvn -o test          # 预期 945 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：XML 序列化转义——`>=` 在文本中为 `&gt;=`（断言锚定变量名）；`rejectedEnd`
终点恒存在（兜底汇点），「未配置驳回策略」断言锚定 `_rejectgw`。

---

### 3.6cu 基础组件回归（雪花 ID/本地密钥源/JWT 转换器）

**目标**：`IdGenerator`（主键生成入口）、`LocalSecretProvider`（密钥源默认实现）、
`JwtAuthConverter`（鉴权 principal 装配点）的直接回归。

**验收标准**：3 个测试类 9 例全过；后端累计 954 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 雪花 ID | workerId 10 位边界；位段结构（worker 12–21 位、时间戳近当前、符号位 0）；批量 1000 唯一且严格递增 |
| 密钥源 | 逻辑键命中/未命中/null 键 empty |
| JWT 转换 | 数字 subject → 交互式用户全声明映射（数值按 Number 防转型异常）；tokenVersion 缺失回落 1、tenantId 缺失保留 null（禁硬编码 0）；非数字 subject → OAuth2 客户端（scope→SCOPE_ 权限）；clientId/client_id 双声明 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common,scaffold-security -am test -Dtest='IdGeneratorTest,LocalSecretProviderTest,JwtAuthConverterTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 9, Failures: 0, Errors: 0
mvn -o test          # 预期 954 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`IdGenerator` 为静态单例，测试 `@AfterEach` 须复位 workerId=1；
`JwtAuthConverter` 的「租户声明缺失保留 null」口径与多租户隔离强相关，禁止改为 0。

---

### 3.6cv 编解码原语与 JWT 密钥轮换回归（Varint/JwtKeyRotationService/JwtProvider）

**目标**：`Varint`（LEB128 + ZigZag + `Reader` 游标，实时通道协议序列化）、
`JwtKeyRotationService`（kid 密钥路由）、`JwtProvider`（Access Token 签发/解析）的直接回归。

**验收标准**：3 个测试类 27 例全过；后端累计 981 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| Varint 编码 | ZigZag 32/64 边界往返（Long.MIN/MAX）；varintSize 与实际写入长度一致（1~10 字节）；无符号/zigzag 写读往返；偏移顺序编码 |
| Varint 防御 | 缓冲区不足 IAE；Reader 窗口校验；截断延续序列、第 10 字节越界（数据位 >1 或延续位残留）CE；readBytes 负长度/越界；readString 长度上限与负长度前缀；expectEnd 帧尾残留 |
| 密钥轮换 | keyFor 四分支：null kid 回退当前（兼容旧 token）/ 当前 kid 同实例 / 上一版 kid 命中 previousKey 且与当前不同 / 未知 kid empty；未配 previousJwtSecret 时 previousKey empty |
| Token 签发解析 | generate→parse 声明无损（含 tenantId 下发防跨租户隔离失效）；kid 头写入；tokenVersion 缺省 1；null 集合序列化空串；上一版密钥签发旧 token 轮换期可解析；未知 kid 与外来签名密钥均拒绝 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common,scaffold-security -am test -Dtest='VarintTest,JwtKeyRotationServiceTest,JwtProviderTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 27, Failures: 0, Errors: 0
mvn -o test          # 预期 981 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：jjwt 0.12 解析侧将 `aud` 规范化为集合，断言用 `claims.getAudience()`；
`Varint.Reader(null)` 抛 NPE（单参构造先取 `buf.length`）；HS256 密钥 ≥256 位，
测试用 32 字节确定性密钥。

---

### 3.6cw 审批受让人解析回归（AssigneeResolver）

**目标**：工作流审批节点受让人解析（USER/ROLE/ORG/INITIATOR/INITIATOR_MANAGER）
与发布期配置校验（validateConfig）的直接回归。测试缺口消减系列至此收尾。

**验收标准**：1 个测试类 23 例全过；后端累计 1004 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| resolve | USER 逗号解析（去空白/跳空片段/空表达式→空列表）；assigneeType 缺省 USER、大小写不敏感；INITIATOR 返回发起人；ROLE 角色码→角色ID→成员用户（空表达式/未知角色 fail-fast）；ORG 部门成员解析；INITIATOR_MANAGER 主部门+MANAGER 角色组合（主部门未知 NOT_FOUND/无主管角色 VALIDATION_ERROR） |
| validateConfig | ROLE/ORG/USER 空表达式与非法/不存在引用全部拒绝且错误消息含节点定位；合法配置通过；运行时推导类型零查库 |
| 桩策略 | Mockito 打桩 DynamicMapper 按 SQL 目标表路由罐头数据，真实 DSL 渲染/绑定/Record 转换链路全程参与 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest='AssigneeResolverTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 23, Failures: 0, Errors: 0
mvn -o test          # 预期 1004 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：org+role 组合查询外层表是 `sys_user_role`（内嵌 `sys_user_org` 子查询），
SQL 路由必须先判 `sys_user_role`；罐头行键须与投影裸列名一致（`user_id`/`id`）；
resolve 对 ORG 非数字表达式抛原生 NumberFormatException 为既有行为（发布期由
validateConfig 拦截），测试按实际行为断言。

### 3.6cx 复制总线去重表 FIFO 有界淘汰回归（ReplicationBus）

**目标**：`ReplicationBus`（R4 多区域复制）去重表的 FIFO 有界淘汰与并发登记原子性回归
（配合修复：原 `ConcurrentHashMap` 随机清空一半的淘汰策略改为 `LinkedHashMap` FIFO + 锁内原子登记）。

**验收标准**：1 个测试类 6 例全过；后端累计 1006 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 幂等去重 | 同 eventId 仅扇出一次并计入 duplicates；无拓扑/无目标时空返回但仍登记 |
| FIFO 有界 | 填满 MAX_SEEN+1 后最旧事件淘汰（重放按新事件、tracked 恒为 MAX_SEEN）；最新/窗口内事件重放仍去重 |
| 并发原子性 | 16 线程 × 50 并发 replicate 同一 eventId：交付恰好 1 次、duplicates=799 |
| 拓扑扇出 | 在线对端、排除源单元、离线/未知单元跳过 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='ReplicationBusTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 1006 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：满载后重放已淘汰的最旧事件按新事件处理是有界去重的固有语义，长窗口幂等
由外部目标自身持久化 eventId（Kafka 适配器）；`replicate` 持锁仅做内存登记与淘汰，
投递在锁外；并发去重依赖 `synchronized(seen)`，勿拆散登记与淘汰。

### 3.6cy 看板模板编码唯一约束与状态白名单回归

**目标**：`sys_dashboard_template.template_code` 数据库唯一约束（租户维度生成列模式）与
`DashboardTemplateService` 编码查重/唯一键冲突转 409/状态白名单校验的直接回归。

**验收标准**：2 个测试类 13 例 + 守卫登记全过；后端累计 1019 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| DDL | 生成列 `template_code_active`（deleted=0 取编码否则 NULL）+ `uk_dashboard_template_code_active(tenant_id, template_code_active)`；被覆盖的普通索引从新库移除；升级脚本加列→去重(PARTITION BY tenant_id)→建索引→守卫式移除旧索引 |
| 编码查重 | create 重复 409「看板模板编码已存在」且不走插入；update 改码查重（排除自身）、未改码跳过查重；并发窗口唯一键冲突统一转 409（DataIntegrityViolationException 捕获） |
| 状态白名单 | create/update 的 status 须为 DRAFT/PUBLISHED/OFFLINE 精确匹配；非法值 400 且不触发查重；白名单内显式指定放行；409 错误码断言 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-workbench -am test -Dtest='DashboardTemplateCodeUniqueIndexDdlTest,DashboardTemplateConflictStatusTest,UpgradeScriptGuardDdlTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期全过（3 + 10 + 3）
mvn -o test          # 预期 1019 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：存量库执行升级脚本前须备份并在停写窗口执行；被去重模板的外发引用须先归并；
`template_code_active` 为生成列，业务无需感知；`JwtProviderTest` 的顺序断言依赖显式
`LinkedHashSet.add` 构造（`Set.of` 哈希序跨 JVM 不稳定），勿改回集合拷贝构造。

### 3.6cz 菜单编码唯一约束回归

**目标**：`sys_menu.menu_code` 数据库唯一约束（平台表全局单列生成列模式）与
`MenuService` 编码查重/唯一键冲突转 409 的直接回归。

**验收标准**：2 个测试类 10 例 + 守卫登记全过；后端累计 1029 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| DDL | 生成列 `menu_code_active`（deleted=0 取编码否则 NULL）+ 全局单列唯一索引 `uk_menu_code_active`（平台表口径，含反例断言禁租户维度键）；升级脚本加列→去重(保留最新 id，无 version 列)→建索引，并提示 sys_role_menu 绑定先归并 |
| 编码查重 | create 重复 409「菜单编码已存在」且不走插入；update 改码查重（排除自身）、未改码跳过查重；并发窗口唯一键冲突统一转 409；409 错误码断言 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-admin,scaffold-system -am test -Dtest='MenuCodeUniqueIndexDdlTest,MenuServiceCodeConflictTest,UpgradeScriptGuardDdlTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期全过（3 + 7 + 3）
mvn -o test          # 预期 1029 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：存量库执行升级脚本前须备份并在停写窗口执行；`sys_role_menu` 按菜单 id 绑定，
被去重菜单的绑定须先归并；`sys_menu` 无 version 列，去重保留最新 id。

### 3.6da 栏目状态白名单回归

**目标**：`CmsCategoryService.create/update` 状态字段白名单校验（ACTIVE/DISABLED）与
`CmsCategoryRules` 状态规范化纯函数的直接回归。全仓记录型实体状态字段白名单收口至此完成。

**验收标准**：2 个测试类 7 例全过；后端累计 1036 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 状态规范化 | null/空白 → ACTIVE 缺省（与历史语义一致）；trim + 大写归一（大小写/空白变体 → 规范大写名）；DRAFT 等文章发布态不适用栏目（反例） |
| 服务校验 | create/update 非法状态 400 且不触发查重/写入；缺省落库 ACTIVE；显式 DISABLED 保持；合法路径不受影响 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-cms -am test -Dtest='CmsCategoryRulesTest,CmsCategoryServiceStatusValidationTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期全过（既有 + 新增 2 例 / 5 例）
mvn -o test          # 预期 1036 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：行为变化仅限「非法字符串落库」这一非法路径；状态白名单口径为
`RecordStatus`（通用记录）/`CmsStatusRules`（文章发布态）/`CmsCategoryRules`
（栏目启用态）/看板模板白名单四套并存，新增实体状态字段时须并入对应口径。

### 3.6db 有序消费内存有界性回归（OrderedKafkaConsumer）

**目标**：`OrderedKafkaConsumer` 死信存储（poisonStore）容量封顶与位点失败计数表
（deliveryAttempts）惰性清理的直接回归。内存有界性审计至此收官（复制总线 §3.6cx 先行）。

**验收标准**：1 个测试类 4 例全过；后端累计 1040 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 死信存储封顶 | MAX_POISON_ENTRIES=500：第 501 条毒消息仅计数+ERROR 日志不入存；poisonCount 不受入存上限影响；快照与存储一致 |
| 补偿/丢弃 | retryPoison 清位点计数使重投可重新处理；discardPoison 仅移除留痕（位点计数保留，毒消息仍按位点跳过） |
| 位点计数清理 | MAX_TRACKED_SITES=10_000：洪灌失败一次的中继位点触发惰性清理，仅保留已达毒阈值的位点（防重复处理） |
| 正常路径 | 处理成功清空位点历史失败计数、不计毒、handledCount 正常推进 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-kafka -am test -Dtest='OrderedKafkaConsumerBoundTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 1040 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：死信存储为进程内存态（重启清零），满后的毒消息只留在 ERROR 日志中，须依赖
日志监控发现；`dispatch` 包级可见供单测直接驱动，请勿从包外调用。

---

### 3.6dc 毒消息死信存储持久化回归（PoisonMessageStore 端口 / DslPoisonMessageStore）

**目标**：`OrderedKafkaConsumer` 的进程内死信存储重构为 `PoisonMessageStore` 端口并落库
`sys_kafka_poison`（R35 §3.6db 注明的演进方向）——容器重启后死信仍可查看/补偿；
存储故障降级（不上抛消费主循环）与容量封顶语义回归。

**验收标准**：3 个测试类 16 例全过；后端累计 1056 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 端口委派 | 消费容器只依赖 `PoisonMessageStore`：入存/快照/计数/移除按端口转发；`remove` 返回被移除毒消息的位点/key 元数据，补偿据此清除位点计数与版本表占位 |
| 存储降级 | save 失败返回 false → 毒判定计数照常 + ERROR 日志，消费循环不中断；findAll 失败返回空快照；size 失败按 0（写入侧由 save 失败兜底）——全部异常不向主循环上抛 |
| 落库映射 | `DslPoisonMessageStore` ↔ `SqlWriters.insert/fetchOne/deleteByColumn/fetchList/count`：九字段映射 `sys_kafka_poison`（poison_id 承载 UUID，非雪花主键）；last_error 截断至 1000 字符防列宽溢出丢死信 |
| 容量封顶 | 满仓（store.size() ≥ 500）后新毒消息仅计数不入存——封顶判断改经端口 size，InMemory/Dsl 实现语义一致 |
| DDL 口径 | `sys_kafka_poison` 无 tenant_id/deleted/version（平台级留痕，补偿即物理删行）；poison_id 唯一索引 + detected_at 索引；升级脚本列集与 ddl.sql 逐列一致、存在性守卫（information_schema + PREPARE/EXECUTE）；SqlTables TableRef 列集与 DDL 逐列一致 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-kafka,scaffold-admin -am test -Dtest='DslPoisonMessageStoreTest,OrderedKafkaConsumerStoreTest,OrderedKafkaConsumerBoundTest,KafkaPoisonTableDdlTest,UpgradeScriptGuardDdlTest,SqlTablesDdlConsistencyDdlTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 16 例全过（DslPoisonMessageStoreTest 7 / OrderedKafkaConsumerStoreTest 5 / DDL 守卫 4）
mvn -o test          # 预期 1056 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：存量库升级须执行 `upgrade_kafka_poison_table.sql`（带存在性守卫可重复执行）；
新库由 `ddl.sql` 直接建表。兼容 4 参构造保持进程内实现（重启清零历史语义）供门禁关闭/
无数据源环境与既有测试；装配侧有 DSLContext 即落库。`KafkaOrderedConsumerConfig` 的
orderedKafkaConsumer Bean 新增 `ObjectProvider<DSLContext>` 参数，手工 new 容器的调用方
不受影响（4 参构造保留）。

---

### 3.6dd 版本去重表 LRU 有界性回归（OrderedKafkaConsumer）

**目标**：`OrderedKafkaConsumer` 版本去重表（processedVersions，key -> 已处理最大版本）
的 LRU 容量封顶与逐出语义回归。内存有界性审计补漏（R35 §3.6db 封顶死信存储与位点计数表
后，本表是最后一个无界结构）。

**验收标准**：1 个测试类 4 例全过；后端累计 1060 例、前端 161 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 容量封顶 | MAX_VERSION_TABLE_ENTRIES=50_000：洪灌 50_025 个 key 后表大小恰为 50_000（LRU 逐出最久未访问），处理计数不受逐出影响 |
| 逐出回落 | 被逐出 key 的旧版本按「首次见到该 key 一律处理」再处理（与重启清零恢复模型一致），不计 stale 丢弃 |
| 留存去重 | 访问序最新（最后插入/访问）的 key 不被逐出，旧版本/重复投递仍被版本表挡下（staleCount 推进） |
| 热点留存 | dispatch 的版本比对 get+put 刷新访问序：热点 key 经二次冷洪灌后仍留存，重复投递被挡下（LRU 生效） |

```bash
cd java-admin-framework
mvn -o -pl scaffold-kafka -am test -Dtest='OrderedKafkaConsumerVersionTableTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 1060 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：逐出是「渐进式重启」——被逐出 key 的旧版本可能被重复处理，依赖业务处理器幂等
（与重启清零场景同一兜底假设，无新增正确性要求）；冷 key 恰是旧版本乱序重投概率最低的
key。容量上限内存占用约数 MB 量级（50_000 条 key->Long）。

---

### 3.6de 死信批量补偿回归（KafkaMonitorService）

**目标**：显式勾选的批量重试/丢弃端点（`/api/kafka/consumer/poison/batch-retry|batch-discard`）
的去重计数、参数校验与降级口径回归。单条补偿语义（§3.6db/§3.6dc）不受影响。

**验收标准**：1 个测试类 6 例全过；后端累计 1066 例、前端 164 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 去重与计数 | ID 列表去重保序（重复勾选只补偿一次）；requested 按去重后计数；不存在的 ID 静默跳过，succeeded 仅计成功 |
| 参数校验 | 空列表/null 400；空白 ID 400 且不触碰消费者；超过 MAX_BATCH_IDS=200 400 且提示上限 |
| 逐条复用 | 批量重试逐条走 retryPoison（清位点计数与版本表占位）、批量丢弃逐条走 discardPoison——消费容器零改动 |
| 降级口径 | 消费容器未启用：requested 照实、succeeded=0（与单条补偿返回 false 一致） |

```bash
cd java-admin-framework
mvn -o -pl scaffold-kafka -am test -Dtest='KafkaMonitorServiceBatchTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 1066 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：特意不做「一键全部补偿/丢弃」——批量丢弃误操作面大，须由用户显式勾选；
批量重试后死信条目即时移除，实际重新处理仍依赖上游（Kafka）重投（与单条重试语义一致）。

---

### 3.6df 死信监控补偿面与消费容器解耦回归（KafkaMonitorService 存储直连）

**目标**：消费容器未启用/停止期间（enabled 门禁关闭或 Bean 缺失），落库死信仍可查看与
补偿——R36「重启不丢」的完整闭环（此前查看/补偿绑死容器 Bean）。

**验收标准**：2 个测试类 12 例全过；后端累计 1072 例、前端 164 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 列表回退 | 容器缺失时 listPoison 走存储 findAll（历史死信可见、按判定时间倒序、key 过滤生效）；双重缺失返回空页 |
| 状态回退 | 容器缺失时 enabled=false、运行态计数归零，poisonPending 照实上报落库历史存量 |
| 补偿直连 | 容器缺失时单条 retry/discard 经存储移除（内存计数本就为空，移除留痕即补偿）；已移除条目再补偿返回 false；批量经存储逐条移除 |
| 容器优先 | 容器在场走容器快照与补偿（连带清内存计数），不旁路存储、不重复读 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-kafka -am test -Dtest='KafkaMonitorServiceStoreFallbackTest,KafkaMonitorServiceBatchTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 12, Failures: 0, Errors: 0
mvn -o test          # 预期 1072 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：PoisonMessageStore 独立 Bean（不受门禁控制）与消费容器共享同一实例；纯内存
存储（无数据源环境）重启清零，跨启停补偿能力仅落库存储具备。

---

### 3.6dg OAuth2 授权码消费留痕内存有界性回归（OAuth2AuthorizationCodeService）

**目标**：授权码一次性留痕（usedJtis）与兑换串行化（consumeLocks）两个无界结构的
有界化回归——安全域内存有界性审计补漏（防重放/验证码/令牌版本缓存此前已治理）。

**验收标准**：1 个测试类 4 例全过；既有 3 例无回归；后端累计 1076 例、前端 164 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 留痕记账 | 消费留痕按 jti → 授权码过期时间记账（原 Set 无限期驻留）；trackedJtiCount 可观测 |
| 惰性清理 | 有效期内留痕绝不淘汰（purgeExpiredJtis(now) 移除 0 条）；过期留痕可清理归零——过期码解码即被拒绝，淘汰不影响一次性语义 |
| 容量兜底 | 超过 MAX_TRACKED_JTIS（测试注入 2）触发惰性清理但有效留痕一个不挤出；一次性语义不受容量压力影响 |
| 条带锁 | per-jti 锁 Map 改固定 64 条带：单条重放仍被挡下、8 线程并发兑换仅 1 次成功（既有 4 线程用例无回归） |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='OAuth2AuthorizationCodeServiceBoundedTest,OAuth2AuthorizationCodeServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 7, Failures: 0, Errors: 0
mvn -o test          # 预期 1076 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：留痕仍为进程内存态（重启即失效，符合授权码极短生命周期语义）；多实例跨实例
防双花需替换共享缓存（非本轮范围）。条目至多存活 60s TTL，稳态占用为消费速率 × TTL。

---

### 3.6dh 内存限流器桶表内存有界性回归（InMemoryRateLimiter）

**目标**：限流桶表（buckets，key → 固定窗口桶）的有界化回归——安全域内存有界性审计
收尾（网关侧 GatewayRateLimiter 已有界，本类是其 security 对应实现；历史 IP 桶流失后
永久滞留的无界增长被根除）。

**验收标准**：1 个测试类 4 例全过；既有 5 例无回归；后端累计 1080 例、前端 164 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 惰性清理 | 窗口已完全流逝的桶可清理（windowStart + windowMillis ≤ now）；有效期内桶绝不淘汰——移除等价 rollover，不影响限流正确性 |
| 触发口径 | 达到 MAX_BUCKETS（>=）即在下一次入库前清理，避免恰满越界；满仓洪灌后新请求触发清理仅剩活跃桶 |
| 多窗口记账 | 窗口长度入桶（同一实例承载多种窗口规则，逐桶判定过期）；rollover 与多窗口规则互不挤占语义不变 |
| 观测 | size() / purgeExpired(now) 供监控与测试直调 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='InMemoryRateLimiterBoundedTest,RateLimiterTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 9, Failures: 0, Errors: 0
mvn -o test          # 预期 1080 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：若单窗口内活跃 key 超过上限（超大攻击面），桶数暂超上限但随窗口流逝被回收，
限流语义不受影响；Redis 限流器（分布式口径）不受影响。

---

### 3.6di 版本表 LRU 逐出可观测回归（versionEvictedCount）

**目标**：R37 §3.6dd 版本表 LRU 逐出此前静默发生，运维无法感知去重能力退化——补上
累计逐出计数并透出监控面（status 视图 + 前端指标卡）。

**验收标准**：1 个测试类 4 例全过（满仓用例补逐出计数断言）；后端累计 1080 例、
前端 164 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 逐出计数 | LRU removeEldestEntry 每次逐出累计 +1：洪灌 50_025 key 后 versionTableEvictedCount 恰为 25（口径精确） |
| 监控透出 | KafkaConsumerStatusView 新增 versionEvictedCount 字段；容器未启用降级态为 0；前端指标卡展示 |
| 语义不变 | 逐出回落「首次见到一律处理」、留存 key 去重、热点留存三个既有用例不受影响 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-kafka -am test -Dtest='OrderedKafkaConsumerVersionTableTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 1080 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：逐出计数为进程内存态累计（重启归零）；判断扩容看「逐出增速」而非绝对值——
偶发逐出无害，持续高增速才说明热点与冷 key 开始互相挤出。

---

### 3.6dj 告警规则评估状态机一致性回归（AlertRuleService）

**目标**：告警规则引擎的进程内触发状态（`BreachState`：firing / consecutive /
firstBreachAt）此前只在删除规则时清理——禁用规则的状态条目永久残留，且更新
阈值/指标等评估语义字段后沿用旧口径累计的连续计数与首超时间，可能误触发或漏报。
补齐「禁用即失忆 + 配置变更重置」并透出状态条数可观测。

**验收标准**：1 个测试类 6 例全过；后端累计 1086 例、前端 164 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 删除清理 | delete 后 trackedStateCount 归零（既有行为回归） |
| 禁用即失忆 | setEnabled(false) 即时清理状态条目；重新启用后按全新窗口计数，单次超阈不触发 |
| 配置变更重置 | 更新 metricKey/comparator/threshold/forDurationSec/consecutiveCount 任一项重置状态；仅改备注保留连续计数（第二次超阈照常触发） |
| 边沿触发语义 | 持续超阈只触发一次，恢复后再次超阈可重新触发 |
| 评估范围 | findEnabled 为空时不评估、不记账 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-monitor -am test -Dtest='AlertRuleServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 1086 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：BreachState 仍为进程内存态（重启丢失，仅用于边沿触发去重，不影响规则持久化）；
`trackedStateCount()` 是可观测口径，正常应 ≤ 已启用规则数。

---

### 3.6dk 告警规则试运行回归（AlertRuleService previewEvaluate）

**目标**：告警规则保存后无法在不产生真实副作用（入收件箱 / 出站 Webhook）的前提下
验证配置是否按预期工作。补单条规则 dry-run 预览：即时采样判定，不改触发状态、
不入箱、不发通知；前端规则行内「试运行」按钮展示结果。

**验收标准**：1 个测试类新增 7 例全过（累计 13 例）；后端累计 1093 例、前端 165 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 无副作用 | preview 后 trackedStateCount 不变、ingestSynthetic/dispatch 零调用 |
| 状态反映 | currentConsecutive/currentlyFiring 读取真实评估状态；firing 中 wouldFireNow=false 并附说明 |
| 触发预测 | wouldFireNow = breached && (连续+1) >= 门槛 && 持续时长达成 && 非 firing；无状态且配置持续时长时从本次起算不达成 |
| 容错 | 指标不可用（null）→ breached=false + note；配置非法 → 跳过采样 + note；规则不存在 → 400 |
| API 同形 | 前端 alertRule.test.js 锁定 GET /{id}/preview 端点形状 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-monitor -am test -Dtest='AlertRuleServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 13, Failures: 0, Errors: 0
mvn -o test          # 预期 1093 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：wouldFireNow 是预测值（以本次采样 +1 次超阈推演），真实触发以周期评估为准；
dry-run 不消耗评估周期、不影响后续真实评估的连续计数。

---

### 3.6dl 告警出站 Webhook SSRF 防护回归（AlertWebhookTargetRules）

**目标**：规则 `channelConfig` 出站 POST 无目标校验，可被用作 SSRF 跳板探测内网
（回环/云元数据/私网段）。补纯函数校验类 + 保存/出站双道门禁 + 放行逃生口
（`monitoring.alert.webhook.allow-private-network`，默认 false）。

**验收标准**：2 个测试类新增 15 例 + `AlertRuleServiceTest` 补 2 例全过；后端累计
1110 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| scheme 白名单 | file:/ftp: 拒绝；http/https 通过 |
| 内网拦截 | 回环/localhost/私网三段/链路本地（169.254）/0.0.0.0/IPv6 ::1 与 fc00::、fd12::/组播拒绝；公网文档段 203.0.113.10 通过 |
| fail-closed | 主机不可解析 / 解析为空 → 拒绝；出站前拦截且不发 HTTP 请求（RestTemplate 桩零调用） |
| 双道门禁 | 保存时（create 回环目标 400 不落库）+ 出站时（dispatch 拦截） |
| 逃生口 | allowPrivateNetwork=true 跳过内网判定与解析，内网目标可出站 |
| Locale 硬化 | toLowerCase 锁定 Locale.ROOT（门禁 locale 检测器覆盖） |

```bash
cd java-admin-framework
mvn -o -pl scaffold-monitor -am test -Dtest='AlertWebhookTargetRulesTest,AlertDispatchServiceTest,AlertRuleServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 30, Failures: 0, Errors: 0
mvn -o test          # 预期 1110 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：字面 IP 目标不做 DNS；主机名目标按出站时实时解析结果判定（防 DNS rebinding
依赖实时语义）；内网接收端部署需显式开启逃生口并自担网络边界责任。

---

### 3.6dm 出站 Webhook SSRF 防护共享化回归（OutboundTargetRules 覆盖通知渠道）

**目标**：R45 的校验规则落在 monitor，通知 Webhook 渠道（`RestTemplateWebhookClient`，
含机器人渠道复用出站口）对消息携带/配置的 URL 仍无目标校验——暴露面更广（业务消息可
自带 `webhookUrl`）。规则下沉 `scaffold-common`（`common.net.OutboundTargetRules`）
供两域共用，并接入通知出站链路。

**验收标准**：common 规则测试 9 例迁移全过 + `RestTemplateWebhookClientTest` 新增
6 例全过；后端累计 1125 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 规则下沉 | monitor 旧类删除，AlertDispatchService/AlertRuleService 改引 common；口径与 R45 完全一致（迁移测试 9 例不变） |
| 通知出站拦截 | 回环/元数据地址 post 抛 IllegalStateException 且 RestTemplate 零调用；.invalid 域名离线 fail-closed |
| 逃生口 | app.notifications.webhook.allow-private-network=true 时内网目标可出站（RestTemplate 桩验证调用发生） |
| 通过路径 | 公网文档段 203.0.113.10 字面 IP 出站成功；拒绝信息携带原因 |
| 配置登记 | application.yml allow-private-network 注释与取值 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common,scaffold-monitor,scaffold-system -am test -Dtest='OutboundTargetRulesTest,AlertDispatchServiceTest,AlertRuleServiceTest,RestTemplateWebhookClientTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 36, Failures: 0, Errors: 0
mvn -o test          # 预期 1125 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：机器人渠道（企业微信/钉钉）经同一 `WebhookClient` 端口出站，自动获得同口径
防护；内网接收端部署需显式开启所在域的 `allow-private-network`。

---

### 3.6dn 站内消息回复引用与成员有效性一致性回归（ImRules / ImMessageService）

**目标**：IM 消息域审计发现①发送回复不校验 `replyToId`（可伪造跨会话/悬空/已撤回
引用）；②成员判定不过滤 `status=ACTIVE`，与接收方查询/未读计数/会话列表口径漂移。
补纯函数校验并统一成员有效性口径。

**验收标准**：`ImRulesTest` 补 5 例 + 新增 `ImMessageServiceTest` 7 例全过；后端累计
1137 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 回复目标校验 | 存在 + 同会话 + 未撤回三者齐备；缺失/跨会话/已撤回均 400，错误信息可定位 |
| 成员有效性 | fetchMember 仅 ACTIVE：LEFT/非 ACTIVE 不得收发/阅读/标记已读（与 receivers/unreadCount/会话列表同口径） |
| 无回复路径 | replyToId 为空跳过回复查询（verify 零调用），正常发送仍发布 ImMessageSentEvent |
| 撤回幂等 | 已撤回消息二次撤回 400 |
| 规则纯函数 | validateReplyTarget / isActiveMember 离线单测 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-im -am test -Dtest='ImRulesTest,ImMessageServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 22, Failures: 0, Errors: 0
mvn -o test          # 预期 1137 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：新增校验仅收紧非法输入，合法请求行为不变、无 API 变更；撤回消息的实时推送
回收（接收端即时置灰）需新增撤回事件并动 realtime/前端两侧，留作后续功能轮。

---

### 3.6do 站内消息撤回实时回收回归（ImMessageRecalledEvent / IM_RECALL）

**目标**：撤回消息此前只清空落库正文，接收端界面直到下一次 REST 拉取才可见撤回态
（R47 遗留）。补撤回事件契约 → realtime 推送（IM_RECALL）→ 前端订阅即时置灰的
完整链路，撤回语义即时生效。

**验收标准**：`ImMessageServiceTest` 补 2 例 + `ImMessageRecallPushListenerTest` 新增
3 例全过；后端累计 1142 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 事件契约 | ImMessageRecalledEvent 与 ImMessageSentEvent 同构轻量摘要；memberIds = 全体 ACTIVE 成员（含发送者本人，多端幂等置灰） |
| realtime 推送 | IM_RECALL + payload（conversationId/messageId/senderId）精确推送；网关缺失静默跳过；全员离线 delivered=0 不抛 |
| 失败隔离 | 推送失败被事件总线错误隔离，不影响撤回落库 |
| 前端回收 | IM 视图订阅 onRealtime：当前会话对应消息本地置灰（复用撤回态渲染）+ 会话预览同步；卸载取消订阅；REST 主路径不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-im,scaffold-realtime -am test -Dtest='ImMessageServiceTest,ImMessageRecallPushListenerTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 12, Failures: 0, Errors: 0
mvn -o test          # 预期 1142 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：在线才即时可见，离线成员登录后经既有 REST 拉取看到撤回态（拉取口径本就以
落库为准）；`IM_RECALL` 为新增实时消息类型，旧前端忽略未知类型不影响其他通道。

---

### 3.6dp 任务执行统计回写原子化与 ONE_TIME 失败终态回归（JobExecutor）

**目标**：workflow/job 模块审计发现 `JobExecutor.recordResult` 以「启动快照 + 读改写绝对值」
`UPDATE ... WHERE id = ?` 回写统计——并发触发时计数互相覆盖丢失、`last_status/last_error`
彼此覆盖（成功清空失败痕迹），`sys_job.version` 存在但未用；且 `completed = type == ONE_TIME`
不看执行结果，一次性任务瞬时失败也被永久标记为 COMPLETED。改为原子回写并修正终态语义。

**验收标准**：新增 `JobExecutorTest` 5 例全过；后端累计 1147 例、前端 165 例、门禁 --strict
全绿。

| 契约 | 覆盖点 |
|---|---|
| 原子统计回写 | `SET total_runs = (total_runs + 1), version = (version + 1) ... WHERE id = ? AND version = ?`：计数数据库端相对自增、不写快照绝对值；last_status/last_error/next_fire_time/status 由版本 CAS 串行化 |
| CAS 冲突重试 | 首次冲突（0 行）→ 重读最新行 → 以最新版本号重试成功；上限 5 次，耗尽 WARN 不抛（不掩盖业务执行结果） |
| ONE_TIME 终态 | 仅「ONE_TIME 且成功」置 COMPLETED 并清空 next_fire_time；失败保持 RUNNING 允许重新触发 |
| 并发源头收敛 | SystemJob 加 @DisallowConcurrentExecution：同 JobKey 触发串行化，减少 CAS 冲突 |
| 口径不变 | 成功清空 last_error、失败写错误信息；租户谓词沿用 SqlWriters.withTenant；sys_job_log 独立写入不受 CAS 影响 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-job -am test -Dtest=JobExecutorTest -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 5, Failures: 0, Errors: 0
mvn -o test          # 预期 1147 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：ONE_TIME 失败的任务停留在 RUNNING，需人工重新触发（此前错误地自动终态化）；
CAS 重试耗尽仅 WARN，当次统计可能缺失但任务日志完整；Quartz RAMJobStore 重启不恢复
触发器为既有已知限制，与本次改动无关。

---

### 3.6dq 工作流实例终态判定回归（InstanceTerminalRules / WorkflowService）

**目标**：workflow 模块审计发现实例终态误判——`refreshInstanceStatus` 以「存在 REJECT
审批记录」判定 FINISHED 实例为 REJECTED；驳回重审（REJECT 后流程回环同实例继续审批）
最终通过的实例因历史 REJECT 记录残留被永久误标。改为由「最近一次审批动作」判定终态。

**验收标准**：`InstanceTerminalRulesTest` 4 例 + `WorkflowServiceTerminalStatusTest` 3 例
全过；后端累计 1154 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 终态规则（纯函数） | 最近动作为 REJECT → REJECTED；APPROVE / 无记录 → APPROVED；TRANSFER 等过程动作与空串不触发 REJECTED |
| 服务层回写 | 经 fetchTop（主键降序 1 条、action IN ('APPROVE','REJECT')）取最近动作；实例扩展表 UPDATE 绑定值与最近动作一致 |
| 驳回重审场景 | 历史 REJECT + 最终 APPROVE → 回写 APPROVED（核心回归）；以 REJECT 结束 → REJECTED |
| 历史兼容 | 无审批记录回退 APPROVED，与旧口径一致 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest='InstanceTerminalRulesTest,WorkflowServiceTerminalStatusTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 7, Failures: 0, Errors: 0
mvn -o test          # 预期 1154 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：判定依据是 `wf_approval_record` 主键降序的最新一条审批动作（记录不可变、顺序
写入）；已误标 REJECTED 的存量实例不会自动纠正，如需修正按最近审批动作人工回刷。

---

### 3.6dr 定时任务调度重启恢复回归（JobScheduleRecovery）

**目标**：workflow/job 模块审计发现调度器用 RAMJobStore，重启后触发器全部丢失；启动时
只注册 4 个内置周期任务，`sys_job` 中用户自建任务（RUNNING/WAITING）静默停摆——状态
不变、无异常迹象、永远不再触发。新增启动时恢复注册，与 `JobService.start` /
`JobDagService.triggerReady` 同口径。

**验收标准**：新增 `JobScheduleRecoveryTest` 9 例全过；后端累计 1163 例、前端 165 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| CRON / SIMPLE 恢复 | 重新注册并回写 scheduler_ref + next_fire_time；注册入口幂等（先删旧引用） |
| ONE_TIME 未到期 | 按 one_time_at 原时间重新注册一次性触发 |
| ONE_TIME 过期 | last_status≠FAILED → 启动后立即补跑（at-least-once）；FAILED → 跳过不自动重试（与 R49 终态语义一致） |
| WAITING 补偿 | 依赖未满足维持 WAITING；停机期间依赖就绪（上游成功事件丢失）→ 恢复注册并翻回 RUNNING |
| 隔离与降级 | 处理器缺失/间隔不完整/类型非法跳过 WARN；单任务异常隔离不阻断整体；调度器不可用整体跳过 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-job -am test -Dtest=JobScheduleRecoveryTest -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 9, Failures: 0, Errors: 0
mvn -o test          # 预期 1163 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：错过停机窗口的执行次数不可恢复（周期任务按 cron/间隔自然补位，一次性任务至多
补跑一次）；多实例部署时各实例各自注册（RAMJobStore 单机架构既有边界）。

---

### 3.6ds 流程发起双重幂等守卫回归（WorkflowService.start）

**目标**：workflow 模块审计发现流程发起无幂等——双击重复提交或前端重试会为同一业务单据
启动两个并行审批实例。补双重守卫：业务层「同 (business_type, business_id) 仅一个 RUNNING
实例」（409）+ 传输层 `@Idempotent` 同键重放（requireKey=false 保持无键原语义）。

**验收标准**：新增 `WorkflowServiceStartGuardTest` 4 例全过；后端累计 1167 例、前端 165 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 业务层守卫 | 同业务单据存在 RUNNING 实例 → 409 CONFLICT 且不调引擎；终态（APPROVED/REJECTED）不拦截，重审语义不变 |
| 传输层幂等 | start 标注 @Idempotent（requireKey=false）：同键重放、无键放行（内部复用零回归） |
| 前端配合 | startProcess 每次发起生成 Idempotency-Key（crypto.randomUUID + 降级回退）；409 弹窗提示 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest=WorkflowServiceStartGuardTest -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 1167 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：无幂等键的并发双击存在极窄竞态窗口（同时通过 count 检查）；MySQL 原生不支持
「仅 RUNNING 行」的部分唯一索引，未引入数据库约束；存量重复 RUNNING 数据不自动清理。

---

### 3.6dt 审批受让人 USER 分支过滤已删除用户回归（AssigneeResolver）

**目标**：workflow 模块审计发现受让人解析口径漂移——ROLE/ORG/INITIATOR_MANAGER 分支
已用 `activeUserIds()`（deleted=0）过滤，但 USER 分支直接解析逗号分隔 ID 入库，已注销
账号仍被指派为审批人，产生无人办理的死任务。USER 分支补齐同一过滤口径。

**验收标准**：`AssigneeResolverTest` 25 例（含新增 2 例）全过；后端累计 1169 例、
前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 口径统一 | USER 分支按 `id IN (...) AND deleted = 0` 查 sys_user 过滤，与 ROLE/ORG/INITIATOR_MANAGER 一致 |
| 顺序确定 | 过滤后按表达式顺序输出（如 "103,102,101" 且 102 已删 → [103, 101]） |
| 全部失效 | 返回空列表交由发起入口「受让人为空」拦截兜底，不指派已注销账号 |
| 兼容性 | 合法配置（未删用户）行为不变；发布期 USER 仅做格式校验不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest=AssigneeResolverTest -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 25, Failures: 0, Errors: 0
mvn -o test          # 预期 1169 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：会签（ALL）节点部分受让人被过滤后参与会签人数随之减少；用户被删除是运行时
状态，发布期校验无法保证，运行时过滤是唯一可靠防线。

---

### 3.6du 任务扩展表生命周期同步回归（WorkflowService.syncTaskExt / claim）

**目标**：workflow 模块审计发现 `wf_task_ext` 与引擎任务生命周期脱节：①流转产生的新节点
任务无扩展行（due_at/委派/original_assignee 追踪缺失、认领无法回写）；②会签驳回提前终止
时被引擎回收的兄弟任务残留 PENDING，监控待办统计虚高；③认领不回写
original_assignee_user_id，已办列表追踪不到。办结后统一同步 + 认领补写。

**验收标准**：新增 `WorkflowServiceTaskExtSyncTest` 6 例全过；既有终态/发起守卫用例无
回归；后端累计 1175 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 新节点补行 | 办结后按引擎活跃集补建缺失扩展行（PENDING，含 assignee/due_at 快照）；已有行不重复建 |
| 兄弟回收 | 引擎回收的遗留 PENDING 行置 CANCELLED（completed_at 记回收时刻）；本次办结任务与活跃兄弟不误伤 |
| 认领留痕 | claim 回写 assignee_user_id 与 original_assignee_user_id（已办列表按 original 查询可追踪） |
| 幂等与隔离 | 以引擎活跃集为唯一事实、重复执行幂等；审批记录写入口径不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest='WorkflowServiceTaskExtSyncTest,WorkflowServiceTerminalStatusTest,WorkflowServiceStartGuardTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 13, Failures: 0, Errors: 0
mvn -o test          # 预期 1175 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：CANCELLED 为扩展表新增状态值（引擎回收、未办理），不出现在任何列表视图；
存量悬挂 PENDING 行在对应实例下次办结动作时随同步清理，不做一次性回刷。

---

### 3.6dv 定时任务域租户口径修复回归（JobService / JobScheduleRecovery / JobExecutor）

**目标**：job 模块审计发现三处与 `TenantEnforcement` 交互的租户口径问题：
①`JobService.buildCondition` 硬编码 `tenant_id=0`，强隔离下与 `withTenant` 自动条件叠加
导致任务列表恒为空；②`JobScheduleRecovery` 启动恢复无作用域，enforce 下其他租户任务漏
恢复（调度静默丢失）；③`JobExecutor` 无作用域，加载与执行链落到错误租户口径。分别以
「口径下沉 withTenant」「平台级 bypass 恢复」「bypass 加载 + 任务租户执行」修复。

**验收标准**：新增 3 例全过（分页条件不含硬编码 tenant_id、handler 执行期间租户上下文 =
任务租户、恢复取数在 bypass 作用域）；既有 JobExecutorTest / JobScheduleRecoveryTest 无
回归；后端累计 1178 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 查询口径 | buildCondition 不再硬编码 tenant_id=0，租户隔离由 SqlWriters.page/count 的 withTenant 统一施加 |
| 恢复作用域 | 恢复整体在平台 bypass 作用域（TenantScope(0, true, true)）内跨租户取数，结束后上下文还原 |
| 执行作用域 | 外层 bypass 加载 job 并复核 status；内层按 job.getTenantId() 建作用域执行 handler/recordResult/onJobSuccess |
| 上下文卫生 | handler 执行期间 TenantContext = 任务租户，结束后还原为空，线程池复用无泄漏 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-job -am test -Dtest='JobServicePageConditionTest,JobExecutorTest,JobScheduleRecoveryTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 17, Failures: 0, Errors: 0
mvn -o test          # 预期 1178 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：恢复/执行的平台 bypass 是跨租户运维链路的有意设计，业务写路径仍带任务自身租户
作用域；分页回归用例中 `notDeleted` 静态桩为恒真条件，故仅断言不含硬编码 tenant_id，
deleted 过滤由真实实现保证。

---

### 3.6dw 报表聚合租户口径修复回归（ReportService）

**目标**：workbench 模块审计发现报表聚合与 §3.6dv 的 JobService 同类问题——
`statCondition` / `baseCondition` 硬编码 `tenant_id = 0`：①强隔离下经 `SqlWriters.count`
聚合与内部 withTenant 自动条件叠加为矛盾条件，报表整体恒为空；②裸 `dsl.select` 聚合
（活跃数/耗时分布/P95/Top 接口等直连查询）唯一的租户过滤即该硬编码，租户用户被错误收敛
到平台租户 0 的日志。改为 `SqlWriters.withTenant` 按当前租户作用域统一施加。

**验收标准**：新增 `ReportServiceTenantScopeTest` 3 例全过（强隔离下绑定当前租户、时间窗
过滤保留、隔离关闭不追加条件）；workbench 模块 24 例无回归；后端累计 1181 例、前端
165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 聚合口径 | 两处条件构建器统一经 withTenant 施加租户过滤，不再硬编码 tenant_id=0 |
| 覆盖面 | 主报表（汇总/趋势/分布/明细）与下钻同源复用，全链路一次修复 |
| 隔离开关语义 | enforce 开启绑定当前租户 ID；关闭时不追加条件，单租户部署聚合结果不变 |
| 口径同源 | 与日志写入侧 fillAutoColumns 的租户归属完全对称（读所见即写所归） |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workbench -am test -Dtest='ReportServiceTenantScopeTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 1181 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`SqlWriters.count` 场景租户谓词在 cond 与 withTenant 重复出现（语义幂等无影响）；
隔离关闭时裸 DSL 聚合不再显式过滤 tenant_id=0，多租户混存部署需开启 enforce 才有隔离。

---

### 3.6dx 通知/短信记录摘要租户口径与关键字转义回归（NotificationRecordService / SmsRecordService）

**目标**：system 模块审计发现两处裸 DSL 聚合缺租户口径——`summary()` 直接
`dsl.selectCount` / `max(sent_at)`，条件未套 `SqlWriters.withTenant`：强隔离开启时统计
摘要跨租户汇总，与分页列表（自动隔离）口径漂移。另 `buildCondition` 关键字 LIKE 未转义
通配符，与 `ReportService.keywordCondition` 口径不一致。条件构造统一套 withTenant +
关键字转义对齐。

**验收标准**：新增 2 个测试类共 6 例全过（强隔离绑定当前租户、隔离关闭不追加条件、
关键字 `%` / `_` 转义且 LIKE 带 ESCAPE）；scaffold-system 270 例无回归；后端累计
1187 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 聚合口径 | buildCondition 末尾统一套 withTenant，summary 裸聚合自带租户过滤，不再跨租户汇总 |
| 双路径一致 | page（SqlWriters.page 自动隔离）与 summary（条件自带过滤）口径同源 |
| 关键字转义 | `%` / `_` → `\%` / `\_`，LIKE 带 `ESCAPE '\'`，与 ReportService 口径一致 |
| 隔离开关语义 | enforce 开启绑定当前租户；关闭不追加条件，单租户部署行为不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='NotificationRecordConditionTest,SmsRecordConditionTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 1187 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：page 路径租户谓词会重复出现（条件自带 + withTenant 自动追加，语义幂等）；
转义后含字面 `%` / `_` 的关键字按字面匹配，属行为修正而非回归。

---

### 3.6dy Keyset 分页入口租户隔离与登录日志/在线统计口径回归（KeysetPager / LoginLogService / MonitorService）

**目标**：租户口径审计第三轮发现框架级缺口——`KeysetPager` 直连 DSL 不做租户装饰，
6 个调用方（用户/消息×2/登录日志/文件/审计日志 keyset 分页）条件无租户过滤，强隔离下
跨租户泄露；`LoginLogService` 三条读路径与 `MonitorService.onlineSummary`（与
onlineSessions 列表口径漂移）同类残留。KeysetPager 单点接入 withTenant（一次修复全部
调用方），LoginLogService 条件构造统一套 withTenant + LIKE 转义，MonitorService 抽取
`onlineActiveCond` 对齐列表口径。

**验收标准**：新增 3 个测试类共 9 例全过（enforce 绑定当前租户、隔离关闭零回归、旁路
放行、无 tenant_id 列表原样返回、通配符转义）；后端累计 1196 例、前端 165 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 框架单点 | KeysetPager.query 统一经 tenantScoped 装饰，与 SqlWriters.scopedSelect 同口径；后续新增调用方自动获得隔离 |
| 零回归 | enforce 关闭 / 跨租户旁路 / 表无 tenant_id 列时条件原样返回，单租户部署行为不变 |
| 三路同源 | LoginLogService page（KeysetPager）/ summary（裸聚合）/ listForExport（裸 selectFrom）条件自带租户过滤 |
| 口径对齐 | MonitorService.onlineSummary 与 onlineSessions 列表（fetchTop 自动隔离）一致；LIKE 通配符转义与 ReportService 一致 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common,scaffold-system,scaffold-monitor -am test -Dtest='KeysetPagerTenantScopeTest,LoginLogConditionTest,MonitorOnlineCondTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 9, Failures: 0, Errors: 0
mvn -o test          # 预期 1196 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：经 SqlWriters.count/page 的路径租户谓词重复（语义幂等）；MetricSampler 告警
采样按设计保持平台级全局口径，不在隔离范围；KeysetPager 为框架入口，装饰对所有
keyset 调用方生效。

---

### 3.6dz LIKE 模式全仓统一通配符转义回归（SqlWriters.likePattern）

**目标**：R57/R58 确立「关键字 LIKE 转义 + ESCAPE」口径后，全仓仍有 12 个文件约 16 处
以 `"%" + 输入 + "%"` 原样拼接——用户输入中的 `%` / `_` 充当通配符改变匹配语义。新增
共享纯函数 `SqlWriters.likePattern`（trim + 转义）与 `Field.likeIgnoreCase` ESCAPE 重载，
收敛全部调用点（看板/审计/工作流/监控/任务/通知模板/公告/用户/表单/开放平台/在线/文件
/CMS），`CmsArticleRules.likePattern` 就地补转义。

**验收标准**：新增 `SqlWritersLikePatternTest` 4 例全过（转义 + trim + null、ESCAPE
渲染与绑定值、端到端组合口径）；`CmsArticleRulesTest` 转义期望同步；后端累计 1200 例、
前端 165 例、门禁 --strict 全绿；主代码 grep 无残留未转义 `"%" + 输入 + "%"` 拼接。

| 契约 | 覆盖点 |
|---|---|
| 共享入口 | SqlWriters.likePattern 为全仓统一 LIKE 模式构造（trim + %/_ → \%/\_，null 原样返回） |
| ESCAPE 渲染 | like(value, '\\') / likeIgnoreCase(value, '\\') 渲染 ESCAPE 子句，绑定值含转义模式 |
| 全仓收敛 | 12 文件约 16 处调用点全部替换；CmsArticleRules.likePattern 就地补转义并同步测试期望 |
| 行为语义 | 含字面 % / _ 的输入按字面匹配（此前充当通配符），属行为修正而非回归 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='SqlWritersLikePatternTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 1200 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：转义字符为反斜杠（MySQL LIKE 默认转义符），显式 ESCAPE 子句保证方言明确；
后续新增筛选条件一律走 SqlWriters.likePattern，不再手拼模式。

---

### 3.6ea 去重计数下推 SQL 回归（MonitorService / LoginLogService）

**目标**：审计发现两处 `selectDistinct(...).fetch().size()` 形态的内存无界聚合——
`MonitorService.onlineSummary`（活跃会话/在线用户数）与 `LoginLogService.summary`
（去重登录用户数）把全量去重结果拉进堆内再取 size，大表场景内存无界。改为
`DSL.countDistinct(field)` 单行 SQL 聚合，计数下推数据库。

**验收标准**：新增 `CountDistinctRenderTest`（渲染 `count(distinct col)`、无绑定参数）
全过；主代码 grep 无 `.fetch().size()` 残留；后端累计 1201 例、前端 165 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| SQL 侧计数 | COUNT(DISTINCT ...) 单行聚合，返回值经 null 防护置 0，语义与内存计数一致（不计 NULL） |
| 内存有界 | 不再全量拉取去重结果（与 fetchTop 下推 LIMIT 的整改方向一致） |
| 口径不变 | 租户口径（R58 条件自带 withTenant）、响应字段与语义完全一致 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='CountDistinctRenderTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 1, Failures: 0, Errors: 0
mvn -o test          # 预期 1201 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：后续新增去重计数一律走 `DSL.countDistinct`，禁止 `selectDistinct().fetch().size()`
形态；代码注释已锁定该口径。

---

### 3.6eb 会话列表 N+1 批量预载回归（ImConversationService.listMyConversations）

**目标**：IM 最热读路径逐会话 4 次子查询（会话、成员、未读、最近消息），N 个会话约
4N+1 条 SQL 且无分页。改为批量预载固定 5 条 SQL：会话/成员按 `IN` 批量、最近消息
「分组 max(id) + 按 id 批量取」两查、未读单查询按会话分组（他人发送、未撤回、
id 大于各自已读游标，与 computeUnread 逐条口径一致）。

**验收标准**：新增 `ImConversationListBatchTest` 2 例全过（双会话装配断言排序/未读/
成员/预览 + 查询数恒定验证；空成员返回空列表）；IM 既有用例无回归；后端累计
1203 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 查询数恒定 | 固定 5 条 SQL 与会话数无关（4 次 fetchList 批量 + 2 次 raw 聚合中 recent/unread 合并计入） |
| 口径一致 | 未读分组计数与 computeUnread 逐条一致；成员仅过滤逻辑删除；最近消息为各会话未删除 max(id) |
| 装配共享 | 列表消费预载数据、详情路径保持单查，装配逻辑单入口无漂移 |
| 排序不变 | 最近消息时间倒序（ImRules.compareLastMessageAt） |

```bash
cd java-admin-framework
mvn -o -pl scaffold-im -am test -Dtest='ImConversationListBatchTest,ImMessageServiceTest,ImRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 26, Failures: 0, Errors: 0
mvn -o test          # 预期 1203 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：未读分组查询按会话构造 OR 谓词，会话数极大时 OR 子句变长，必要时演进为
游标快照表；mockStatic(SqlWriters) 下 notDeleted 须桩为恒真条件（未打桩返回 null）。

---

### 3.6ec 站内信收件箱偏移分页租户口径回归（MessageService.pageMine）

**目标**：`pageMine` 的计数与明细口径分裂——计数经 `SqlWriters.count` 自动装饰租户，
分页明细为裸投影查询（`dsl.select` 直查 `sys_message_receipt`）无装饰，强隔离开启时
明细逃逸租户作用域且可能与 total 不一致。修复：抽出 `mineCondition(userId, onlyUnread)`
（user_id 边界 + 可选未读 + `SqlWriters.withTenant` 装饰）作为收件箱条件单一产出点，
明细直接使用；计数改走 `SqlWriters.countGlobal` 承接已装饰条件（不再自动装饰，避免
`tenant_id` 谓词重复追加），计数与明细严格共用同一条件。

**验收标准**：新增 `MessageMineConditionTest` 3 例全过（enforce=true 条件含 `tenant_id`
且绑定当前租户、user_id 边界保留；enforce=false 不追加；onlyUnread 未读过滤共存）；
站内信既有用例无回归；后端累计 1206 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 明细租户装饰 | 裸投影查询条件经 withTenant 注入 `tenant_id = current`（enforce=true 且表需隔离） |
| 口径一致 | 计数（countGlobal）与明细（select where）共用 mineCondition，单一产出点无漂移 |
| 无谓词重复 | countGlobal 为显式全局口径，不与已装饰条件叠加第二次 tenant_id |
| 开关语义 | enforce=false 单租户部署不追加租户条件，行为与既有完全一致 |
| 游标路径不重复处理 | pageMineKeyset 经 KeysetPager 内部装饰（R58），不使用 mineCondition |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='MessageMineConditionTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 3, Failures: 0, Errors: 0
mvn -o test          # 预期 1206 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：回执行在发送事务内以投递时租户落库（insert 自动填充 tenant_id），消息与回执
租户恒一致；若未来引入「平台广播跨租户投递」，需重新评估 mineCondition 与 buildMineViews
消息批量装载（fetchList 自动装饰）的租户匹配关系。同类裸查询审计先例：R57 通知/短信
摘要、R58 KeysetPager、R60 聚合下推。

---

### 3.6ed 通知偏好/地址反查裸 USER 读取租户口径回归（NotificationPreferenceService / NotificationSupport）

**目标**：两处裸投影查询逃逸租户作用域——`fetchChannelMaster`（渠道总开关）与
`NotificationSupport.fetchUserIdsByAddress`（地址 → userId 反查，偏好过滤/免打扰过滤/
M15 退订链接注入三处共用）均裸 `dsl.select` 直查 `sys_user`（租户隔离表），而同一偏好
过滤链路的偏好行走 `SqlWriters.fetchList` 自动装饰——强隔离开启时同路径口径分裂。
修复：抽出 `channelMasterCondition` / `addressUserCondition`（原边界条件外包
`SqlWriters.withTenant`）作为查询体与测试共用的单一产出点。

**验收标准**：新增 `NotificationPreferenceTenantScopeTest` 2 例 +
`NotificationSupportTenantScopeTest` 2 例全过（enforce=true 条件含 `tenant_id` 且绑定
当前租户、原边界保留；enforce=false 不追加）；通知域既有用例无回归；后端累计
1210 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 裸读租户装饰 | 两处 where 条件经 withTenant 注入 `tenant_id = current`（enforce=true 且表需隔离） |
| 口径一致 | 总开关/地址反查与偏好行（fetchList 自动装饰）同路径同口径，无分裂 |
| 开关语义 | enforce=false 单租户部署不追加租户条件，行为与既有完全一致 |
| 三处调用方收敛 | 地址反查单一入口：偏好过滤、免打扰过滤、退订链接注入一并生效 |
| 旁路不误伤 | TenantGovernanceService 治理统计经 @TenantIgnorable 旁路，不在装饰范围（设计语义） |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='NotificationPreferenceTenantScopeTest,NotificationSupportTenantScopeTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 1210 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`dispatchAsync` 未传递租户上下文，异步派发下全部自动装饰读一致降级为默认
放行（本轮装饰不改变该行为）；若需异步路径完整偏好过滤，可将 TenantContext 快照传递
接入 dispatchAsync。裸查询审计先例：R57 通知/短信摘要、R58 KeysetPager、R62 收件箱
明细、本轮总开关/地址反查。

---

### 3.6ee 异步通知派发租户上下文传播回归（NotificationService.dispatchAsync）

**目标**：`dispatchAsync` 在 `notificationExecutor` 线程池执行且不传递租户上下文——
强隔离开启时异步线程无作用域，偏好/免打扰/总开关/地址反查等自动装饰读按默认租户
过滤无行，M13/M14 接收侧过滤在异步派发下整体降级为默认放行。修复：`TenantContext`
新增 `callWith(scope, Supplier<T>)`（runWith 的有返回值重载，命名区分避免 lambda
重载歧义）；`dispatchAsync` 提交前快照 `TenantContext.current()`，异步线程内经
`callWith` 恢复后执行完整 dispatch 链路，结束后不污染池线程；调用线程无作用域时
保持既有行为。

**验收标准**：新增 `NotificationDispatchContextPropagationTest` 4 例 +
`TenantContextTest` 增 2 例全过（继承租户/平台管理员标记、旁路作用域传播且不回写
调用线程、无作用域保持既有行为、池线程无残留）；后端累计 1216 例、前端 165 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 作用域继承 | 异步线程内 `TenantContext.current()` 等于提交时刻调用线程快照（tenantId + platformAdmin） |
| 旁路传播 | `runWithBypass` 内提交 → 异步线程 bypass=true，且不回写调用线程 |
| 无作用域语义 | 调用线程无作用域时异步派发不伪造作用域（系统级触发既有行为） |
| 线程池卫生 | callWith 结束后恢复线程原作用域（无残留），池复用不串台 |
| 异常路径恢复 | callWith 在动作抛出时同样恢复/清除作用域 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system,scaffold-common -am test -Dtest='NotificationDispatchContextPropagationTest,TenantContextTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 15, Failures: 0, Errors: 0（NotificationDispatchContextPropagationTest 4 + TenantContextTest 11）
mvn -o test          # 预期 1216 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：快照语义为「提交时刻的调用线程作用域」，提交后调用线程切换作用域不影响
在途任务；SecurityContext 不随本传播走，异步派发审计仍以消息载体为准（M12 语义）。
其他异步线程池如存在同类缺省，可复用 callWith 快照模式（导出任务、通知派发两处先例）。

---

### 3.6ef 已读回执关键字子查询回归（MessageReadService / AnnouncementReadService）

**目标**：站内信与公告已读回执分页的「阅读人关键字」子查询均为裸 select 直查
`sys_user`（租户隔离表），三重缺陷：无 notDeleted（已删除用户命中）、无租户装饰
（强隔离开启时与主分页自动隔离口径分裂）、LIKE 通配符未转义（R59 收敛漏网点）。
修复：两服务各抽出 `readerKeywordCondition(keyword)`（notDeleted + withTenant +
likePattern/ESCAPE）作为条件单一产出点，子查询 where 直接使用。

**验收标准**：新增 `MessageReceiptKeywordConditionTest` 3 例 +
`AnnouncementReceiptKeywordConditionTest` 3 例全过（enforce=true 条件含 `tenant_id`
且绑定当前租户、未删除过滤与双列匹配保留；enforce=false 不追加；`a%b_c` 转义 +
ESCAPE）；后端累计 1222 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 未删除过滤 | 已删除用户不再命中关键字（幽灵用户从回执名单排除） |
| 子查询租户装饰 | 裸 select 条件经 withTenant 注入 `tenant_id = current`，与主分页口径一致 |
| LIKE 转义 | `%/_` 经 likePattern 转义 + ESCAPE 子句（R59 漏网点收敛） |
| 开关语义 | enforce=false 单租户部署不追加租户条件，其余行为一致 |
| 同构收敛 | 站内信/公告两处共用同形方法，测试与查询体单出口 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='MessageReceiptKeywordConditionTest,AnnouncementReceiptKeywordConditionTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 6, Failures: 0, Errors: 0
mvn -o test          # 预期 1222 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：resolveReceivers 的 USER_ROLE/USER_ORG 子查询依赖外层 fetchList(USER) 自动
隔离兜底，无需装饰；裸查询审计先例：R57 摘要、R58 KeysetPager、R60 聚合下推、
R62 收件箱明细、R63 总开关/地址反查、本轮回执关键字。

---

### 3.6eg 审批受让人解析租户口径回归（workflow AssigneeResolver）

**目标**：受让人解析全链路为裸 select 直查租户隔离表（sys_role/sys_org/sys_user/
sys_user_role/sys_user_org，7 类查询点）且无装饰——强隔离开启时租户 A 的流程可按
相同 role_code/org_id/用户 ID 解析到租户 B 的审批人（跨租户受让人泄露）。修复：
抽出 `roleByCodeCondition` / `orgExistsCondition` / `activeUserCondition` 三个已装饰
条件产出点，`resolveByUserIds`、`primaryOrgOf`、`userIdsByRole`/`userIdsByOrg`/
`userIdsByRoleInOrg`（含内层子查询）逐点补 `SqlWriters.withTenant`，原过滤语义不变。

**验收标准**：新增 `AssigneeResolverTenantScopeTest` 4 例全过（enforce=true 三条件
产出点含 `tenant_id` 且绑定当前租户、原边界保留；enforce=false 不追加）；workflow
既有用例无回归；后端累计 1226 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 角色解析租户化 | sys_role 按 role_code 查找注入 `tenant_id = current`（角色属租户隔离表） |
| 部门存在性租户化 | 发布期 ORG 校验限定当前租户，跨租户 org_id 校验失败 |
| 用户候选集租户化 | USER 直查与活跃用户子查询（含关联表解析）均限定当前租户 |
| 开关语义 | enforce=false 单租户部署不追加租户条件，行为与既有完全一致 |
| 语义不变 | deleted=0 / is_primary=1 等原过滤保留；匹配逻辑仅收紧候选集范围 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest='AssigneeResolverTenantScopeTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 1226 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：无租户上下文线程触发的流程操作按 fail-closed 返回空候选（被发起入口
「受让人为空」拦截），如引入超时升级等系统作业应为其实施 R64 `callWith` 快照传播。
security 域裸查询（token 版本/刷新令牌）以全局唯一 id 为访问边界且在认证链路中
租户时序无保证，维持不装饰裁决。裸查询审计先例：R57→R65 各轮 + 本轮。

---

### 3.6eh 浏览计数自增租户口径回归（CmsArticleService / DashboardTemplateService）

**目标**：文章与看板模板浏览计数自增均为裸 update 直改租户隔离表（`cms_article` /
`sys_dashboard_template`），id 来自 `POST /{id}/view` 路径参数、无前置装饰读取——
强隔离开启时可误增跨租户行计数（`FileService.download` 下载计数已装饰，此两处为
漏网点）。修复：两服务各抽出 `viewCountCondition(id)`（id 外包 `SqlWriters.withTenant`），
跨租户 id 命中 0 行静默无副作用。

**验收标准**：新增 `CmsArticleViewCountTenantScopeTest` 2 例 +
`DashboardTemplateViewCountTenantScopeTest` 2 例全过（enforce=true 条件含 `tenant_id`
且绑定当前租户、id 边界保留；enforce=false 不追加）；后端累计 1230 例、前端 165 例、
门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 计数更新租户化 | 裸 update 条件经 withTenant 注入 `tenant_id = current`（id 来自路径参数） |
| 静默无副作用 | 跨租户 id 命中 0 行，与「失败仅告警不阻塞」既有语义一致 |
| 开关语义 | enforce=false 单租户部署不追加租户条件 |
| 审计收官 | IdempotencyService/IM 预载/安全域/统计聚合复核排除，全仓裸查询无已知残留 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-cms,scaffold-workbench -am test -Dtest='CmsArticleViewCountTenantScopeTest,DashboardTemplateViewCountTenantScopeTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 4, Failures: 0, Errors: 0
mvn -o test          # 预期 1230 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`IdempotencyService` 读/写经 keyCondition 单点装饰、`purgeExpired` 全局清理
为设计语义；IM 批量预载（R61）与安全域（R66 裁决）以全局唯一 id 为访问边界维持
不装饰。裸查询审计先例：R57→R66 各轮 + 本轮收官。

---

### 3.6ei platformTables 配置漂移启动期校验回归（TenantEnforcement.validateConfiguration）

**目标**：`app.tenant.platform-tables` 原仅校验非空，两类漂移静默上线——①共享维表
（sys_tenant/sys_menu/sys_dict_type/sys_dict_data/sys_config/sys_api_resource）被移出
豁免列表：enforce=true 后查询被错误追加 tenant_id 过滤，而这些表的读取路径与缓存键
均按「无租户过滤」实现（平台数据不可见 / 缓存键与查询口径分裂，R62 据此排除的
DictDataService 缓存缺陷其成立前提正是本漂移）；②列表含 SqlTables 目录外的表名
（拼写漂移）静默失效。修复：共享维表基线缺失任一 fail-fast（含表名与修正建议）；
目录外表名 warn 告警（反射扫描静态 TableRef 常量并缓存，随目录演进自动同步）。

**验收标准**：`TenantEnforcementTest` 增 4 例全过（缺失 fail-fast 且错误含表名、
六表齐全通过、拼写漂移不阻断、enforce=false 不校验）；既有租户域用例无回归；后端
累计 1234 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 基线缺失 fail-fast | enforce=true 缺失任一共享维表即启动失败，错误含缺失表名与修正建议 |
| 基线与默认列表同源 | REQUIRED_SHARED_TABLES 与 TenantProperties 默认值、错误文案一致 |
| 拼写漂移告警 | 目录外表名 warn 不阻断；目录经反射扫描自动同步 |
| 开关语义 | enforce=false 不校验（既有单租户部署零影响） |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='TenantEnforcementTest,TenantIsolationRulesTest,TenantContextTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 25, Failures: 0, Errors: 0（TenantEnforcementTest 9 + TenantContextTest 11 + TenantIsolationRulesTest 5）
mvn -o test          # 预期 1234 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：fail-fast 基线为「只改配置不改代码」的半截迁移设防；架构演进（如字典改行级
隔离）须同步调整 REQUIRED_SHARED_TABLES 与查询/缓存实现。既有用例（默认列表/空列表/
enforce=false）与新校验全部兼容。

---

### 3.6ej 审计日志租户归属捕获侧定格回归（AuditAspect / AuditLogService）

**背景**：审计落库表 `sys_operation_log` 为租户隔离表，但 `AuditRecord` 不携带租户
字段，`AuditLogService.toEntity` 硬编码 `tenantId=0L`；落库又发生在 `auditExecutor`
线程（无租户上下文），强隔离开启后租户管理员的操作留痕全部归属平台租户，租户作用域
查询看不到自己的审计——审计可追责性对租户侧失效。

**修复**：租户归属在捕获侧（调用方线程）定格——`AuditRecord` 新增 `tenantId` 字段
与 fluent `tenant(Long)`；`AuditAspect.build` 按「`TenantContext.isSet()` 取当前
作用域 → 未设置但 enforce 开启收紧到配置默认租户 → 其余记 null」三级口径捕获
（与读路径无作用域语义一致）；`toEntity` 取 `record.getTenantId()`，null 回落
`0L` 平台租户保持旧行为兼容。`build`/`toEntity` 改包级可见供测试（先例模式）。
读路径（query/keysetPage/findByTraceId/recentActivities）均经 SqlWriters 自动装饰，
归属修复后租户侧即可见，无需改动。

**验收标准**：`AuditTenantAttributionTest` 5 例全过（捕获当前作用域、enforce 无
作用域回落默认租户、无上下文且隔离关闭记 null、toEntity 映射 42/null→0、fluent
字段与 getter 列保留）；后端累计 1239 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 捕获侧定格 | 调用方线程捕获租户归属，异步落库线程无上下文也能正确归属 |
| 口径与读路径一致 | enforce 无作用域收紧默认租户；隔离关闭记 null 系统级操作 |
| null 回落兼容 | toEntity 将 null 回落 0L 平台租户，与历史行为兼容 |
| 读路径自动装饰 | sys_operation_log 查询经 SqlWriters 装饰，租户侧可见自己的留痕 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='AuditTenantAttributionTest,AuditRetentionRulesTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 8, Failures: 0, Errors: 0（AuditTenantAttributionTest 5 + AuditRetentionRulesTest 3）
mvn -o test          # 预期 1239 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：归属口径为「写侧定格」，不涉及读侧放宽；`AuditLogExportTask` 的
`EXPORT_TENANT=0L` 仅用于脱敏策略解析（非行过滤），租户管理员导出暂按平台脱敏
策略处理，按租户精化属后续独立事项。

---

### 3.6ek 审计日志导出脱敏策略按当前发起人解析回归（AuditLogExportTask）

**背景**：`AuditLogExportTask` 以硬编码 `EXPORT_TENANT=0L` + 空 `roles` 解析
`audit.ip` 脱敏策略——策略中心按租户隔离，租户级策略被忽略、`ROLE_EXEMPT` 豁免
永不生效，与「脱敏策略中心集中管控脱敏算法与角色豁免」的设计意图矛盾；而导出中心
`downloadAsync` 早已向导出线程传播 SecurityContext（R53-54 先例），主体信息一直可用。

**修复**：改用既有入口 `MaskStrategyResolver.resolveForCurrentUser(facade, ...)`——
按当前导出发起人主体解析租户与豁免角色：租户级 `audit.ip` 策略生效（平台默认策略仍
被继承）、策略中心角色豁免生效；无主体系统级场景回落平台租户(0)且无豁免角色，与旧行
为兼容。删除 `EXPORT_TENANT` 常量；数据面不变（仍 `sensitiveVisible=false` 查询）。

**验收标准**：`AuditLogExportTaskTenantMaskTest` 5 例全过（租户策略 + 豁免角色生效、
非豁免角色仍脱敏、租户无策略继承平台默认、无主体回落平台租户且无豁免、无策略回落
默认 IP 掩码）；后端累计 1244 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 租户级策略生效 | 发起人租户注册的 audit.ip 策略参与命中（平台默认仍可继承） |
| 角色豁免接线 | 策略中心 ROLE_EXEMPT 豁免按发起人角色判定，命中则放行 |
| 系统级兼容 | 无主体回落平台租户(0) + 无豁免角色，与旧 EXPORT_TENANT 行为一致 |
| 数据面不变 | 查询仍 sensitiveVisible=false，导出文件不出现原始 IP 的兜底边界不变 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='AuditLogExportTaskTenantMaskTest,ExportContextPropagationTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 8, Failures: 0, Errors: 0（TenantMaskTest 5 + ContextPropagationTest 3）
mvn -o test          # 预期 1244 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：豁免放行的是视图级已掩码值（`AuditLogView` 的 IP 一律先经 `maskIp`）；
导出数据行仍按 TenantContext 作用域过滤，租户管理员看不到跨租户行。若未来需要
「导出文件出现豁免明文」，须另行调整视图层数据源，属独立事项。

---

### 3.6el 无作用域租户告警节流回归（TenantEnforcement.shouldWarnNoScope）

**背景**：`shouldEnforce` 位于每次数据访问的裁决热路径，无作用域告警（enforce=true
且线程无 TenantContext）原为全局一次性——首个瞬态命中即永久静音，异步任务真正漏设
作用域时运维无从感知，告警失去持续守护能力。

**修复**：改为 60s 时间窗节流——窗口内重复命中仅累计抑制计数，告警正文携带
「窗口内已抑制 N 次同类告警」（与 OrderedKafkaConsumer 提交失败节流先例同型）；
节流裁决抽为包级可见纯函数 `shouldWarnNoScope(nowMillis)`（时刻由调用方传入，离线
可测），并发 CAS 失败同样计入抑制；新增公开观测口 `noScopeWarnSuppressedCount()`。
裁决行为零变化。

**验收标准**：`TenantEnforcementTest` 增 3 例全过（窗口内抑制并累计计数含边界
59_999/60_000ms、并发 CAS 失败计入抑制、enforce 无作用域走节流路径且裁决不变）；
既有租户域用例无回归；后端累计 1247 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 窗口内节流 | 首次命中放行，窗口内重复命中抑制并累计（边界 59_999/60_000ms 实测） |
| 并发严格受限 | CAS 失败视为他线程刚告警，同样计入抑制，频率不因并发而放大 |
| 裁决零变化 | shouldEnforce/currentTenantId 收紧语义不变，既有用例全部兼容 |
| 持续守护 | 窗口过期后新命中放行告警，不再一次性静音 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-common -am test -Dtest='TenantEnforcementTest,TenantIsolationRulesTest,TenantContextTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 28, Failures: 0, Errors: 0（TenantEnforcementTest 12 + TenantContextTest 11 + TenantIsolationRulesTest 5）
mvn -o test          # 预期 1247 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：60s 窗口为常量（非配置项），节流仅影响日志频率、不影响数据访问裁决；
抑制计数随进程生命周期累计、重启清零。同轮完成 Kafka OrderedKafkaConsumer 租户
作用域查证（框架内置 handler 仅日志、死信表无 tenant_id 列且 withTenant 对无列表
原样放行），记录为排除项、无需改动。

---

### 3.6em 门禁契约别名归组回归（check-api-contract）

**背景**：控制器以 `@RequestMapping({"/api/a", "/api/b"})` 注册双路径别名时，门禁把每个
别名展开为独立路由条目——前端消费其一，另一条永远落进 `backend_only`，产生幽灵差异误导
契约审计（曾据此误判「缺前端视图」，逐项核实均为伪缺口）。

**修复**：`check-api-contract.py` 新增 `backend_alias_groups()`（同控制器同方法级子路径的
多 base 别名组）与纯函数 `filter_backend_only()`——任一别名被前端消费即整组视为已消费；
INFO 汇总携带「别名归组抑制 N 条」可观测。实测 backend_only 36 → 22、抑制 14 条；
strict 阻断口径（frontend_only / method_mismatch）不受影响。

**验收标准**：`test_check_api_contract.py` 增 3 例全过（别名组抑制纯函数 ×2、真实仓库
MessageReadController 别名组识别且 grouped < raw），累计 17 例；仓库级
`test_repo_contract_is_clean` 仍绿；门禁 --strict EXIT=0。

| 契约 | 覆盖点 |
|---|---|
| 别名整组裁决 | 任一别名被消费 → 整组不报 backend_only |
| 孤立路径不受影响 | 非别名组的未消费路径维持原样上报 |
| 真实仓库识别 | MessageReadController 双 base 别名组被识别且收敛生效 |
| strict 口径不变 | frontend_only / method_mismatch 阻断逻辑零变化 |

```bash
cd java-admin-framework
python3 -m unittest scripts.tests.test_check_api_contract   # 预期 Ran 17 tests, OK
python3 scripts/check-api-contract.py
# 预期末行：backend_only 22（别名归组抑制 14 条）；EXIT=0
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：归组按控制器文件内「多 base × 同方法级子路径」识别；单 base 控制器与跨控制器
共享路径不参与归组。`/api/workflow/instances/{id}` 与 `/api/workflow/tasks/{}/claim`
为真实未接入端点（前者信息已由审批门户 detail 聚合覆盖、后者与 approval actions 的
claim 同语义），保留为 REST 层能力、不阻断。

---

### 3.6en 刷新令牌全生命周期与用户创建主链路测试回归（RefreshTokenService / UserService）

**背景**：TEST-COVERAGE-PLAN 第二批推进（清单 1.2/1.3）——security 优先级最高的
「TokenService 签发/刷新/吊销轮换」与 system「用户服务主链路」此前无服务级测试；
按既定「纯单测 + 内存 fake」口径补齐，零新增依赖。

**实现**：`RefreshTokenServiceLifecycleTest`（14 例）经 FakeMapper 按语句绑定值特征路由
（REUSE_DETECTED / ROTATED / LOGOUT / DEVICE_REVOKED / SESSION_LIMIT / 其余视为
last_used_at 刷新），锁定签发（哈希落库不存明文、UA 截断、TTL 精确生效）、校验四态
（有效 touch / 吊销连带家族 / 过期不连带 / 未知拒绝）、轮换兼容（历史无 familyId 签发、
过期不占用）、吊销四口径（含空设备回落全量返回 -1）与会话挤占（最早登录淘汰）。
`UserServiceCreateChainTest`（7 例）经 mockStatic(SqlWriters)（须桩
`notDeleted → DSL.trueCondition()`，历史教训）锁定创建预校验顺序、唯一键冲突 409
文案映射、成功链（哈希非明文 / password_expired=1 / 口令入历史 / 岗位透传）。

**验收标准**：两个新测试类 21 例全过；后端累计 1268 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 明文不落库 | 签发返回 raw 但落库绑定仅含 SHA-256 哈希与截断 UA |
| 重放连带家族 | 已吊销令牌再校验/轮换 → 家族整体吊销（REUSE_DETECTED） |
| 过期 ≠ 重放 | 过期令牌拒绝（REFRESH_INVALID）且不连带家族 |
| 冲突文案映射 | 插入唯一键冲突回查转换为与预校验一致的 409，且回滚语义不写历史 |
| 首登强改密 | 创建成功 password_expired=1、口令入密码历史、岗位可选透传 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security,scaffold-system -am test -Dtest='RefreshTokenServiceLifecycleTest,UserServiceCreateChainTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 21, Failures: 0, Errors: 0（Lifecycle 14 + CreateChain 7）
mvn -o test          # 预期 1268 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：FakeMapper 的 `select` 通道同时承载 `fetchOne`（findByRaw）与列投影
（revokeOldestSessions），按「会话行是否非空」路由；`SqlWriters.deleteByColumn` 为
void 静态方法，mockStatic 下默认静默不可桩返回值。security 剩余项（OAuth2 回调端点、
在线会话服务编排）与 system 剩余项（角色/菜单/接口资源链）依计划后续批次推进。

---

### 3.6eo OAuth2 授权/同意回调与在线会话链路测试回归（Authorize / Consent / OnlineSessionFilter）

**背景**：TEST-COVERAGE-PLAN 第二批第 1 项（security）剩余收口——OAuth2 授权码流程的
「授权端点 / 同意端点」与「在线会话管理」（强制下线过滤器、禁用踢下线事件、登录限制到期
自动解除）此前无端点级/过滤器级测试；沿用「纯单测 + Mock 端口」口径，零新增依赖。

**实现**（5 个测试类 / 35 例，纯测试无生产代码改动）：

- `OAuth2AuthorizeEndpointTest`（11 例）：协议校验顺序（response_type 白名单 → 客户端
  启用态 → PKCE 强制与结构 → scope 子集 → redirect_uri 白名单 → 主体认证）；未同意分流
  返回 200 + `consent_required` + RS256 签名 consent_token（跨请求唯一，可经公钥解码并
  断言 subject/client_id/scope/redirect_uri/state claims）；已同意直接签发授权码
  （CodeContext 绑定用户/客户端/scope/PKCE 挑战透传）；scope 缺省回落客户端全量 scope
  （LinkedHashSet 保序）。
- `OAuth2ConsentEndpointTest`（8 例）：consent_token 签名校验（畸形串 / 异钥签名 → 400
  invalid_grant）、未认证 401、subject 与当前用户不匹配拒绝跨用户授权、deny 决策
  access_denied 且不签发授权码、allow + remember 缺省落库并签发（state 透传、CodeContext
  绑定 consent_token claims）、remember=false 由 service 内部跳过落库、scope 串多值解析。
- `OnlineSessionFilterTest`（8 例）：未认证/无 X-Device-Id 跳过校验与心跳、OFFLINE 会话
  下一请求即 401（AUTH_005）且链路终止、ONLINE 放行 + 心跳 touch、无会话行（历史令牌）
  fail-open、会话查询异常 fail-open、心跳节流（间隔内仅一次 touch）、touch 失败不阻断。
- `UserDisabledSessionRevokerTest`（3 例）：以 DISABLED 原因标记全量会话离线、事件类型
  绑定、端口异常自愈不拖累事件总线。
- `LoginRestrictionAutoReleaseTest`（5 例）：定时任务与启动补偿都调用 releaseExpired、
  各自异常自愈、任务不触碰无关端口方法。

**验收标准**：5 个测试类 35 例全过；后端累计 1303 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 跨用户授权防护 | consent_token subject ≠ 当前用户 → invalid_grant |
| consent_token 完整性 | 畸形串 / 非本服务私钥签名 → invalid_grant，不进入决策 |
| 强制下线即时生效 | JWT 合法但会话 OFFLINE → 下一个请求 401（AUTH_005） |
| fail-open 立场 | 无会话行 / 查询异常 → 放行（与 TokenVersionVerifier 同口径） |
| 心跳写放大治理 | 同一用户+设备间隔内至多一次 touch |
| 事件驱动踢下线 | UserDisabledEvent → 全量会话 DISABLED 下线，异常自愈 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-security -am test -Dtest='OnlineSession*Test,UserDisabledSessionRevokerTest,LoginRestrictionAutoReleaseTest,OAuth2AuthorizeEndpointTest,OAuth2ConsentEndpointTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 35, Failures: 0, Errors: 0
mvn -o test          # 预期 1303 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：测试中 `new ObjectMapper()` 必须注册 `JavaTimeModule`（或
`findAndRegisterModules()`）——`Result.timestamp` 为 `Instant`，缺 JSR310 模块时序列化抛
`InvalidDefinitionException`，被过滤器 fail-open 的 catch 吞掉后放行而非返回 401
（生产环境 Spring Boot 注入的 ObjectMapper 已自带该模块，本坑仅现于手工构造场景）。
FilterChain 验证须用 `ArgumentMatchers.any()`——`anyString()` 只匹配 String 实参，
`doFilter(ServletRequest, ...)` 永不匹配导致 never 校验误报。至此计划第 1 项
「OAuth2 回调、在线会话管理」与「TokenService」均收口；system 剩余项（角色/菜单/
接口资源链）依计划后续批次推进。

---

### 3.6ep 角色/菜单/接口资源服务主链路测试回归（RoleService / MenuService / ApiResourceService）

**背景**：TEST-COVERAGE-PLAN 第二批第 3 项（scaffold-system）收口——用户服务已于 §3.6en
覆盖，本批补齐角色/菜单/接口资源三个核心主数据服务的写路径语义与授权联动；
沿用「纯单测 + mockStatic(SqlWriters)」口径，零新增依赖。

**实现**：`RoleServiceChainTest`（8 例）锁定创建缺省语义与逐条绑定、更新绑定二义契约
（`menuIds/apiIds` 为 null=不改动授权且不触发令牌失效；空集合=清空全部绑定且
`bumpRoleHolders`）与删除级联（先失效旧令牌再清关联，CUSTOM 数据权限先清机构关联再清
规则）。`MenuServiceChainTest`（11 例）锁定创建缺省值与 V83 审计列、menuType 白名单
（预校验顺序：编码查重先于类型校验）、删除子菜单守卫、更新防环（拒挂自身/拒移到子孙
之下）、`version/tenant_id` 原值保持、排序复制语义（仅覆盖 sortNo）、用户动态菜单树
（可见性+状态过滤、祖先链补全、sort_no+id 确定性排序）。`ApiResourceServiceChainTest`
（7 例）锁定创建归一与缺省、物理删除语义、扫描预览差异分类（免鉴权/无权限码接口不参与
比对）、同步契约（仅同步三字段、人工 status/riskLevel 显式置 null 防 NOT_NULL 策略
误覆盖、新增自动授予 SUPER_ADMIN 且幂等、失效记录仅报告不删除）。

**验收标准**：三个新测试类 26 例全过；后端累计 1329 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 绑定二义契约 | 更新角色 null=保留授权、空集合=清空，且授权变化联动令牌失效 |
| 删除级联卫生 | 角色/菜单删除清理全部无外键关联表，孤儿行不残留 |
| 菜单防环 | 拒绝挂到自身/子孙之下；动态树祖先链补全防悬空 |
| 乐观锁保护 | 菜单更新 version/tenant_id 维持原值，仅覆盖请求字段 |
| 同步字段边界 | 接口资源同步仅动三字段，人工 status/riskLevel 不被覆盖 |
| 超管授权幂等 | 新增接口自动授予 SUPER_ADMIN，已绑定不重复插入 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='RoleServiceChainTest,MenuServiceChainTest,ApiResourceServiceChainTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 26, Failures: 0, Errors: 0
mvn -o test          # 预期 1329 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：动态菜单列表（`menusForCurrentUser`）测试桩须返回可变列表——生产代码对
`fetchList` 结果原地 `sort`，`List.of()` 会抛 UnsupportedOperationException；
`ApiResourceScanner` 为具体类可正常 mock，但 `shouldPersist` 须 `thenCallRealMethod()`
让扫描桩与真实判定（hasPermission + REQUIRED）同口径；`isOutdated` 按
permissionCode/resourceName/authMode 三字段比较，扫描桩与库存桩资源名须对齐。
TEST-COVERAGE-PLAN 第二批（1/2/3 项）至此全部收口，余下为环境受限项。

---

### 3.6eq 工作流审批动作门面与流程监控测试回归（ApprovalActionService / WorkflowMonitorService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E7 批次——workflow 模块两个此前无测试的服务层
链路：审批中心动作门面（写路径）与流程监控（读面 + 催办写面）。沿用「纯单测 + Mock
端口」口径，零新增依赖。

**实现**：`ApprovalActionServiceTest`（16 例）锁定发起 PUBLISHED 守门（参数四项按序
前置校验、空数据兜底放行、未知 processKey 与同名草稿设计均由门面自行守门——不信任
上游聚合层过滤）、TRANSFER 不得混入审批动作（直达 complete 会被当作普通通过的静默
业务语义错误）、转办/委派目标用户校验与委托编排。`WorkflowMonitorServiceTest`（13 例）
锁定定义挂起/激活守卫（404 / 重复操作幂等拒绝 409）、催办守卫链（任务不存在 404 →
未认领 409 → 最小间隔 429 且文案透出间隔分钟数）、催办成功 = 实时提醒推送 + REMIND
记录落库同事务（opinion 记录最小间隔供审计）、统计五计数器装配、超期任务视图映射
（扩展表回填标题/业务单号/办理人姓名、扩展缺失降级为 null 不丢行）。

**验收标准**：两个新测试类 29 例全过；后端累计 1358 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 发起守门 | 仅 PUBLISHED 设计可发起；门面不信任上游过滤，自行校验状态 |
| TRANSFER 语义拦截 | 转办不得作为审批动作提交，否则会被引擎当作普通通过 |
| 催办防轰炸 | 最小间隔内 429，文案透出间隔分钟数便于前端提示 |
| 催办同事务 | 推送与 REMIND 记录落库绑定，回滚不留「已催办」无通知中间态 |
| 幂等状态机 | 定义重复挂起/激活 409，OK 才委托引擎 |
| 超期视图降级 | 扩展表缺失的实例标题/业务单号为 null，行不丢失 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest='ApprovalActionServiceTest,WorkflowMonitorServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 29, Failures: 0, Errors: 0
mvn -o test          # 预期 1358 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`WorkflowMonitorService.stats()` 对 `SqlWriters.count` 的四次调用顺序敏感
（running → pending → todayStarted → todayFinished），桩须按序返回；`CompleteTaskRequest`
字段顺序为 (taskId, action, opinion, operationId)；催办间隔判定依赖
`fetchList(WF_APPROVAL_RECORD, ..., any(), any())` 双条件 + 排序参数桩。业务模块剩余
主链路（cms/im/job/kafka/monitor 等）按 E 口径后续批次继续。

---

### 3.6er 工作台统计聚合与报表导出规则测试回归（ReportStats / ReportCsvWriter / ReportSheets / WorkbenchService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E8 批次——workbench 模块的报表规则三件套
（纯函数，零依赖）与工作台统计聚合服务此前均无测试；沿用「纯单测 + Mock」口径，
零新增依赖。

**实现**：`ReportStatsTest`（6 例）锁定耗时分布分桶标签与 SQL 聚合顺序严格一致
（NULL 桶「无耗时记录」优先——历史缺陷锁定，曾按「<100ms」打头导致标签整体错位）、
占比 1 位小数与零总量全 0.0、P95 最近秩估算（null 忽略 / 空 0）、小时与日期连续补零
序列（失败数取第三元素缺省 0）。`ReportCsvWriterSheetsTest`（10 例）锁定 CSV 多段结构
与标题段关键字仅在有值时透出、统计视角主/次指标按类型切换、明细行缺失 key 归一空串、
文件名约定、BOM+CRLF 字节、isStatView 分类口径；多 Sheet 模型与 CSV 同源同口径
（使用视角 4 页、统计视角无「涉及模块数」行、明细页仅在有列时存在、趋势表头按类型
切换）。`WorkbenchServiceTest`（2 例）锁定周期型卡片真实环比（含 previous=0 记 100%）
与快照型趋势恒持平不伪造涨跌、未登录「我的待办」恒为 0 且不触发任务表计数查询。

**验收标准**：三个新测试类 18 例全过；后端累计 1376 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 分桶标签对齐 | NULL 桶优先与 SQL 聚合顺序严格一致（历史缺陷回归锁定） |
| 双格式同源 | CSV 多段与多 Sheet 页由同一标签函数派生，字段口径永不漂移 |
| 明细归一 | 行数据缺 key/null → 空串（List.of 不接受 null） |
| 趋势真实性 | 周期型真实环比、快照型恒持平，不伪造涨跌 |
| 导出字节 | UTF-8 BOM + CRLF，Excel 直接打开中文不乱码 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workbench -am test -Dtest='ReportStatsTest,ReportCsvWriterSheetsTest,WorkbenchServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 18, Failures: 0, Errors: 0
mvn -o test          # 预期 1376 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`WorkbenchService.stats()` 对 `SqlWriters.count` 的调用按表分组顺序敏感
（USER×2 → WF_INSTANCE_EXT×3 → WF_TASK_EXT → SYS_API_RESOURCE），桩须按各表调用序
依次返回（Mockito 顺序桩按「方法+匹配器」分组计数）；`ReportQuery` 构造器对
rangeType 强校验（null 即 VALIDATION_ERROR）。业务模块剩余主链路（monitor 告警收件箱、
im 会话、job 调度编排等）按 E 口径后续批次继续。

---

### 3.6es 告警接收环形收件箱与运维查询测试回归（AlertReceiverService / AlertInboxService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E9 批次——monitor 告警链路两个此前无测试的
服务：Alertmanager webhook 接收入箱与收件箱运维查询；沿用「纯单测 + Mock」口径，
零新增依赖。

**实现**：`AlertReceiverServiceTest`（8 例）锁定 webhook 入箱字段映射与事件发布、
null/空 payload 返回 0、null 元素防御跳过、环形裁剪（挤出最旧）、容量下限钳 1
（配置误填 0 时裁剪循环会 CPU 空转——历史注释锁定的语义）、合成告警
`ingestSynthetic` 与 webhook 共用收件箱/事件流、清空窗口不影响后续接收、
`inbox()` 快照副本不暴露内部队列。`AlertInboxServiceTest`（5 例）锁定条件筛选
（状态白名单、severity 大小写不敏感）、limit 按容量自适应钳制、空收件箱返回空列表
而非 null、汇总口径（总数 = firing + resolved = severity 各桶之和，缺 severity 归入
unknown 桶）、清空委托。

**验收标准**：两个新测试类 13 例全过；后端累计 1389 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 有界窗口 | 环形裁剪挤出最旧；容量下限钳 1 防 CPU 空转 |
| 防御性接收 | null payload / null 元素跳过，伪造请求不致 500 |
| 来源无关收件箱 | 规则引擎合成告警与 webhook 共用同一收件箱与事件流 |
| 汇总守恒 | 总数 = 状态两桶之和 = severity 各桶之和（含 unknown） |
| 窗口语义取舍 | 只提供整体清空，不提供单条删除（窗口型存储） |

```bash
cd java-admin-framework
mvn -o -pl scaffold-monitor -am test -Dtest='AlertReceiverServiceTest,AlertInboxServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 13, Failures: 0, Errors: 0
mvn -o test          # 预期 1389 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`AlertProperties.setInboxCapacity` 语义为「容量下限钳 1」，测试须显式 set
以覆盖默认 200；收件箱为进程本地有界窗口（多实例部署跨实例汇总走指标/日志侧）；
`AlertInboxService.list` 的 limit 钳制经 `AlertInboxRules.normalizeLimit(null, capacity)`
默认 100 再与容量取小。业务模块剩余主链路（im 会话、job 调度编排、NPlusOne/
Readiness 等）按 E 口径后续批次继续。

---

### 3.6et IM 会话主链路测试回归（ImConversationService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E10 批次——im 模块会话服务主链路
（创建校验、成员增删、退出与删除），此前仅规则层（ImRules）与消息服务有测试；
沿用「纯单测 + Mock（mockStatic(SqlWriters)）」口径，零新增依赖。

**实现**：`ImConversationServiceChainTest`（12 例）锁定创建校验四类拒绝（类型
白名单 / 成员为空 / P2P 成员数 / 成员含本人）；P2P 不落标题、GROUP 保留标题、
创建者去重并入（LinkedHashSet 语义）且自动 OWNER 入会、对方 MEMBER；群成员增删
——P2P 拒绝、唯一键「复活已删除行」（deleted=1 行 updateById 复活而非 insert）、
无历史行才新建、群主不可被移除、成员不存在、群主移除他人走逻辑删除；退出链路
——非成员拒绝、最后一名成员退群整体逻辑删除（会话 + 成员 + 消息）、群主退出且仍有
成员时按成员行 id 升序交接最早成员（memberRole 置 OWNER + 会话 ownerId 同步 +
自身逻辑删除）；删除会话仅群主且级联逻辑删除全部成员与消息。

**验收标准**：新测试类 12 例全过；后端累计 1392 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 创建者并入去重 | LinkedHashSet 去重 + 创建者并入，重复成员不重复入会 |
| 唯一键复活语义 | deleted=1 历史行 updateById 复活（deleted=0 + status=ACTIVE），不 insert |
| 群主不变式 | 群主不可被移除；退出且仍有成员时交接最早成员（行 id 升序） |
| 交接一致性 | 新 OWNER memberRole 与会话 ownerId 同步更新，退出者自身逻辑删除 |
| 级联删除 | 仅群主可删；会话 + 全部成员 + 全部消息统一逻辑删除 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-im -am test -Dtest='ImConversationServiceChainTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 12, Failures: 0, Errors: 0
mvn -o test          # 预期 1392 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：群主交接路径调用 `fetchList` 的 5 参重载（Condition + OrderField 变长参数），
测试桩须按 5 个 matcher 编写——4 参重载桩不会命中带排序的调用（Mockito 单 `any()`
只匹配恰好一个 vararg 元素）；级联删除桩返回的实体须带 id，否则 `delete(..., null, true)`
与 verify 侧 `any(Long.class)` 不匹配（null 不命中类型匹配器）导致静态桩 verify 报错。
「后端累计」口径自本轮起按 surefire 模块汇总实测（HEAD 基线复跑为 1380 例，此前条目
所记 1389 系统计口径偏差）。业务模块剩余主链路（job 调度编排、NPlusOne/Readiness 等）
按 E 口径后续批次继续。

---

### 3.6eu 任务 DAG 调度编排测试回归（JobDagService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E11 批次——job 模块 DAG 编排服务主链路
（上游成功事件驱动下游即时触发），此前仅规则层 / 执行器 / 调度恢复有测试；沿用
「纯单测 + 端口 Mock」口径（零静态桩、零 Spring、零新增依赖）。

**实现**：`JobDagServiceChainTest`（13 例）锁定成功事件驱动幂等语义（仅 WAITING 且
依赖全部满足的下游触发，RUNNING/PAUSED 跳过）、悬空上游视为已满足、手动触发返回
实际触发数、调度不可用降级、三种触发类型注册分支（CRON / SIMPLE / ONE_TIME 固定
now+2s）、SIMPLE 间隔非法与未知触发类型拒绝、删除守卫文案、WAITING 精确写、下游
查询委托、就绪判定（任务缺失 / 无依赖 / COMPLETED 或 success_runs>0）、依赖编辑
校验（自依赖 / 不存在 / 环）与无环、空依赖放行。

**验收标准**：新测试类 13 例全过；后端累计 1405 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 幂等即时触发 | 仅 WAITING 且就绪者触发；RUNNING/PAUSED/未就绪不重复调度 |
| 悬空边不阻塞 | 上游已删除（findById 空）视为已满足，下游可继续编排 |
| 降级语义 | 调度引擎不可用 → 不注册、不改状态、返回 0 |
| 就绪判定 | COMPLETED 或 success_runs>0 均算「至少成功一次」；无依赖恒就绪 |
| 依赖编辑守卫 | 自依赖 / 依赖不存在 / 环三类拒绝；清空依赖放行 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-job -am test -Dtest='JobDagServiceChainTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 13, Failures: 0, Errors: 0
mvn -o test          # 预期 1405 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：就绪判定将「上游不存在」视为已满足（防悬空边永久阻塞），测试编排「未就绪
下游」须让其依赖真实存在且未成功的任务而非省略打桩；WAITING 任务触发配置由
JobValidator 创建/编辑时守门，即时触发复用同一解析链（triggerTypeOrNull /
JobNextFire.compute）。业务模块剩余主链路（NPlusOne/Readiness 等）按 E 口径后续
批次继续。

---

### 3.6ev N+1 检测链路与就绪探针测试回归（NPlusOneProbe / Listener / Registry / NPlusOneService / ReadinessService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E12 批次——framework 检测层 N+1 探测链路
（此前零测试）与 monitor 运维侧（聚合查询、就绪探针）；沿用「纯单测 + 真实组件 /
端口桩」口径，零 Spring 上下文、零新增依赖。

**实现**：`NPlusOneDetectionChainTest`（11 例）锁定同构指纹归一化（字面量/数字折叠、
空白/等号紧缩）、跨阈值仅越限一次上报、阈值下限钳 2、请求级 reset、监听器仅越限点
登记留存与 fail 模式抛阻断异常（登记失败静默吞掉）、过滤器先清理再放行、留存环形
淘汰与倒序检索、防御性登记（空指纹/计数下限/超长截断）与清空保累计。
`NPlusOneServiceTest`（4 例）锁定 limit 校验（1~200）、倒序视图映射、状态装配、
清空留列表保累计。`ReadinessServiceTest`（2 例）锁定 UP/DOWN 判定与 details 口径。

**验收标准**：三个新测试类 17 例全过；后端累计 1422 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 同构聚合 | 仅参数不同的 SQL 折叠为同一指纹计数（N+1 判定基础） |
| 防刷屏 | 仅恰好跨越阈值的一次上报 / 登记；fail 模式仅在该点抛阻断异常 |
| 只增旁路 | 登记失败静默吞掉；空指纹忽略；计数下限 1；超长 SQL 截断 |
| 有界留存 | 环形淘汰最旧；倒序检索；不可变列表；清空仅清列表、累计单调 |
| 就绪口径 | 只看数据库；缓存等可降级依赖故障不摘实例（《方案》§10.3） |

```bash
cd java-admin-framework
mvn -o -pl scaffold-framework,scaffold-monitor -am test -Dtest='NPlusOneDetectionChainTest,NPlusOneServiceTest,ReadinessServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 17, Failures: 0, Errors: 0
mvn -o test          # 预期 1422 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：探测状态为线程局部（ThreadLocal），跨请求隔离由 `NPlusOneResetFilter` 在
请求入口 reset（先清理再放行，过滤器顺序保证计数不串台）；fail 模式默认关闭、仅在
测试/IT profile 开启。至此 E 口径候选业务主链路全部收口，后续批次转向环境受限项
（JaCoCo 阈值、@vue/test-utils、网关、外部 SDK）或按需补强。

---

### 3.6ew CMS 文章服务主链路测试回归（CmsArticleService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E13 批次——cms 模块此前仅规则层与树构建/
状态校验/浏览计数口径有局部测试，本批覆盖核心服务 CmsArticleService 的文章管理主链路
（E13 条目初稿「模块零测试」表述失实，E14 批次核实修正）；沿用
「纯单测 + mockStatic(SqlWriters)」口径，零新增依赖。

**实现**：`CmsArticleServiceChainTest`（15 例）锁定创建默认 DRAFT 与作者回落、直接
PUBLISHED 创建补登发布时间并广播事件、未来排期归 SCHEDULED、栏目两类拒绝；更新前
版本快照（C4）与置空列显式声明（取消排期 / 清下线时间）；发布/下线幂等（不刷时间戳、
不重复广播、不触碰存储）；重新发布清下线时间与排期；浏览计数失败仅告警不阻塞；定时
发布逐条容错；批量移动/排序/恢复归一去重与缺失跳过；悬挂栏目守卫；彻底删除级联
物理清理版本与预览令牌。

**验收标准**：新测试类 15 例全过；后端累计 1437 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 发布一致性 | 转入 PUBLISHED 的所有路径（创建 / 更新 / 发布 / 定时）共用「补登 publishedAt + 广播一次」 |
| 幂等流转 | 已 PUBLISHED/OFFLINE 重复调用不刷时间戳、不重复广播、不触碰存储 |
| 置空列契约 | updateById 跳过 null，取消排期 / 清下线时间须显式声明 nullColumns |
| 批量原子性 | 归一去重（重复 id 保留首现）、缺失/悬挂 id 跳过回报、不抛错中断 |
| 回收站守卫 | 仅回收站文章可恢复/彻底删除；栏目已删除拒绝恢复；purge 级联物理清理 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-cms -am test -Dtest='CmsArticleServiceChainTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 15, Failures: 0, Errors: 0
mvn -o test          # 预期 1437 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`SqlWriters` 条件的 `toString` 仅渲染占位符 `?`，静态桩无法按参数值路由——
批量恢复用例按「归一保序 + 调用次序」桩定。cms 剩余服务（栏目树、版本、公共查询、
预览令牌）与 system 模块大服务（通知/租户/导入导出）按 E 口径后续批次继续。

---

### 3.6ex CMS 栏目守卫与版本/预览令牌测试回归（CmsCategoryService / CmsArticleVersionService / CmsPreviewTokenService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E14 批次——收口 cms 剩余未测服务（栏目
CRUD 守卫、文章版本历史 C4、草稿预览令牌 C6）；沿用「纯单测 +
mockStatic(SqlWriters)」口径，零新增依赖。

**实现**：`CmsCategoryServiceChainTest`（5 例）锁定编码唯一（更新排除自身）、父栏目
存在性、缺省归一、删除守卫文案与放行。`CmsArticleVersionServiceChainTest`（7 例）
锁定快照去重（内容未变跳过）、版本号 max+1、回滚三类拒绝、写回显式清排期
（OFFLINE 目标保留 offline_at）、回滚动作固化新版本（v3/回滚自 v1）。
`CmsPreviewTokenServiceChainTest`（6 例）锁定令牌生成（32 位十六进制、TTL 缺省 24h）
与统一 404 校验语义（不泄露令牌有效性）。**测试驱动修复**：
`CmsPreviewTokenRules.expiryAfter` 参数 `int → Integer` 并对 null 回落默认 24h——
控制器省略 ttlHours 参数时历史实现拆箱 NPE（500）。

**验收标准**：三个新测试类 18 例全过（含既有规则测试回归）；后端累计 1455 例、
前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 栏目不变式 | 编码租户内唯一（更新排除自身）；删除前无子栏目且无关联文章 |
| 快照去重 | 内容未变跳过重复快照；版本号单调 max+1 |
| 回滚语义 | 写回显式清排期（快照不含排期字段）；OFFLINE 目标保留 offline_at；回滚动作固化新版本 |
| 令牌安全 | 无连字符 32 位十六进制；格式/不存在/过期/文章删除统一 404 不泄露有效性 |
| fail-fast 修复 | 省略 TTL 参数不再 NPE，回落默认 24h |

```bash
cd java-admin-framework
mvn -o -pl scaffold-cms -am test -Dtest='CmsCategoryServiceChainTest,CmsArticleVersionServiceChainTest,CmsPreviewTokenServiceChainTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 18, Failures: 0, Errors: 0
mvn -o test          # 预期 1455 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`SqlWriters` 条件 `toString` 仅渲染占位符 `?`，静态桩无法按参数值路由；
回滚固化新版本依赖内容差异（与最新版本同内容时被 sameContent 去重跳过）。cms 模块
主链路至此收口（规则层/树/状态校验/浏览计数口径/文章 CRUD/版本/预览令牌/删除守卫）。

---

### 3.6ey 代码生成主链路测试回归（TableSchemaService / CodeGenService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E15 批次——codegen 服务层此前无测试
（模板注入防护/类型映射已有专项）；沿用「纯单测 + mock(DSLContext)/mock(表结构服务)」
口径，模板渲染走真实实现（纯字符串拼装），零新增依赖。

**实现**：`TableSchemaServiceTest`（4 例）锁定 information_schema 原生查询——空白表名
不触库、表缺失返回 null、字段映射（tinyint(1)→Boolean、主键/可空/自增标志、驼峰字段、
表名推导类名）、业务表清单。`CodeGenServiceTest`（4 例）锁定守卫（404 表不存在 /
400 无字段）、预览清单（后端六层恒定 + 前端两文件受 withFrontend 控制、路径含模块
包段、功能名/作者缺省回落）、zip entry 与预览一一对应且内容一致、zip 文件名含裁剪表名。

**验收标准**：两个新测试类 8 例全过；后端累计 1463 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 生成清单契约 | 后端六层恒定；前端 `XxxView.vue` + `api/<module>.js` 由 withFrontend 控制 |
| 缺省回落 | 功能名→表注释→类名；作者→配置默认值 |
| 打包一致性 | zip entry 路径与预览文件一一对应、内容字节一致（Zip Slip 由 GenOption 构造期拦截） |
| 元信息映射 | tinyint(1)→Boolean；主键/可空/自增标志；驼峰字段；表名推导类名 |
| 查询守卫 | 空白表名不触库；表缺失（注释查询空）返回 null 交上层转 404 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-codegen -am test -Dtest='TableSchemaServiceTest,CodeGenServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 8, Failures: 0, Errors: 0
mvn -o test          # 预期 1463 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：原生查询桩按 SQL 特征路由、varargs binds 用 `any(Object[].class)` 通配；
字段元信息经 `forEach(Consumer)` 逐行消费（非 `fetch(mapper)`），桩须对应方法；
行数据用真实 `Record`（Map 构造）而非 mock。codegen 服务层至此收口。

---

### 3.6ez 流程实例治理与审批门户测试回归（WorkflowInstanceAdminService / ApprovalPortalService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E16 批次——workflow 模块此前无服务级测试的
管理员实例治理面与审批门户编排层；沿用「纯单测 + mockStatic(SqlWriters) + 端口 mock」
口径，零新增依赖。

**实现**：`WorkflowInstanceAdminServiceChainTest`（7 例）锁定治理写操作守卫链（404/
409/400 分层）、重新指派逐任务改派 + 扩展表回写 + REASSIGN 审计、事务提交后推送
（事务内不推送、afterCommit 后推送——回滚不误推）、挂起/恢复幂等拒绝与审计、跨版本
迁移守卫与回写/审计。`ApprovalPortalServiceTest`（3 例）锁定 PUBLISHED 过滤、四口径
统计聚合、直通委托。

**验收标准**：两个新测试类 10 例全过；后端累计 1473 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 管理员面守卫 | 404（不存在）/ 409（已结束、状态冲突）/ 400（目标非法）分层拒绝 |
| 审计留痕 | REASSIGN/SUSPEND/RESUME/MIGRATE 统一落 wf_approval_record，零新表 |
| 推送事务性 | 待办提醒在事务提交后触发（无事务即时推送），回滚不误推 |
| 幂等治理 | 已挂起拒绝再挂起、未挂起拒绝恢复（显式 409 而非静默成功） |
| 门户口径 | 可发起仅 PUBLISHED；统计四计数器与列表同源 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest='WorkflowInstanceAdminServiceChainTest,ApprovalPortalServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 10, Failures: 0, Errors: 0
mvn -o test          # 预期 1473 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`SqlStatement.set/where` 存在重载歧义，泛型 matcher 须显式类型化；事务推送
测试用 `TransactionSynchronizationManager` 真实状态切换（init/clear）而非 mock static；
审计唯一后缀 = 毫秒时间戳 + 进程内序号 + 短随机段（同实例同毫秒多任务不撞唯一键）。
workflow 模块服务级覆盖至此收口。

---

### 3.6fa 实时推送主链路测试回归（RealtimePushService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E17 批次——scaffold-realtime 的
RealtimePushService（业务事件 → RealtimeMessage JSON → Envelope 信封 →
GatewayNode.deliver/broadcast 下行编排）此前无测试；沿用「纯单测 + Mockito 端口 mock」
口径，零新增依赖。

**实现**：`RealtimePushServiceChainTest`（9 例）锁定降级与计数契约：网关未启用
（`ObjectProvider.getIfAvailable` 返回 null）时定向/广播一律返回 0 且不触达投递；
序列化失败（ObjectMapper 抛 JsonProcessingException）放弃推送且连网关查找都不发起；
定向推送命中 DELIVERED 计 1 并断言 Envelope 构造（key=String.valueOf(userId)、
type=DATA、seq=SEQ_UNASSIGNED、traceId 空串、payload JSON 含消息类型与负载）；非
DELIVERED（NOT_LOCAL / SESSION_CLOSED）不计；批量混合结果仅统计 DELIVERED 且逐用户
key 顺序正确，空集合计 0；广播仅单次调用 GatewayNode.broadcast、key="broadcast"、
按连接计数。

**验收标准**：新测试类 9 例全过；后端累计 1482 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 网关未启用降级 | sendToUser / broadcast 返回 0，不触达 deliver/broadcast |
| 序列化失败放弃 | 返回 0 且 getIfAvailable 不被调用（先序列化后寻路，失败不虚增计数） |
| 定向信封契约 | key=String.valueOf(userId)、DATA、SEQ_UNASSIGNED、traceId 空串、payload 含 "type" |
| 触达计数口径 | 仅 DeliverStatus.DELIVERED 计入；NOT_LOCAL/SESSION_CLOSED/DROPPED_OLDEST 均不计 |
| 批量/广播扇出 | 批量逐用户 deliver 且 key 顺序正确；广播单次 broadcast、key="broadcast"、按连接计数 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-realtime -am test -Dtest='RealtimePushServiceChainTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 9, Failures: 0, Errors: 0
mvn -o test          # 预期 1482 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`GatewayNode` 为 final 类，Mockito 5（inline mock maker 默认）可直接 mock，
无需 mockito-inline；`ObjectMapper.writeValueAsBytes` 声明受检异常
`JsonProcessingException`，对应 mock 桩所在测试方法须声明 throws；该异常构造器为
protected，用匿名子类实例化。序列化先行于网关查找是本服务的核心顺序契约——测试以
`verify(provider, never()).getIfAvailable()` 锁定。

---

### 3.6fb 导入中心运行时测试回归（ImportCenterService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E18 批次——system 模块导入中心运行时
ImportCenterService（模板注册/查找、格式识别 → 解析 → 表头校验 → 逐行校验/导入，
单段/多段双模式）此前无任何测试。测试用真实格式编解码（CSV 字节 + `XlsxDataExporter`
构造的工作簿）而非 mock 解析器，锁定「导出 → 编辑 → 回导」闭环。

**实现**：`ImportCenterServiceTest`（15 例）锁定模板契约与守卫（tasks() 透出、未知
编码 404、非法后缀/空内容/表头列数/表头列名/超行数 400 且零落库）、逐行独立语义
（校验失败不触达 importRow、多字段错误「；」连接、RuntimeException 转「导入失败：」
前缀不中断、BusinessException 原文透传、FailedRow 保留原始值与来源段名）、dryRun
只校验不落库、全空行跳过不计入、错误明细上限与真实失败计数分离、多段 CSV 拒收、
工作表名忽略大小写匹配与逐段统计。

**测试驱动的缺陷修复**：`importMultiSegment` 原按段顺序「落库一段再检查下一段」，
后续段缺失工作表/表头不符时前段已落库（半截导入），与 Javadoc「缺失工作表或表头不符
即整体拒绝」矛盾。修复为先预检全部段（`resolved` 映射：存在性 + 表头校验）再统一
逐段落库；新增 2 例锁定拒绝后零落库。

**验收标准**：新测试类 15 例全过；后端累计 1497 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 上传守卫 | 后缀/空内容/表头（列数+列名，定位到第 N 列）/行数上限 400，守卫期零落库 |
| 逐行独立 | 校验失败不落库；落库异常转行错误（BusinessException 原文、RuntimeException 加前缀）不中断 |
| dryRun 语义 | 只调 validate 不调 importRow；successCount = 校验通过行数 |
| 统计口径 | 全空行不计入；failureCount 真实值与 errors/failedRows 上限（maxErrors）分离 |
| 多段整体拒绝 | 缺失工作表/表头不符在**任何落库前**拒绝（预检全部段）；段统计与段定义同序 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='ImportCenterServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 15, Failures: 0, Errors: 0
mvn -o test          # 预期 1497 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：多段导入逐行独立落库（无整体事务），「整体拒绝」仅覆盖守卫类异常
（缺段/表头不符/超行数）；逐行业务异常仍按逐行独立语义计入失败明细。多段用例以
`XlsxDataExporter.exportWorkbook` 构造真实工作簿（工作表名可用大小写变体验证
`TreeMap(String.CASE_INSENSITIVE_ORDER)` 匹配），失败报告行（FailedRow.segment）
记录的是**段定义名**而非上传文件中的大小写变体。

---

### 3.6fc 公告服务主链路测试回归（AnnouncementService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E19 批次——system 模块公告服务
AnnouncementService（DRAFT → PUBLISHED → OFFLINE 状态机：发布/编辑/定时生效/下线/
置顶/关键词检索/到期自动下线）此前无服务级测试；沿用「mockStatic(SqlWriters) +
DSLContext 深桩」既有口径，零新增依赖。

**实现**：`AnnouncementServiceTest`（16 例）锁定状态机守卫（已发布编辑/重复发布/
非已发布下线 409）、创建语义（初始 DRAFT、标题 trim、isTop 归一、发布人来自安全
上下文）、三入口统一的有效期校验（截止必须晚于生效，400 且零写库）、编辑覆盖语义
（null 字段不进入更新对象、publishAt/expireAt 无条件覆盖）、发布编排（orKeep 保留
原值、offlineAt 显式置空走 updateByIdWithNulls、受众快照 audienceCount=活跃用户数、
发布人刷新）、下线/置顶/逻辑删除、浏览计数 +1 与 effective 可见性映射（已发布且在
有效期内/已过期/草稿）、分页与排序白名单透传、offlineExpired 自动下线链路。

**验收标准**：新测试类 16 例全过；后端累计 1513 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 状态机守卫 | PUBLISHED 编辑 409 / 重复发布 409 / 非 PUBLISHED 下线 409 |
| 有效期校验 | create/update/publish 三入口统一 400「截止必须晚于生效」且零写库 |
| 编辑覆盖语义 | null 字段不进入更新对象（NOT_NULL 策略不清空）；publishAt/expireAt 无条件覆盖 |
| 发布编排 | orKeep 保留原值、offlineAt 显式置空（updateByIdWithNulls + Set.of("offline_at")）、受众快照=活跃用户数 |
| 可见性口径 | effective = PUBLISHED 且 publish_at 到点且 expire_at 未过；get 浏览计数 +1 不阻断 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='AnnouncementServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 16, Failures: 0, Errors: 0
mvn -o test          # 预期 1513 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`SysAnnouncement` 多字段带 DO 默认值（isTop/viewCount 等 = 0），更新对象
「null = 未设置」断言以 DO 默认值为基线；`SqlWriters.page` 排序参数为
`OrderField<?>...` varargs，静态桩用 `any(OrderField[].class)`；`Condition` 渲染仅含
`?` 占位符，onlyValid 窗口条件无法按值断言（以分支可执行性覆盖）；浏览计数走
DSLContext 深桩链（update→set→where→execute）无需显式 stub。

---

### 3.6fd 工作流设计主链路测试回归（WorkflowDesignService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E20 批次——workflow 模块自定义工作流设计
服务 WorkflowDesignService（草稿 → 发布 → 取消发布 → 再编辑全生命周期、BPMN 编译
部署、发起变量构建）此前仅并发同 key 冲突路径有测试（KeyConflictTest，本批不重复）；
沿用「mockStatic(SqlWriters) + 端口 mock」口径，发布用例走真实 BPMN 编译，零新增依赖。

**实现**：`WorkflowDesignServiceChainTest`（15 例）锁定草稿骨架默认值与幂等创建、
状态机守卫（仅草稿可编辑/仅已发布可取消/不存在 404）、删除墓碑 key 改名（含 128
列宽截断）、发布链路（validateConfig 逐审批节点预检 → 真实 BPMN 编译 → 引擎部署 →
版本递增与部署元数据/发布人回写；损坏节点 JSON 400 且不触达部署）、发起变量构建
（表单合并、APPROVAL 注入 assignees/threshold/rejected、CC 仅 assignees、其余类型
跳过、空受让人 400、ANY/ALL/RATIO 三种阈值口径）。

**验收标准**：新测试类 15 例全过；后端累计 1528 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 幂等创建 | 查重命中未删除行返回既有设计；骨架 DRAFT/version 0/空节点边 JSON |
| 状态机守卫 | 已发布保存 400 / 草稿取消发布 400 / 不存在 404 |
| 墓碑删除 | key 加 `_del_<id>` 后缀释放唯一键；超长截断 ≤128；改名后逻辑删除 |
| 发布链路 | validateConfig 预检 → 真实 BPMN 编译 → deploy 回写 deploymentId/defId；version null→1 |
| 发起变量 | APPROVAL: assignees(字符串化)/threshold(ANY=1, ALL=n, RATIO=ceil(n×比例))/rejected=false；CC 仅 assignees；空受让人 400 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-workflow -am test -Dtest='WorkflowDesignServiceChainTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 15, Failures: 0, Errors: 0
mvn -o test          # 预期 1528 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：`argThat` 匹配器匹配其它调用时会收到 null 入参，lambda 须 null 安全；静态
mock `SqlWriters.updateById` 的泛型 T 无法推断，捕获须用类型化 ArgumentCaptor；发布
用例经真实 `BpmnWorkflowBuilder`（含 `WorkflowDesignValidator.validate`），节点图须为
START→APPROVAL→END 连通最小图，否则编译预检拒绝。

---

### 3.6fe 通知聚合摘要服务测试回归（NotificationDigestService）

**背景**：TEST-COVERAGE-PLAN 目标线预研 E21 批次——system 模块 V45 聚合中心
NotificationDigestService（发送挂点预检 shouldDigest、合并写入 enqueue、定时兜底
findDue、摘要消息构造 buildDigestMessage、一次性投递 delete）此前仅规则层有测试；
沿用「mockStatic(SqlWriters) + 端口 mock + 真实 ObjectMapper」口径，零新增依赖。

**实现**：`NotificationDigestServiceTest`（16 例）锁定预检矩阵（开关/类型白名单/
IN_APP·WEBSOCKET 广播不聚合/WEBHOOK 不聚合/EMAIL·SMS 有目标可聚合）、合并写入
（新行插入默认值、现存行 item_count 全量累加 + items_json 追加 + last_at 前推、
达阈值随结果刷新、maxItems 保留最近条目、空条目只计数、接收人保序去重）、EMAIL/SMS
「全映射才聚合」（外部地址整体放弃且零写库、地址大小写归一）、findDue 透传、
buildDigestMessage 渠道差异化构造（IN_APP receiverIds、EMAIL/SMS 地址现查 sys_user、
缺失防御 null、损坏 items_json 容错）、delete 物理删除。

**验收标准**：新测试类 16 例全过；后端累计 1544 例、前端 165 例、门禁 --strict 全绿。

| 契约 | 覆盖点 |
|---|---|
| 预检矩阵 | 开关/白名单/广播/WEBHOOK 不聚合；IN_APP 定向、EMAIL·SMS 有目标可聚合 |
| 合并写入 | item_count 全量累加；items_json 保留最近 maxItems 条；达 threshold 随结果刷新 |
| 全映射才聚合 | 任一地址无对应用户即整体放弃、零写库（防部分投递丢消息） |
| 摘要构造 | 模板渲染 count/items（…共N条 补偿）；EMAIL/SMS 地址投递时现查；缺失/防御 null |
| 一次性投递 | delete 物理删除；聚合行是待投递缓冲而非档案 |

```bash
cd java-admin-framework
mvn -o -pl scaffold-system -am test -Dtest='NotificationDigestServiceTest' -Dsurefire.failIfNoSpecifiedTests=false
# 预期 Tests run: 16, Failures: 0, Errors: 0
mvn -o test          # 预期 1544 例全过，BUILD SUCCESS
python3 scripts/check-all.py --strict   # 预期 EXIT=0
```

**注意**：「查现存 → 更新」非原子（并发同用户可能丢一次计数），唯一键
`uk_user_channel_type` 仅兜底插入并发——文档化已接受范式，测试不覆盖竞态；EMAIL
地址匹配键为 `trim().toLowerCase()`（mock 偏好服务映射须用小写键）；摘要行无论投递
成功/跳过/失败均由调用方删除，审计走 M12 发送记录。

---

## 3.7 组件库（已移除）

`@acme/admin-ui` 组件库（`pc-admin-ui/` 独立包）与 i18n 引擎已移除。所有视图组件由主应用
`pc-admin-vue3-vite/src/components/` 直接提供（如 `BaseChart.vue`），文案统一内联中文，
不再有 `file:` 依赖、Vite alias、CI ui-lib job 或 `lang` 请求参数。相关验证以主应用
`npm test` / `npm run build` 为准（见 §2）。

---

## 4. 兼容性保证

- **对外接口**：所有优化均未新增/删除/重命名 HTTP 端点与请求/响应字段；`authorizeNavigation` 为内部抽取，不改变守卫行为。
- **配置**：新增 `auth.captcha.max-pending` 有默认值，不配置时行为与优化前一致。
- **方法签名**：`CaptchaService.generate/verify/pendingCount` 签名不变；仅将 `generate` 标记为 `synchronized`（线程安全增强，调用方无感）。
- **第三轮优化**：`CursorCodec` / `IdempotencyRules` / 前端 `result.js` 三轮均为**纯测试新增**，未改动任何生产代码，行为与接口 100% 不变。
- **组件库（V1.2 方向 A，已移除）**：该轮曾以独立包形式提供 9 个组件；后续已整体移除，组件由主应用 `src/components/` 直接提供（详见 §3.7）。

---

## 5. 历史可追溯性

- 本轮所有修复与优化按功能模块拆分为独立提交，提交信息采用 `fix|test|refactor|docs(模块): 中文摘要` 格式。
- 每个提交附带多行 body 说明具体改动点，可用 `git log --format='%h %s%n%b'` 查看完整脉络。
- 建议按 `git log --oneline` 的提交序列逐批回滚定位问题（每个提交均可独立 `git show` 审阅）。
