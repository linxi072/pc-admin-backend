package com.acme.scaffold.system.notification.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.exception.BusinessException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 邮件渠道纯函数规则回归：地址校验、报文头 CRLF 注入净化、收件人归一与约束。 */
class EmailRulesTest {

    @Test
    void addressValidationShouldRejectInjectionAndMalformed() {
        assertTrue(EmailRules.isValidAddress("zhou@example.com"));
        assertTrue(EmailRules.isValidAddress("  zhou@test.example.cn "));
        assertFalse(EmailRules.isValidAddress("zhou@example"), "域名须含点号后缀");
        assertFalse(EmailRules.isValidAddress("a b@example.com"), "本地部分不允许空白");
        assertFalse(EmailRules.isValidAddress(null));
        assertFalse(EmailRules.isValidAddress("x".repeat(255) + "@example.com"), "超过 254 上限");
    }

    @Test
    void sanitizeHeaderShouldNeutralizeCrlfInjection() {
        assertEquals("主题 Bcc: victim@example.com injection",
                EmailRules.sanitizeHeader(" 主题\r\nBcc: victim@example.com\tinjection ", 200),
                "控制符折叠为空格且连续空格合并");
        assertEquals("a b", EmailRules.sanitizeHeader("a \r\n \n b", 200), "净化产生的相邻空格须合并");
        assertEquals("", EmailRules.sanitizeHeader(null, 200));
        assertEquals("x".repeat(10), EmailRules.sanitizeHeader("x".repeat(30), 10), "超长截断");
    }

    @Test
    void normalizeRecipientsShouldDedupAndEnforceLimit() {
        assertEquals(List.of("a@example.com", "b@example.com"),
                EmailRules.normalizeRecipients(List.of("a@example.com", " ", "b@example.com", "a@example.com")));

        BusinessException empty = assertThrows(BusinessException.class,
                () -> EmailRules.normalizeRecipients(List.of(" ")));
        assertEquals("邮件收件人不能为空", empty.getMessage());

        List<String> overLimit = new ArrayList<>();
        for (int i = 0; i < EmailRules.MAX_RECIPIENTS + 1; i++) {
            overLimit.add("u" + i + "@example.com");
        }
        BusinessException limit = assertThrows(BusinessException.class,
                () -> EmailRules.normalizeRecipients(overLimit));
        assertTrue(limit.getMessage().contains("超过单封上限 " + EmailRules.MAX_RECIPIENTS));
    }

    @Test
    void validateAndNormalizeShouldGuardFromRecipientsSubjectAndContent() {
        EmailRules.MailDraft draft = EmailRules.validateAndNormalize(
                "noreply@example.com", List.of("a@example.com"), "  发布通知\r\n", "正文");
        assertEquals("noreply@example.com", draft.from());
        assertEquals(List.of("a@example.com"), draft.to());
        assertEquals("发布通知", draft.subject(), "主题须经 CRLF 净化");

        BusinessException noFrom = assertThrows(BusinessException.class,
                () -> EmailRules.validateAndNormalize(null, List.of("a@example.com"), "s", "c"));
        assertEquals("邮件发件人未配置（app.notifications.email.from）", noFrom.getMessage());

        BusinessException badFrom = assertThrows(BusinessException.class,
                () -> EmailRules.validateAndNormalize("bad@@example.com", List.of("a@example.com"), "s", "c"));
        assertTrue(badFrom.getMessage().contains("邮件发件人地址非法"));

        BusinessException badRecipient = assertThrows(BusinessException.class,
                () -> EmailRules.validateAndNormalize("noreply@example.com",
                        List.of("a@example.com", "b@example"), "s", "c"));
        assertTrue(badRecipient.getMessage().contains("邮件收件人地址非法: b@example"));

        BusinessException blankSubject = assertThrows(BusinessException.class,
                () -> EmailRules.validateAndNormalize("noreply@example.com",
                        List.of("a@example.com"), "\r\n", "c"), "主题净化后为空须拒绝");
        assertEquals("邮件主题不能为空", blankSubject.getMessage());

        BusinessException blankContent = assertThrows(BusinessException.class,
                () -> EmailRules.validateAndNormalize("noreply@example.com",
                        List.of("a@example.com"), "s", "  "));
        assertEquals("邮件正文不能为空", blankContent.getMessage());

        BusinessException longContent = assertThrows(BusinessException.class,
                () -> EmailRules.validateAndNormalize("noreply@example.com",
                        List.of("a@example.com"), "s", "x".repeat(EmailRules.MAX_CONTENT_LEN + 1)));
        assertTrue(longContent.getMessage().contains("邮件正文超过长度上限"));
    }
}
