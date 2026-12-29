# 文档索引（java-admin-framework）

本目录是当前工程（**15 个 Maven 模块**）的统一文档入口。

## 核心文档（推荐先读）
- [通用系统基础框架设计说明书](FRAMEWORK-DESIGN.md) — 总体设计入口：架构分层与链路、基础能力、扩展机制、缺陷修复清单与 15 模块职责总表
- [架构说明](ARCHITECTURE.md) — 模块化单体总览、分层、关键技术决策、依赖 DAG、本次重构说明
- [模块职责](MODULES.md) — 15 个模块的单一职责、依赖方向与关键包
- [目录结构规范](DIRECTORY.md) — 后端 15 模块 / 前端 src 目录树、common 子包职责、system 子域分层骨架、落位决策树、禁止事项与门禁清单
- [命名规范](NAMING.md) — 标识符大小写约定（PascalCase 类型 / UPPER_SNAKE 常量 / camelCase 方法·字段），由 `scripts/check-naming.py` 静态守护，并接入 `check-all.py` 的 `naming` 步骤
- [若依约定对齐说明](RUOYI-ALIGNMENT.md) — 五维差异、已对齐项、保留差异、回归要点与兼容性风险
- [关键流程](KEY-FLOWS.md) — 认证授权 / OAuth2 / 数据权限 / 工作流 / 多租户 / 幂等 / 可观测性 / 代码生成
- [使用方式](USAGE.md) — 构建 / 运行 / 测试 / 门禁清单与 `check-all.py` 统一入口 / 开发约定 / 新增模块 / 前端对应 / 数据库初始化与参考件
- [演进路线图](ROADMAP.md) — V1.0.7 之后的新需求与扩展方向（四大方向 / Phase 0–4 / 候选模块 / 铁律衔接）
- [扩展开发指南](EXTENDING.md) — 进程内扩展点、外部插件 jar 清单、加载/卸载生命周期、可信边界与验证方式
- [代码审查与优化建议（2026-12）](CODE-REVIEW-2026-12.md) — 本轮缺陷、分批提交、遗留风险、优化优先级
- [功能通用性评估与待确认清单](FRAMEWORK-SCOPE-AUDIT.md) — 全部已实现功能与通用基础框架原则的符合性评估、偏离分类与影响范围（只读分析，不含处置建议）
- [测试覆盖重建计划](TEST-COVERAGE-PLAN.md) — 当前测试基线与后续覆盖率收紧路线

## 核对资料（历史口径，均标有「历史快照」说明）
- [上线就绪评估整改核对说明（V1.0.7）](LAUNCH-READINESS-REMEDIATION-V1.0.7.md) — V1.0.7 上线就绪评估的整改核对台账

> 当前权威事实以根 `pom.xml`、本目录核心文档与 `scaffold-admin/src/main/resources/db/init/`
> 的 `ddl.sql` / `dml.sql` 为准；历史评估与对齐台账仅作背景，不作为现行架构与接口契约依据。
> 后端与前端均保留并运行单元测试（口径见 [`TEST-COVERAGE-PLAN.md`](TEST-COVERAGE-PLAN.md)），
> CI 依次执行静态门禁、后端 `-Pcoverage verify`、前端 lint/test/build 与覆盖率门禁。
> **演进规划**以 [`ROADMAP.md`](ROADMAP.md) 为总纲，其中部分候选模块
> （plugin / ai / cms / im / approval）已落地，模块真实状态对照以 [`MODULES.md`](MODULES.md) 为准。
>
> 索引完整性（每份文档都已挂接、链接目标存在）由 `scripts/check-directory.py` 的 **D6** 守护；
> 新增文档后须同步补一行链接，否则目录门禁阻断。
