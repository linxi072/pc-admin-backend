package com.acme.scaffold.security.captcha;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证码单次有效、过期清理与匿名端点容量上限回归。 */
class CaptchaServiceTest {

    @Test
    void verificationIsSingleUseAndRejectsWrongAnswer() {
        CaptchaService service = new CaptchaService(new CaptchaProperties());
        CaptchaService.Captcha c = service.generate();

        assertFalse(service.verify(c.token(), String.valueOf(c.answer() + 1)));
        assertFalse(service.verify(c.token(), String.valueOf(c.answer())),
                "错误答案同样消费 token，防止对同一验证码反复猜测");
        CaptchaService.Captcha next = service.generate();
        assertTrue(service.verify(next.token(), String.valueOf(next.answer())));
        assertFalse(service.verify(next.token(), String.valueOf(next.answer())));
        assertEquals(0, service.pendingCount());
    }

    @Test
    void expiredEntriesArePurged() {
        CaptchaProperties props = new CaptchaProperties();
        props.setExpireSeconds(0);
        CaptchaService service = new CaptchaService(props);
        CaptchaService.Captcha c = service.generate();

        assertEquals(0, service.pendingCount());
        assertFalse(service.verify(c.token(), String.valueOf(c.answer())));
    }

    @Test
    void pendingEntriesAreBoundedByMaxPending() {
        CaptchaProperties props = new CaptchaProperties();
        props.setMaxPending(2);
        CaptchaService service = new CaptchaService(props);

        CaptchaService.Captcha last = null;
        for (int i = 0; i < 10; i++) {
            last = service.generate();
        }
        assertTrue(service.pendingCount() <= 2, "待校验验证码不得超过内存上限");
        assertTrue(service.verify(last.token(), String.valueOf(last.answer())),
                "最新验证码仍应可用");
    }
}
