package com.acme.scaffold.workflow.definition.adapter;

import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowNodeView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 审批节点受让人解析：支持按人员(USER)、角色(ROLE)、部门(ORG)、发起人(INITIATOR)、发起人主管(INITIATOR_MANAGER)解析。
 * 基于多对多关联表（sys_user_role / sys_user_org）解析，支持用户多角色、多部门归属；
 * 各分支统一过滤已删除用户（deleted=0），避免已注销账号成为审批受让人。
 */
@Component
@RequiredArgsConstructor
public class AssigneeResolver {
    private static final SqlTables.TableRef SYS_ORG = SqlTables.SYS_ORG;

    private static final SqlTables.TableRef USER_ROLE = SqlTables.SYS_USER_ROLE;
    private static final SqlTables.TableRef USER_ORG = SqlTables.SYS_USER_ORG;
    private static final SqlTables.TableRef USER = SqlTables.SYS_USER;

    /** 主管角色码，用于 INITIATOR_MANAGER 解析（可按实际部署调整）。 */
    private static final String MANAGER_ROLE_CODE = "MANAGER";

    private static final SqlTables.TableRef ROLE = SqlTables.SYS_ROLE;

    private final DSLContext dsl;

    public List<Long> resolve(WorkflowNodeView node, Long starterUserId, Long starterOrgId) {
        String type = node.assigneeType() == null ? "USER" : node.assigneeType().toUpperCase(Locale.ROOT);
        return switch (type) {
            case "ROLE" -> resolveByRole(orDefault(node.assigneeExpression(), ""));
            case "ORG" -> resolveByOrg(orDefault(node.assigneeExpression(), ""));
            case "INITIATOR" -> List.of(starterUserId);
            case "INITIATOR_MANAGER" -> resolveManager(starterUserId);
            default -> resolveByUserIds(orDefault(node.assigneeExpression(), ""));
        };
    }

    /**
     * 角色码 → 角色行条件，并经 {@link SqlWriters#withTenant} 租户装饰。
     *
     * <p>历史缺陷：受让人解析全链路为裸 select 直查租户隔离表（sys_role/sys_org/sys_user/
     * sys_user_role/sys_user_org）且无装饰——强隔离开启时租户 A 的流程可按相同 role_code/
     * org_id/用户 ID 解析到租户 B 的审批人（跨租户受让人泄露）。统一由本方法等「已装饰」
     * 条件产出点修复，测试与查询体共用。</p>
     */
    static Condition roleByCodeCondition(String code) {
        return SqlWriters.withTenant(ROLE, ROLE.field("role_code", String.class).eq(code));
    }

    /** 部门存在性条件（id + 租户装饰）。 */
    static Condition orgExistsCondition(long orgId) {
        return SqlWriters.withTenant(SYS_ORG, SYS_ORG.field("id", Long.class).eq(orgId));
    }

    /** 活跃（未删除）用户条件（deleted=0 + 租户装饰），供活跃用户子查询与 USER 直查共用。 */
    static Condition activeUserCondition() {
        return SqlWriters.withTenant(USER,
                com.acme.scaffold.mybatis.dsl.DSL.and(
                        USER.field("deleted", Integer.class).eq(0)));
    }

    /**
     * 发布时配置校验：校验节点受让人是否可解析（不依赖具体发起人）。
     * 仅对 ROLE（角色码必须存在）、ORG（部门必须存在）做存在性校验；
     * USER / INITIATOR / INITIATOR_MANAGER 依赖运行时发起人，其最终非空由 {@code buildStartVariables} 在发起时拦截。
     */
    public void validateConfig(WorkflowNodeView node) {
        String type = node.assigneeType() == null ? "USER" : node.assigneeType().toUpperCase(Locale.ROOT);
        switch (type) {
            case "ROLE" -> {
                String code = orDefault(node.assigneeExpression(), "");
                if (code.isBlank()) {
                    throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                            "审批节点 " + nodeDesc(node) + " 的 ROLE 受让人需指定角色码");
                }
                Long roleId = dsl.select(ROLE.field("id", Long.class))
                        .from(ROLE.table())
                        .where(roleByCodeCondition(code))
                        .fetchOne(0, Long.class);
                if (roleId == null) {
                    throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                            "审批节点 " + nodeDesc(node) + " 引用的角色不存在: " + code);
                }
            }
            case "ORG" -> {
                String expr = orDefault(node.assigneeExpression(), "");
                if (expr.isBlank()) {
                    throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                            "审批节点 " + nodeDesc(node) + " 的 ORG 受让人需指定部门ID");
                }
                long orgId;
                try {
                    orgId = Long.parseLong(expr.trim());
                } catch (NumberFormatException e) {
                    throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                            "审批节点 " + nodeDesc(node) + " 的 ORG 受让人部门ID非法: " + expr);
                }
                Long exist = dsl.select(SYS_ORG.field("id", Long.class))
                        .from(SYS_ORG.table())
                        .where(orgExistsCondition(orgId))
                        .fetchOne(0, Long.class);
                if (exist == null) {
                    throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                            "审批节点 " + nodeDesc(node) + " 引用的部门不存在: " + orgId);
                }
            }
            case "USER" -> {
                // 逗号分隔的用户ID：格式在发布期校验，避免运行时才以 500 暴露 NumberFormatException
                String expr = orDefault(node.assigneeExpression(), "");
                if (expr.isBlank()) {
                    throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                            "审批节点 " + nodeDesc(node) + " 的 USER 受让人需指定用户ID（逗号分隔）");
                }
                for (String part : expr.split(",")) {
                    String t = part.trim();
                    if (!t.isEmpty() && !t.matches("\\d+")) {
                        throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                                "审批节点 " + nodeDesc(node) + " 的 USER 受让人用户ID非法: " + expr);
                    }
                }
            }
            default -> { /* INITIATOR / INITIATOR_MANAGER 由运行时发起人推导 */ }
        }
    }

    private static String nodeDesc(WorkflowNodeView node) {
        return node.name() != null ? node.name() : (node.id() == null ? "(未命名)" : node.id());
    }

    /**
     * 解析 USER 受让人（逗号分隔用户ID），并过滤已删除用户——与 ROLE/ORG 分支的
     * {@link #activeUserIds()} 口径一致：已注销账号被指派为审批人会造成无人办理的死任务。
     * 过滤后按表达式顺序保留有效用户；全部失效时返回空列表，由发起入口的
     * 「受让人为空」拦截兜底。
     */
    private List<Long> resolveByUserIds(String expr) {
        List<Long> ids = new ArrayList<>();
        if (expr.isBlank()) {
            return ids;
        }
        for (String part : expr.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                ids.add(Long.parseLong(t));
            }
        }
        if (ids.isEmpty()) {
            return ids;
        }
        Set<Long> active = new HashSet<>(dsl.select(USER.field("id", Long.class))
                .from(USER.table())
                .where(com.acme.scaffold.mybatis.dsl.DSL.and(
                        SqlWriters.withTenant(USER,
                                com.acme.scaffold.mybatis.dsl.DSL.and(
                                        USER.field("id", Long.class).in(ids),
                                        USER.field("deleted", Integer.class).eq(0)))))
                .fetch().map(r -> r.get(0, Long.class)));
        return ids.stream().filter(active::contains).toList();
    }

    private List<Long> resolveByRole(String roleCode) {
        if (roleCode.isBlank()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "ROLE 受让人需指定角色码");
        }
        Long roleId = dsl.select(ROLE.field("id", Long.class))
                .from(ROLE.table())
                .where(roleByCodeCondition(roleCode))
                .fetchOne(0, Long.class);
        if (roleId == null) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "角色不存在: " + roleCode);
        }
        return userIdsByRole(roleId);
    }

    private List<Long> resolveByOrg(String orgId) {
        if (orgId.isBlank()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "ORG 受让人需指定部门ID");
        }
        long org = Long.parseLong(orgId);
        return userIdsByOrg(org);
    }

    private List<Long> resolveManager(Long starterUserId) {
        Long orgId = primaryOrgOf(starterUserId);
        if (orgId == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "发起人所在主部门未知");
        }
        Long managerRoleId = dsl.select(ROLE.field("id", Long.class))
                .from(ROLE.table())
                .where(roleByCodeCondition(MANAGER_ROLE_CODE))
                .fetchOne(0, Long.class);
        if (managerRoleId == null) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "未配置主管角色(" + MANAGER_ROLE_CODE + ")");
        }
        return userIdsByRoleInOrg(managerRoleId, orgId);
    }

    private Long primaryOrgOf(Long userId) {
        return dsl.select(USER_ORG.field("org_id", Long.class))
                .from(USER_ORG.table())
                .where(com.acme.scaffold.mybatis.dsl.DSL.and(
                        SqlWriters.withTenant(USER_ORG,
                                com.acme.scaffold.mybatis.dsl.DSL.and(
                                        USER_ORG.field("user_id", Long.class).eq(userId),
                                        USER_ORG.field("is_primary", Integer.class).eq(1)))))
                .fetchOne(0, Long.class);
    }

    /** 取拥有指定角色的全部用户ID（关联表 sys_user_role，多对多）。 */
    private List<Long> userIdsByRole(Long roleId) {
        return dsl.select(USER_ROLE.field("user_id", Long.class))
                .from(USER_ROLE.table())
                .where(com.acme.scaffold.mybatis.dsl.DSL.and(
                        SqlWriters.withTenant(USER_ROLE,
                                USER_ROLE.field("role_id", Long.class).eq(roleId)),
                        USER_ROLE.field("user_id", Long.class).in(activeUserIds())))
                .fetch().map(r -> r.get(0, Long.class));
    }

    /** 取归属指定部门的全部用户ID（关联表 sys_user_org，多对多）。 */
    private List<Long> userIdsByOrg(Long orgId) {
        return dsl.select(USER_ORG.field("user_id", Long.class))
                .from(USER_ORG.table())
                .where(com.acme.scaffold.mybatis.dsl.DSL.and(
                        SqlWriters.withTenant(USER_ORG,
                                USER_ORG.field("org_id", Long.class).eq(orgId)),
                        USER_ORG.field("user_id", Long.class).in(activeUserIds())))
                .fetch().map(r -> r.get(0, Long.class));
    }

    /** 取某部门内拥有指定角色的用户ID（org + role 组合，多对多）。 */
    private List<Long> userIdsByRoleInOrg(Long roleId, Long orgId) {
        return dsl.select(USER_ROLE.field("user_id", Long.class))
                .from(USER_ROLE.table())
                .where(com.acme.scaffold.mybatis.dsl.DSL.and(
                        SqlWriters.withTenant(USER_ROLE,
                                USER_ROLE.field("role_id", Long.class).eq(roleId)),
                        USER_ROLE.field("user_id", Long.class).in(
                                dsl.select(USER_ORG.field("user_id", Long.class))
                                        .from(USER_ORG.table())
                                        .where(SqlWriters.withTenant(USER_ORG,
                                                USER_ORG.field("org_id", Long.class).eq(orgId)))),
                        USER_ROLE.field("user_id", Long.class).in(activeUserIds())))
                .fetch().map(r -> r.get(0, Long.class));
    }

    /** 活跃（未删除）用户ID子查询，过滤已注销账号。 */
    private com.acme.scaffold.mybatis.dsl.Select<com.acme.scaffold.mybatis.dsl.Record1<Long>> activeUserIds() {
        return dsl.select(USER.field("id", Long.class))
                .from(USER.table())
                .where(activeUserCondition());
    }

    private static String orDefault(String value, String def) {
        return (value == null || value.isBlank()) ? def : value;
    }
}
