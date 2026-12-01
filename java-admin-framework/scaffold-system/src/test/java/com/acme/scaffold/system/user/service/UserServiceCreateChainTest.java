package com.acme.scaffold.system.user.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.event.EventPublisher;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.security.password.PasswordHistoryService;
import com.acme.scaffold.security.permission.ColumnPermissionResourceRegistry;
import com.acme.scaffold.security.token.service.TokenVersionService;
import com.acme.scaffold.system.org.domain.model.SysOrg;
import com.acme.scaffold.system.post.service.PostService;
import com.acme.scaffold.system.role.domain.model.SysRole;
import com.acme.scaffold.system.role.service.RoleColumnPermissionService;
import com.acme.scaffold.system.user.domain.CreateUserRequest;
import com.acme.scaffold.system.user.domain.model.SysUser;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 用户创建主链路回归（TEST-COVERAGE-PLAN 第二批 · system 优先项）：
 * 预校验顺序（用户名 → 角色部门绑定 → 密码策略 → 实体存在性 → 联系方式占用）、
 * 数据库唯一键兜底的 409 文案映射、创建成功后的密码落库形态与密码历史记录。
 */
class UserServiceCreateChainTest {

    private static final String VALID_PASSWORD = "Admin@2026";

    private DSLContext dsl;
    private PasswordEncoder passwordEncoder;
    private TokenVersionService tokenVersionService;
    private PasswordHistoryService passwordHistoryService;
    private PostService postService;
    private UserService service;

    @BeforeEach
    void setUp() {
        dsl = mock(DSLContext.class);
        passwordEncoder = mock(PasswordEncoder.class);
        tokenVersionService = mock(TokenVersionService.class);
        passwordHistoryService = mock(PasswordHistoryService.class);
        postService = mock(PostService.class);
        service = new UserService(dsl, passwordEncoder, tokenVersionService,
                passwordHistoryService, postService,
                mock(RoleColumnPermissionService.class),
                mock(ColumnPermissionResourceRegistry.class),
                mock(SecurityContextFacade.class),
                mock(EventPublisher.class));
    }

    @AfterEach
    void tearDown() {
        // 清理上下文快照，避免影响同 JVM 内其他用例
        com.acme.scaffold.common.tenant.TenantContext.clear();
        com.acme.scaffold.common.tenant.TenantEnforcement.configure(null);
    }

    private static CreateUserRequest request(String username, String password,
                                             List<Long> roleIds, List<Long> deptIds) {
        return new CreateUserRequest(username, password, "爱丽丝", null, null,
                roleIds, null, deptIds, null, null);
    }

    /** 打桩公共预校验路径：查重全部通过、角色/部门实体存在、插入正常回填 id=99。 */
    private static void stubHappyPath(MockedStatic<SqlWriters> writers,
                                      AtomicReference<SysUser> inserted) {
        writers.when(() -> SqlWriters.notDeleted(any())).thenReturn(com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
        writers.when(() -> SqlWriters.count(any(), any(), any())).thenReturn(0L);
        writers.when(() -> SqlWriters.fetchById(any(), eq(SqlTables.SYS_ROLE), eq(SysRole.class), eq(1L)))
                .thenReturn(new SysRole());
        writers.when(() -> SqlWriters.fetchById(any(), eq(SqlTables.SYS_ORG), eq(SysOrg.class), eq(10L)))
                .thenReturn(new SysOrg());
        writers.when(() -> SqlWriters.insert(any(), any(), any())).thenAnswer(inv -> {
            Object entity = inv.getArgument(2);
            if (entity instanceof SysUser u) {
                u.setId(99L);
                inserted.set(u);
            }
            return 1;
        });
        // deleteByColumn 为 void 静态方法，mockStatic 默认静默，无需桩
    }

    // ------------------------------------------------------------------
    // 预校验顺序
    // ------------------------------------------------------------------

    @Test
    void duplicateUsernameShouldConflictBeforeAnyInsert() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.notDeleted(any()))
                    .thenReturn(com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
            writers.when(() -> SqlWriters.count(any(), any(), any())).thenReturn(1L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(request("alice", VALID_PASSWORD, List.of(1L), List.of(10L))));

            assertEquals("用户名已存在", ex.getMessage());
            assertEquals(CommonErrorCode.CONFLICT, ex.getErrorCode());
            writers.verify(() -> SqlWriters.insert(any(), any(), any()), never());
        }
    }

    @Test
    void missingRoleBindingShouldFailBeforePasswordPolicy() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.notDeleted(any()))
                    .thenReturn(com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
            writers.when(() -> SqlWriters.count(any(), any(), any())).thenReturn(0L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(request("alice", "123", List.of(), List.of(10L))));

            assertEquals("至少绑定一个角色", ex.getMessage());
        }
    }

    @Test
    void weakPasswordShouldBeRejectedBeforeEntityLookups() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.notDeleted(any()))
                    .thenReturn(com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
            writers.when(() -> SqlWriters.count(any(), any(), any())).thenReturn(0L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(request("alice", "123", List.of(1L), List.of(10L))));

            assertEquals(CommonErrorCode.VALIDATION_ERROR, ex.getErrorCode());
            writers.verify(() -> SqlWriters.fetchById(any(), eq(SqlTables.SYS_ROLE),
                    eq(SysRole.class), eq(1L)), never());
        }
    }

    @Test
    void missingRoleEntityShouldFailFast() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.notDeleted(any()))
                    .thenReturn(com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
            writers.when(() -> SqlWriters.count(any(), any(), any())).thenReturn(0L);
            // SYS_ROLE 查不到（返回 null）→ requirePresent 抛「角色不存在」
            writers.when(() -> SqlWriters.fetchById(any(), eq(SqlTables.SYS_ORG),
                    eq(SysOrg.class), eq(10L))).thenReturn(new SysOrg());

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(request("alice", VALID_PASSWORD, List.of(1L), List.of(10L))));

            assertEquals("角色不存在", ex.getMessage());
        }
    }

    @Test
    void takenMobileShouldConflictWithReadableMessage() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.notDeleted(any()))
                    .thenReturn(com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
            // 第一次 count：用户名查重（0）；第二次：手机占用（1）
            writers.when(() -> SqlWriters.count(any(), any(), any()))
                    .thenReturn(0L, 1L);
            writers.when(() -> SqlWriters.fetchById(any(), eq(SqlTables.SYS_ROLE),
                    eq(SysRole.class), eq(1L))).thenReturn(new SysRole());
            writers.when(() -> SqlWriters.fetchById(any(), eq(SqlTables.SYS_ORG),
                    eq(SysOrg.class), eq(10L))).thenReturn(new SysOrg());

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(new CreateUserRequest("alice", VALID_PASSWORD, "爱丽丝",
                            "13900000001", null, List.of(1L), null, List.of(10L), null, null)));

            assertEquals("该手机号已被其他账号绑定", ex.getMessage());
            assertEquals(CommonErrorCode.CONFLICT, ex.getErrorCode());
        }
    }

    // ------------------------------------------------------------------
    // 数据库唯一键兜底 → 409 文案映射
    // ------------------------------------------------------------------

    @Test
    void insertConflictShouldMapBackToUsernameConflictMessage() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.notDeleted(any()))
                    .thenReturn(com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
            // 第一次 count：预校验通过（0）；插入抛唯一键冲突；冲突定位重查命中用户名（1）
            writers.when(() -> SqlWriters.count(any(), any(), any())).thenReturn(0L, 1L);
            writers.when(() -> SqlWriters.fetchById(any(), eq(SqlTables.SYS_ROLE),
                    eq(SysRole.class), eq(1L))).thenReturn(new SysRole());
            writers.when(() -> SqlWriters.fetchById(any(), eq(SqlTables.SYS_ORG),
                    eq(SysOrg.class), eq(10L))).thenReturn(new SysOrg());
            writers.when(() -> SqlWriters.insert(any(), eq(SqlTables.SYS_USER), any(SysUser.class)))
                    .thenThrow(new DataIntegrityViolationException("duplicate key"));

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(request("alice", VALID_PASSWORD, List.of(1L), List.of(10L))));

            assertEquals("用户名已存在", ex.getMessage());
            // 冲突即回滚语义：不得再写密码历史 / 绑定关系
            verify(passwordHistoryService, never()).record(anyLong(), any());
            verify(postService, never()).replaceUserPosts(anyLong(), any());
        }
    }

    // ------------------------------------------------------------------
    // 正常创建
    // ------------------------------------------------------------------

    @Test
    void successfulCreateShouldEncodePasswordRecordHistoryAndAssignRelations() {
        AtomicReference<SysUser> inserted = new AtomicReference<>();
        when(passwordEncoder.encode(VALID_PASSWORD)).thenReturn("ENC-hash");

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubHappyPath(writers, inserted);

            Long id = service.create(request("alice", VALID_PASSWORD, List.of(1L), List.of(10L)));

            assertEquals(99L, id);
            assertNotNull(inserted.get());
            assertEquals("alice", inserted.get().getUsername());
            assertEquals("ENC-hash", inserted.get().getPasswordHash());
            assertNotEquals(VALID_PASSWORD, inserted.get().getPasswordHash(), "明文密码不得落库");
            assertEquals(Integer.valueOf(1), inserted.get().getPasswordExpired(), "新用户须首次登录强制改密");
            assertEquals("ACTIVE", inserted.get().getStatus());
            // 初始口令纳入「禁止复用最近 5 次」基线
            verify(passwordHistoryService).record(99L, "ENC-hash");
            verify(postService).replaceUserPosts(99L, null);
        }
    }
}
