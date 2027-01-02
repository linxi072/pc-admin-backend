package com.acme.scaffold.security.captcha;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证码出题参数非法或超上界时的钳制与无溢出回归。 */
class ArithmeticRulesBoundsTest {

    @Test
    void zeroOrNegativeConfigDoesNotBreakAnonymousCaptchaEndpoint() {
        Random random = new Random(7L);
        for (ArithmeticRules.Operator op : ArithmeticRules.Operator.values()) {
            ArithmeticRules.Problem p = ArithmeticRules.draw(random, 0, -1, List.of(op));
            assertTrue(p.a() >= 1 && p.b() >= 1, "操作数必须为正整数");
            assertAnswerMatches(p);
        }
    }

    @Test
    void extremeBoundsNeverOverflowIntArithmetic() {
        Random random = new Random(11L);
        for (int i = 0; i < 200; i++) {
            for (ArithmeticRules.Operator op : ArithmeticRules.Operator.values()) {
                ArithmeticRules.Problem p = ArithmeticRules.draw(
                        random, Integer.MAX_VALUE, Integer.MAX_VALUE, List.of(op));
                assertAnswerMatches(p);
            }
        }
    }

    private static void assertAnswerMatches(ArithmeticRules.Problem p) {
        long expected = switch (p.op()) {
            case ADD -> (long) p.a() + p.b();
            case SUB -> (long) p.a() - p.b();
            case MUL -> (long) p.a() * p.b();
            case DIV -> {
                assertTrue(p.b() >= 2, "除数不得小于 2");
                assertEquals(0, p.a() % p.b(), "除法题必须整除");
                yield (long) p.a() / p.b();
            }
        };
        assertEquals(expected, (long) p.answer(), "题目答案不得因 int 溢出而失真: " + p.question());
    }
}
