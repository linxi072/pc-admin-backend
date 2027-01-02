package com.acme.scaffold.system.user.adapter;

import com.acme.scaffold.common.validation.RecordStatus;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.security.user.UserAccount;
import com.acme.scaffold.security.user.UserAccountDataPort;
import com.acme.scaffold.security.user.UserAccountPatch;
import com.acme.scaffold.system.user.domain.model.SysUserDO;
import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * {@link UserAccountDataPort} 的 system 侧适配器实现。
 *
 * <p>承载原 security 包中对 {@code sys_user} 的全部 jOOQ 直查（B1/B5 同款解耦：
 * security 不再直连 system.entity）。本类位于 {@code system} 包，允许 import {@code system.entity}。</p>
 */
@Component
@RequiredArgsConstructor
public class UserAccountDataAdapter implements UserAccountDataPort {
    private static final SqlTables.TableRef USER = SqlTables.SYS_USER;

    private final DSLContext dsl;

    @Override
    public UserAccount loadByUsername(String username) {
        if (username == null) {
            return null;
        }
        SysUserDO u = SqlWriters.fetchOne(dsl, USER, SysUserDO.class,
                DSL.and(SqlWriters.notDeleted(USER),
                        USER.field("username", String.class).eq(username)));
        return toAccount(u);
    }

    @Override
    public UserAccount loadById(Long id) {
        if (id == null) {
            return null;
        }
        SysUserDO u = SqlWriters.fetchById(dsl, USER, SysUserDO.class, id);
        return toAccount(u);
    }

    private UserAccount toAccount(SysUserDO u) {
        if (u == null) {
            return null;
        }
        return new UserAccount(u.getId(), u.getUsername(), u.getDisplayName(), u.getTenantId(),
                u.getStatus(), u.getPasswordHash(), u.getTokenVersion(), u.getPasswordExpired(),
                u.getMobile(), u.getEmail(), u.getLockedUntil(), u.getFailedLoginCount(), u.getLastLoginAt());
    }

    @Override
    public void updateById(Long id, UserAccountPatch patch) {
        if (id == null || patch == null) {
            return;
        }
        // 窄列更新：仅写非空补丁字段，不把 new SysUserDO() 的默认值
        // （token_version=1 / failed_login_count=0 / version=0 / tenant_id=0L / 通知偏好）
        // 写回数据库覆盖并发登出、禁用与登录失败计数抬高的值
        Map<String, Object> values = new HashMap<>();
        if (patch.passwordHash() != null) {
            values.put("password_hash", patch.passwordHash());
        }
        if (patch.passwordChangedAt() != null) {
            values.put("password_changed_at", patch.passwordChangedAt());
        }
        if (patch.passwordExpired() != null) {
            values.put("password_expired", patch.passwordExpired());
        }
        if (patch.failedLoginCount() != null) {
            values.put("failed_login_count", patch.failedLoginCount());
        }
        if (patch.lockedUntil() != null) {
            values.put("locked_until", patch.lockedUntil());
        }
        if (patch.lastLoginAt() != null) {
            values.put("last_login_at", patch.lastLoginAt());
        }
        // 状态经 F1 通用归一器白名单校验（仅非空时；null 表示本次补丁不改状态，保持既有语义）。
        // 安全层仅产出 ACTIVE/DISABLED/LOCKED，归一为 no-op；异常值在此即被拦截（纵深防御）
        if (patch.status() != null) {
            values.put("status", RecordStatus.normalize(patch.status()));
        }
        SqlWriters.updateColumns(dsl, USER, id, values);
        if (patch.tokenVersion() != null) {
            // 单调递增：改密 / 重置传入的是基于读取快照计算的目标版本，若期间并发登出 / 禁用
            // 已抬高 token_version，绝不能用旧值回写导致旧令牌复活
            Integer minVersion = patch.tokenVersion();
            var tv = USER.field("token_version", Integer.class);
            dsl.update(USER.table())
                    .set(tv, minVersion)
                    .where(SqlWriters.withTenant(USER, DSL.and(
                            USER.field("id", Long.class).eq(id),
                            SqlWriters.notDeleted(USER),
                            tv.isNull().or(tv.lt(minVersion)))))
                    .execute();
        }
    }

    @Override
    public int incrementFailedLoginCount(Long id) {
        if (id == null) {
            return 0;
        }
        // 数据库侧自增（failed_login_count = failed_login_count + 1），杜绝并发覆盖丢计数
        dsl.update(USER.table())
                .set(USER.field("failed_login_count", Integer.class),
                        USER.field("failed_login_count", Integer.class).plus(1))
                .where(SqlWriters.withTenant(USER, DSL.and(
                        USER.field("id", Long.class).eq(id), SqlWriters.notDeleted(USER))))
                .execute();
        UserAccount latest = loadById(id);
        return latest == null || latest.failedLoginCount() == null ? 0 : latest.failedLoginCount();
    }
}
