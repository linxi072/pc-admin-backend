package com.acme.scaffold.system.form.domain.rule;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormSubmissionRulesTest {

    @Test
    void unknownFieldTypeShouldReturnValidationErrorInsteadOfNullPointer() {
        String schema = """
                {"version":1,"fields":[{"key":"weird","label":"异常类型","type":"UNLISTED"}]}
                """;
        List<String> errors = FormSubmissionRules.validateSubmission(schema, Map.of("weird", "x"));
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).contains("字段类型非法"));
    }

    @Test
    void numberFieldShouldRejectNonFiniteValues() {
        String schema = """
                {"version":1,"fields":[{"key":"amount","label":"金额","type":"NUMBER"}]}
                """;
        assertEquals(1, FormSubmissionRules.validateSubmission(schema, Map.of("amount", Double.NaN)).size());
        assertEquals(1, FormSubmissionRules.validateSubmission(schema,
                Map.of("amount", Double.POSITIVE_INFINITY)).size());
        assertEquals(1, FormSubmissionRules.validateSubmission(schema,
                Map.of("amount", Float.NEGATIVE_INFINITY)).size());
        assertTrue(FormSubmissionRules.validateSubmission(schema, Map.of("amount", 12.5)).isEmpty());
    }

    @Test
    void lengthAttrsShouldRejectFractionalValues() {
        String schema = """
                {"version":1,"fields":[{"key":"name","label":"姓名","type":"INPUT","maxLength":3.5}]}
                """;
        assertTrue(FormSchemaRules.validate(schema).stream().anyMatch(e -> e.contains("整数")));
        assertTrue(FormSubmissionRules.validateSubmission(schema, Map.of("name", "abcd"))
                .stream().anyMatch(e -> e.contains("长度约束非法")));

        String valid = """
                {"version":1,"fields":[{"key":"name","label":"姓名","type":"INPUT","maxLength":"3"}]}
                """;
        assertTrue(FormSchemaRules.validate(valid).isEmpty());
        assertTrue(FormSubmissionRules.validateSubmission(valid, Map.of("name", "abcd"))
                .stream().anyMatch(e -> e.contains("不超过 3")));
    }
}
