package com.acme.scaffold.system.notification.unsubscribe.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** 退订链接追加规则回归：空链接原样返回、正常追加与超长回落（短信/邮件适配器同源口径）。 */
class UnsubscribeAppendRulesTest {

    @Test
    void nullLinkShouldReturnContentUnchanged() {
        assertEquals("正文", UnsubscribeAppendRules.appendOrFallback("正文", null, " 退订请点击：", 500));
    }

    @Test
    void linkShouldBeAppendedAfterSuffix() {
        assertEquals("正文 退订请点击：https://example.com/unsub?t=1",
                UnsubscribeAppendRules.appendOrFallback("正文", "https://example.com/unsub?t=1",
                        " 退订请点击：", 500));
    }

    @Test
    void oversizedResultShouldFallBackToOriginalContent() {
        // 追加后超出渠道上限：整体回落原正文，不因注入链接把消息拦在长度门外
        String content = "x".repeat(480);
        String link = "https://example.com/unsub?t=1";
        String out = UnsubscribeAppendRules.appendOrFallback(content, link, " 退订请点击：", 500);
        assertEquals(content, out, "追加后 480+7+35=522 > 500，回落原正文");
        // 恰好不超长：正常追加
        String shortContent = "x".repeat(458);
        assertEquals(shortContent + " 退订请点击：" + link,
                UnsubscribeAppendRules.appendOrFallback(shortContent, link, " 退订请点击：", 500));
    }

    @Test
    void nullIsTheNoLinkSignal() {
        // 调用方（Sms/EmailNotificationAdapter）以 links.get(...) 取链接，缺省 null 表示未铸造；
        // 非法/空白链接由铸造侧保证不产生，本规则仅以 null 作为「不追加」信号并锁定该口径
        assertEquals("正文", UnsubscribeAppendRules.appendOrFallback("正文", null, " 退订请点击：", 500));
    }
}
