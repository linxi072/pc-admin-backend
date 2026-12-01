package com.acme.scaffold.workflow.definition.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.DynamicMapper;
import com.acme.scaffold.mybatis.dsl.DynamicStatement;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowNodeView;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 审批节点受让人解析回归：五种受让人类型的解析分支、发起人主管推导与发布期配置校验。
 *
 * <p>桩策略：Mockito 打桩 {@link DynamicMapper}，按渲染后的 SQL 目标表路由返回罐头数据；
 * 真实的 DSL 渲染/绑定/Record 转换链路全程参与，仅替换 MyBatis 执行末端。
 */
class AssigneeResolverTest {

    /** 按库表路由的 Fake 数据源：roleIds 角色码→角色ID；usersByRole/usersByOrg 多对多成员；primaryOrg 发起人主部门；existingOrgs 存在的部门ID；deletedUsers 已删除用户ID。 */
    private static AssigneeResolver resolver(Map<String, Long> roleIds,
            Map<Long, List<Long>> usersByRole, Map<Long, List<Long>> usersByOrg,
            Map<Long, Long> primaryOrg, java.util.Set<Long> existingOrgs,
            java.util.Set<Long> deletedUsers) {
        DynamicMapper mapper = mock(DynamicMapper.class);
        when(mapper.select(any(DynamicStatement.class))).thenAnswer(inv -> {
            DynamicStatement statement = inv.getArgument(0);
            String sql = statement.getSql().toLowerCase(Locale.ROOT);
            List<Object> binds = statement.getBinds();
            if (sql.contains("from sys_user_org") && sql.contains("is_primary")) {
                Long orgId = primaryOrg.get(((Number) binds.get(0)).longValue());
                return orgId == null ? List.of() : List.of(Map.of("org_id", orgId));
            }
            // 注意：org+role 组合查询的外层表是 sys_user_role（含 sys_user_org 子查询），须先于 sys_user_org 判断
            if (sql.contains("from sys_user_role")) {
                return rows(usersByRole.get(((Number) binds.get(0)).longValue()), "user_id");
            }
            if (sql.contains("from sys_user_org")) {
                return rows(usersByOrg.get(((Number) binds.get(0)).longValue()), "user_id");
            }
            if (sql.contains("from sys_user")) {
                // USER 分支有效性过滤查询：WHERE id IN (...) AND deleted = 0
                // binds 末位是 deleted=0，跳过；返回请求 ID 中未删除的用户
                java.util.Set<Long> requested = new java.util.LinkedHashSet<>();
                for (Object b : binds) {
                    if (b instanceof Number n && n.longValue() != 0L) {
                        requested.add(n.longValue());
                    }
                }
                return requested.stream()
                        .filter(id -> !deletedUsers.contains(id))
                        .map(id -> Map.<String, Object>of("id", id))
                        .toList();
            }
            if (sql.contains("from sys_role")) {
                Long roleId = roleIds.get(String.valueOf(binds.get(0)));
                return roleId == null ? List.of() : List.of(Map.of("id", roleId));
            }
            if (sql.contains("from sys_org")) {
                long orgId = ((Number) binds.get(0)).longValue();
                return existingOrgs.contains(orgId) ? List.of(Map.of("id", orgId)) : List.of();
            }
            throw new IllegalStateException("未预期的 SQL: " + sql);
        });
        return new AssigneeResolver(new DSLContext(mapper));
    }

    private static AssigneeResolver resolver(Map<String, Long> roleIds,
            Map<Long, List<Long>> usersByRole, Map<Long, List<Long>> usersByOrg,
            Map<Long, Long> primaryOrg, java.util.Set<Long> existingOrgs) {
        return resolver(roleIds, usersByRole, usersByOrg, primaryOrg, existingOrgs, java.util.Set.of());
    }

    private static AssigneeResolver resolver(Map<String, Long> roleIds,
            Map<Long, List<Long>> usersByRole, Map<Long, List<Long>> usersByOrg,
            Map<Long, Long> primaryOrg) {
        return resolver(roleIds, usersByRole, usersByOrg, primaryOrg, java.util.Set.of(),
                java.util.Set.of());
    }

    private static List<Map<String, Object>> rows(List<Long> ids, String key) {
        if (ids == null) {
            return List.of();
        }
        return ids.stream().map(id -> Map.<String, Object>of(key, id)).toList();
    }

    private static WorkflowNodeView node(String assigneeType, String expression) {
        return new WorkflowNodeView("n1", null, "审批节点", null, null,
                assigneeType, expression, null, null, null, null, null, null, null);
    }

    private static final Map<Long, Long> NO_PRIMARY_ORG = Map.of();

    // ---------------------------------------------------------------- resolve

    @Test
    void userTypeShouldParseCommaSeparatedIdsAndTrimBlanks() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        assertEquals(List.of(101L, 102L, 103L), resolver.resolve(node("USER", " 101 , 102 ,103 "), 7L, null));
        assertEquals(List.of(101L, 103L), resolver.resolve(node("USER", "101,,103"), 7L, null),
                "空片段跳过，不产生 0/垃圾 ID");
    }

    @Test
    void userTypeShouldFilterDeletedUsersKeepingExpressionOrder() {
        // 已删除用户（如 102）不得成为审批受让人，且有效用户保持表达式顺序
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG,
                java.util.Set.of(), java.util.Set.of(102L));
        assertEquals(List.of(101L, 103L), resolver.resolve(node("USER", "101,102,103"), 7L, null));
        assertEquals(List.of(103L, 101L), resolver.resolve(node("USER", "103,102,101"), 7L, null),
                "过滤后仍按表达式顺序输出");
    }

    @Test
    void userTypeAllDeletedShouldYieldEmptyListForStartGuard() {
        // 全部受让人已删除 → 空列表交由发起入口「受让人为空」拦截，而非指派已注销账号
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG,
                java.util.Set.of(), java.util.Set.of(201L, 202L));
        assertEquals(List.of(), resolver.resolve(node("USER", "201,202"), 7L, null));
    }

    @Test
    void missingAssigneeTypeShouldDefaultToUser() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        assertEquals(List.of(42L), resolver.resolve(node(null, "42"), 7L, null),
                "assigneeType 为 null 时按 USER 解析");
    }

    @Test
    void blankUserExpressionShouldYieldEmptyList() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        assertEquals(List.of(), resolver.resolve(node("USER", "  "), 7L, null));
        assertEquals(List.of(), resolver.resolve(node("USER", null), 7L, null));
    }

    @Test
    void initiatorTypeShouldReturnStarterUserId() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        assertEquals(List.of(7L), resolver.resolve(node("INITIATOR", null), 7L, 3L));
        assertEquals(List.of(7L), resolver.resolve(node("initiator", null), 7L, 3L),
                "assigneeType 大小写不敏感");
    }

    @Test
    void roleTypeShouldResolveUsersByRole() {
        AssigneeResolver resolver = resolver(Map.of("APPROVER", 5L), Map.of(5L, List.of(11L, 12L)),
                Map.of(), NO_PRIMARY_ORG);
        assertEquals(List.of(11L, 12L), resolver.resolve(node("ROLE", "APPROVER"), 7L, null));
    }

    @Test
    void roleTypeWithBlankExpressionShouldFailFast() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.resolve(node("ROLE", "  "), 7L, null));
        assertTrue(ex.getMessage().contains("需指定角色码"));
    }

    @Test
    void roleTypeWithUnknownRoleShouldFail() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.resolve(node("ROLE", "GHOST"), 7L, null));
        assertTrue(ex.getMessage().contains("角色不存在: GHOST"));
    }

    @Test
    void orgTypeShouldResolveUsersByOrg() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(10L, List.of(21L, 22L)),
                NO_PRIMARY_ORG);
        assertEquals(List.of(21L, 22L), resolver.resolve(node("ORG", "10"), 7L, null));
    }

    @Test
    void orgTypeWithNonNumericExpressionShouldThrowNumberFormatExceptionInResolve() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        // resolve 路径不吞 NumberFormatException（发布期由 validateConfig 拦截为业务异常）
        assertThrows(NumberFormatException.class,
                () -> resolver.resolve(node("ORG", "abc"), 7L, null));
    }

    @Test
    void initiatorManagerShouldResolveManagersInStarterPrimaryOrg() {
        AssigneeResolver resolver = resolver(Map.of("MANAGER", 9L), Map.of(9L, List.of(31L)),
                Map.of(), Map.of(7L, 10L));
        assertEquals(List.of(31L), resolver.resolve(node("INITIATOR_MANAGER", null), 7L, null));
    }

    @Test
    void initiatorManagerWithoutPrimaryOrgShouldFailNotFound() {
        AssigneeResolver resolver = resolver(Map.of("MANAGER", 9L), Map.of(), Map.of(), NO_PRIMARY_ORG);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.resolve(node("INITIATOR_MANAGER", null), 7L, null));
        assertTrue(ex.getMessage().contains("发起人所在主部门未知"));
    }

    @Test
    void initiatorManagerWithoutManagerRoleShouldFailValidation() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), Map.of(7L, 10L));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.resolve(node("INITIATOR_MANAGER", null), 7L, null));
        assertTrue(ex.getMessage().contains("未配置主管角色(MANAGER)"));
    }

    // ---------------------------------------------------------------- validateConfig

    @Test
    void validateConfigShouldRejectBlankRoleExpression() {
        AssigneeResolver resolver = resolver(Map.of("APPROVER", 5L), Map.of(), Map.of(), NO_PRIMARY_ORG);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.validateConfig(node("ROLE", " ")));
        assertTrue(ex.getMessage().contains("ROLE 受让人需指定角色码"));
        assertTrue(ex.getMessage().contains("审批节点"), "错误消息须可定位到节点");
    }

    @Test
    void validateConfigShouldRejectUnknownRole() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.validateConfig(node("ROLE", "GHOST")));
        assertTrue(ex.getMessage().contains("引用的角色不存在: GHOST"));
    }

    @Test
    void validateConfigShouldPassKnownRole() {
        AssigneeResolver resolver = resolver(Map.of("APPROVER", 5L), Map.of(), Map.of(), NO_PRIMARY_ORG);
        resolver.validateConfig(node("ROLE", "APPROVER"));
        resolver.validateConfig(node("role", "APPROVER"));
    }

    @Test
    void validateConfigShouldRejectBlankOrgExpression() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.validateConfig(node("ORG", "")));
        assertTrue(ex.getMessage().contains("ORG 受让人需指定部门ID"));
    }

    @Test
    void validateConfigShouldRejectNonNumericOrgId() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.validateConfig(node("ORG", "abc")));
        assertTrue(ex.getMessage().contains("部门ID非法"));
    }

    @Test
    void validateConfigShouldRejectUnknownOrg() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.validateConfig(node("ORG", "9999")));
        assertTrue(ex.getMessage().contains("引用的部门不存在: 9999"));
    }

    @Test
    void validateConfigShouldPassExistingOrg() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG,
                java.util.Set.of(9999L));
        resolver.validateConfig(node("ORG", "9999"));
    }

    @Test
    void validateConfigShouldRejectBlankUserExpression() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.validateConfig(node("USER", "")));
        assertTrue(ex.getMessage().contains("USER 受让人需指定用户ID"));
    }

    @Test
    void validateConfigShouldRejectNonNumericUserPart() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resolver.validateConfig(node("USER", "1,abc,3")));
        assertTrue(ex.getMessage().contains("用户ID非法"));
    }

    @Test
    void validateConfigShouldPassNumericUserListWithBlanks() {
        AssigneeResolver resolver = resolver(Map.of(), Map.of(), Map.of(), NO_PRIMARY_ORG);
        resolver.validateConfig(node("USER", "1, 2 ,"));
    }

    @Test
    void validateConfigShouldSkipRuntimeDerivedTypesWithoutDbAccess() {
        DynamicMapper mapper = mock(DynamicMapper.class);
        AssigneeResolver resolver = new AssigneeResolver(new DSLContext(mapper));
        resolver.validateConfig(node("INITIATOR", null));
        resolver.validateConfig(node("INITIATOR_MANAGER", null));
        resolver.validateConfig(node(null, "5"));
        verifyNoInteractions(mapper);
    }
}
