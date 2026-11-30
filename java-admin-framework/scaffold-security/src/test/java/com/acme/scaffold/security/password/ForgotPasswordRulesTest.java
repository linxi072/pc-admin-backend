package com.acme.scaffold.security.password;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 「忘记密码」自助重置身份核验纯函数回归：凭据二选一匹配与防账号枚举口径。 */
class ForgotPasswordRulesTest {

    @Test
    void hasVerifierShouldRequireAnyNonBlankCredential() {
        assertTrue(ForgotPasswordRules.hasVerifier("13812348000", null));
        assertTrue(ForgotPasswordRules.hasVerifier(null, "zhou@example.com"));
        assertTrue(ForgotPasswordRules.hasVerifier("  ", " x@y.com "));
        assertFalse(ForgotPasswordRules.hasVerifier(null, null));
        assertFalse(ForgotPasswordRules.hasVerifier("  ", "   "));
    }

    @Test
    void matchesShouldBeTrimmedEqualityWithNullSafety() {
        assertTrue(ForgotPasswordRules.matches("13812348000", " 13812348000 "));
        assertTrue(ForgotPasswordRules.matches(" Zhou@example.com ", "Zhou@example.com"));
        // 空值永远不匹配：防「空串撞空库」通过核验
        assertFalse(ForgotPasswordRules.matches(null, "13812348000"));
        assertFalse(ForgotPasswordRules.matches("13812348000", null));
        assertFalse(ForgotPasswordRules.matches("  ", "  "));
        assertFalse(ForgotPasswordRules.matches("13812348000", "13812348001"));
    }

    @Test
    void verifiedShouldPassOnEitherCredentialMatch() {
        assertTrue(ForgotPasswordRules.verified("13812348000", "zhou@example.com",
                "13812348000", "wrong@example.com"));
        assertTrue(ForgotPasswordRules.verified("13812348000", "zhou@example.com",
                "13000000000", "zhou@example.com"));
        // 库中两字段均空：任何输入都不能通过（与「用户不存在」同口径拒绝）
        assertFalse(ForgotPasswordRules.verified(null, null, null, null));
        assertFalse(ForgotPasswordRules.verified(null, null, "13812348000", "zhou@example.com"));
        assertFalse(ForgotPasswordRules.verified("13812348000", "zhou@example.com",
                "13000000000", "wrong@example.com"));
    }

    @Test
    void rulesShouldNotDistinguishFailureReasons() {
        // 防账号枚举：用户不存在（库中空）与凭据错误（库中有但不匹配）均返回 false，
        // 调用方据此对外返回同一错误文案，结构上不泄漏「账号是否存在」。
        assertFalse(ForgotPasswordRules.verified(null, null, "13812348000", "zhou@example.com"));
        assertFalse(ForgotPasswordRules.verified("13812348000", "zhou@example.com",
                "13000000000", "other@example.com"));
    }
}
