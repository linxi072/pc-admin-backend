package com.acme.scaffold.system.online.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.system.online.domain.model.SysLoginRestriction;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 登录限制纯规则回归：时长白名单、到期计算与生效判定（登录链路与列表展示同源）。 */
class RestrictionRulesTest {

    @Test
    void durationsShouldBeWhitelisted() {
        for (int minutes : RestrictionRules.ALLOWED_DURATIONS) {
            assertTrue(RestrictionRules.isAllowedDuration(minutes), "白名单值 " + minutes + " 应放行");
        }
        // 白名单：30 分钟 / 1 小时 / 12 小时 / 1 天 / 3 天 / 7 天 / 长期(0)
        assertTrue(RestrictionRules.isAllowedDuration(30));
        assertTrue(RestrictionRules.isAllowedDuration(60));
        assertTrue(RestrictionRules.isAllowedDuration(720));
        assertTrue(RestrictionRules.isAllowedDuration(1440));
        assertTrue(RestrictionRules.isAllowedDuration(4320));
        assertTrue(RestrictionRules.isAllowedDuration(10080));
        assertTrue(RestrictionRules.isAllowedDuration(0), "0 表示长期限制");
        assertFalse(RestrictionRules.isAllowedDuration(45), "拒绝任意数值，防误配置超长期限");
        assertFalse(RestrictionRules.isAllowedDuration(-30));
        assertFalse(RestrictionRules.isAllowedDuration(null));
    }

    @Test
    void permanentDurationShouldYieldNullExpireAt() {
        LocalDateTime now = LocalDateTime.of(2026, 1, 1, 12, 0);
        assertNull(RestrictionRules.computeExpireAt(now, RestrictionRules.PERMANENT),
                "长期限制不到期，仅可手动解除");
        assertEquals(now.plusMinutes(30), RestrictionRules.computeExpireAt(now, 30));
        assertEquals(now.plusDays(7), RestrictionRules.computeExpireAt(now, 10080));
    }

    @Test
    void isActiveShouldRequireActiveStatusAndUnexpiredTime() {
        LocalDateTime now = LocalDateTime.of(2026, 1, 1, 12, 0);
        SysLoginRestriction active = new SysLoginRestriction();
        active.setStatus(SysLoginRestriction.STATUS_ACTIVE);
        active.setExpireAt(now.plusMinutes(5));
        assertTrue(RestrictionRules.isActive(active, now), "生效中");

        SysLoginRestriction permanent = new SysLoginRestriction();
        permanent.setStatus(SysLoginRestriction.STATUS_ACTIVE);
        permanent.setExpireAt(null);
        assertTrue(RestrictionRules.isActive(permanent, now), "长期限制恒生效");

        SysLoginRestriction expired = new SysLoginRestriction();
        expired.setStatus(SysLoginRestriction.STATUS_ACTIVE);
        expired.setExpireAt(now.minusSeconds(1));
        assertFalse(RestrictionRules.isActive(expired, now),
                "到期未扫到的记录同样判为不生效（登录放行），与定时任务互为兜底");
        assertFalse(RestrictionRules.isActive(expired, expired.getExpireAt()),
                "恰到期时刻不生效（isAfter 严格判定）");

        SysLoginRestriction released = new SysLoginRestriction();
        released.setStatus(SysLoginRestriction.STATUS_RELEASED);
        released.setExpireAt(now.plusMinutes(5));
        assertFalse(RestrictionRules.isActive(released, now), "已解除不生效");

        assertFalse(RestrictionRules.isActive(null, now));
    }
}
