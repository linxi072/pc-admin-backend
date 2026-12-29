# 使用方式

## 1. 环境
- JDK **17**（`java.version=17`、`maven.compiler.release=17`，CI 使用 Temurin 17）
- Maven 3.9+（离线环境可追加 `-o`，依赖预先缓存到本地仓库）
- 依赖：MySQL、Redis（均原生进程，无 Docker）

## 2. 构建 / 运行 / 门禁
```bash
# 设 JDK17（路径按本机调整）
export JAVA_HOME=/path/to/jdk-17

# 编译（从根聚合 pom；禁止 -f scaffold-admin/pom.xml 单独构建）
mvn -f pom.xml clean compile

# 单测（当前 7 个模块有单测，覆盖口径见 docs/TEST-COVERAGE-PLAN.md）
mvn -f pom.xml test

# 覆盖率报告（JaCoCo 探针 + 各模块 XML；CI coverage-gate 汇总校验阈值）
mvn -f pom.xml -Pcoverage verify

# 运行（唯一可部署模块）
java -jar scaffold-admin/target/scaffold-admin-1.1.0.jar

# 统一门禁入口（8 步硬性检查，全绿返回 EXIT=0）
python3 scripts/check-all.py
python3 scripts/check-all.py --only conventions,directory   # 只跑指定步骤
python3 scripts/check-all.py --skip-tests                   # 跳过脚本行为回归
python3 scripts/check-all.py --test-tmpdir /tmp             # 兼容参数：受限环境钉定临时目录
```

> 通过标准 = 静态门禁 `EXIT=0` + 后端 `mvn -Pcoverage verify` `BUILD SUCCESS` + 前端 lint/test/build 通过 + CI 聚合覆盖率达标。
> 后端 `*IT` 集成测试仍为空，当前测试主体是单元测试；覆盖率起点为 INSTRUCTION≥0.10 / BRANCH≥0.05，
> 后续按 `TEST-COVERAGE-PLAN.md` 分批收紧。

## 3. 门禁（提交前必过）
| 门禁 | 命令 | 通过标准 |
|---|---|---|
| 后端单测与构建 | `mvn -f pom.xml test` | BUILD SUCCESS，surefire 用例全绿 |
| 后端覆盖率 | `mvn -f pom.xml -Pcoverage verify` + CI `coverage-gate` | BUILD SUCCESS，JaCoCo 报告生成；聚合 INSTRUCTION≥0.10 / BRANCH≥0.05，弱模块告警 |
| 版本一致性 | `python3 scripts/check-version.py` | 退出码 0（V1–V5：根 POM 与 15 模块 parent、内部依赖、前端版本、CHANGELOG、文档 jar 引用） |
| 编码约定 | `python3 scripts/check-conventions.py` | 退出码 0（H1–H5：分层、依赖无环、数据类放置等） |
| 标识符命名 | `python3 scripts/check-naming.py` | 退出码 0（N1–N4：类型 / 常量 / 方法 / 字段） |
| 目录约定 | `python3 scripts/check-directory.py` | 退出码 0（15 模块白名单 / 启动类与配置归属 / 前端视图与路由 import / 文档死链 / 门禁脚本齐备） |
| 子域簇结构 | `python3 scripts/check-cluster-layout.py` | 退出码 0（D12：§4 子域簇表 ≡ 磁盘现状） |
| 菜单权限码一致性 | `python3 scripts/check-permission.py` | 退出码 0（P1：菜单权限码 − 豁免 ⊆ 接口权限码，规则见 `docs/NAMING.md` §6） |
| 前后端契约（硬性） | `python3 scripts/check-api-contract.py --strict` | `frontend_only` 为空且无重复注册时返回 0；扫描全部 `@RestController`（含 `*/api/`）、区分 HTTP method、解析路径常量与前端动态拼接 |
| Java 卫生（硬性） | `python3 scripts/check-java-hygiene.py` | 退出码 0（H10–H14：static SimpleDateFormat / printStackTrace / 类加载器与流未关闭 / 安全模块弱随机） |
| **统一入口** | `python3 scripts/check-all.py` | 一次编排上述 **8 步**，全部为硬性项，`EXIT=0` 方可合入 |

> 从根聚合 pom 用 `-pl <module> -am`，**禁止**直接 `-f scaffold-admin/pom.xml` 单独构建。
> 受限环境执行 Maven/Vitest 如遇子进程或临时目录权限错误，须在具备写权限的环境运行，勿把沙箱限制误判为项目失败。

## 4. 开发约定
- 分层：`controller → service → domain`（`scripts/check-conventions.py` H3 守护）；`scaffold-system` 按 §4 子域簇分层。
- 跨模块协作经 **Port（防腐层）**，特性模块不互相直连 Service。
- 数据写入统一走 `SqlWriters`，自动填充/逻辑删除/租户隔离不变；DDL 标识符须显式加引号保留 snake_case 小写。
- i18n：消息目录 `src/i18n/messages.js` 嵌套点分键，新子组须塞进父命名空间内部。
- 权限码：新 `@PreAuthorize` 端点由 `ApiResourceAutoSyncRunner` 自动登记，无需手工维护；格式与动作词见 `docs/NAMING.md` §6。

## 5. 新增模块
见 [模块职责](MODULES.md#新增模块步骤)。核心步骤：注册 root `<module>` 与 `scripts/gate_lib.py` 白名单/DAG →
建 `pom.xml`（正确 `parent` 与依赖）→ 遵循包根与分层 → 更新文档与门禁映射 → 跑静态门禁及 `mvn test`。
外部插件（不改主工程源码）的开发方式见 [扩展开发指南](EXTENDING.md)。

## 6. 前端对应
前端工程 `pc-admin-vue3-vite` 使用 Vue3 + Vite + Element Plus + Axios：
- 视图 `src/views/{system,workflow,monitor,oauth2,profile,report}/`
- API 客户端 `src/api/*.js`（经 `src/api/http.js` 统一拦截，自动携带租户/JWT、统一报错）
- 路由 `src/router/index.js`（菜单驱动侧边栏，未授权路由重定向 `/dashboard`）
- 前端门禁：`npm run lint` + `npm test`（Vitest）+ `npm run build`；静态扫描：`node ../java-admin-framework/scripts/check-sfc.mjs <file.vue> [...]`、`node ../java-admin-framework/scripts/i18n-leak-scan.mjs src`
- 当前前端单测位于 `src/api/__tests__/` 与 `src/utils/__tests__/`（实时策略、树工具、表单 Schema）。
- 新增后端端点时，前端须同步补：路由 + 静态文案 + 菜单种子（`db/init/dml.sql`）+ API 客户端函数。

## 7. 数据库初始化与参考件
- **唯一可执行初始化入口**：`scaffold-admin/src/main/resources/db/init/ddl.sql` + `dml.sql`，由 DBA 在全新库按顺序手工执行。
  运行时已移除 Flyway，**应用启动不执行任何 DDL**；执行顺序、存量库升级与字符集约束见
  [`db/init/README.md`](../scaffold-admin/src/main/resources/db/init/README.md)。
- **空库一次性执行**：脚本内含非幂等的 `CREATE TABLE` / `ALTER TABLE` / `CREATE INDEX`，重复执行会报表已存在；
  存量库升级须按 README 评估差异，不能把整份初始化脚本当迁移。
- **数据库变更同步**：新增表/列须同步登记 `scaffold-common` 的 `SqlTables.java` 与 `db/init/ddl.sql`；
  新增种子/权限码/菜单同步 `dml.sql`。已发布环境升级需由 DBA 评估后执行增量 SQL，并在变更记录中写明。
- **本次新增幂等唯一索引**：`sys_idempotency_record` 增加 `(tenant_id, idempotency_key, api_scope)` 唯一键；
  已部署环境按 [`db/upgrade/V1.1.0__idempotency_unique_key.sql`](../scaffold-admin/src/main/resources/db/upgrade/V1.1.0__idempotency_unique_key.sql)
  先做冲突预检、清理/归并重复历史行，再幂等创建唯一索引；全新空库无需执行该增量脚本。
