package com.acme.scaffold.common.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.acme.scaffold.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

/** 领域级入参校验器回归：白名单/枚举名/数值范围原语统一抛 400 校验异常。 */
class DomainValidatorsTest {

    private enum Color {
        RED, BLUE
    }

    @Test
    void requireInShouldPassMembersAndRejectOthers() {
        assertEquals(Color.RED, DomainValidators.requireIn(Color.RED, Color.values(), "颜色非法"),
                "通过时返回原值，便于链式书写");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> DomainValidators.requireIn(null, Color.values(), "颜色非法"));
        assertEquals("颜色非法", ex.getMessage());
        assertThrows(BusinessException.class,
                () -> DomainValidators.requireIn(Color.RED, null, "白名单缺失"));
    }

    @Test
    void requireEnumNameShouldBeExactCaseSensitive() {
        DomainValidators.requireIn("RED", Color.values(), "颜色非法");
        assertEquals("颜色非法",
                assertThrows(BusinessException.class,
                        () -> DomainValidators.requireIn("red", Color.values(), "颜色非法"))
                        .getMessage(),
                "枚举名精确匹配（语义优于 Enum#valueOf 的 IllegalArgumentException）");
        assertThrows(BusinessException.class,
                () -> DomainValidators.requireIn(null, Color.values(), "颜色非法"));
    }

    @Test
    void requireRangeShouldUseClosedInterval() {
        assertEquals(1L, DomainValidators.requireRange(1L, 1L, 10L, "越界"));
        assertEquals(10L, DomainValidators.requireRange(10L, 1L, 10L, "越界"));
        assertEquals(5, DomainValidators.requireRange(5, 1, 10, "越界"));
        assertEquals("越界", assertThrows(BusinessException.class,
                () -> DomainValidators.requireRange(0L, 1L, 10L, "越界")).getMessage());
        assertEquals("越界", assertThrows(BusinessException.class,
                () -> DomainValidators.requireRange(11L, 1L, 10L, "越界")).getMessage());
        assertEquals("越界", assertThrows(BusinessException.class,
                () -> DomainValidators.requireRange(-1, 0, 10, "越界")).getMessage());
    }

    @Test
    void requireNonNegativeShouldAcceptZeroOnlyUpward() {
        assertEquals(0L, DomainValidators.requireNonNegative(0L, "不能为负"));
        assertEquals(0, DomainValidators.requireNonNegative(0, "不能为负"));
        assertEquals(3L, DomainValidators.requireNonNegative(3L, "不能为负"));
        assertEquals("不能为负", assertThrows(BusinessException.class,
                () -> DomainValidators.requireNonNegative(-1L, "不能为负")).getMessage());
        assertEquals("不能为负", assertThrows(BusinessException.class,
                () -> DomainValidators.requireNonNegative(-1, "不能为负")).getMessage());
    }
}
