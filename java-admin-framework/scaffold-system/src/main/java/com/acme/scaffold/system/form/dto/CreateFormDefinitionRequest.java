package com.acme.scaffold.system.form.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 创建表单定义请求（M22 深化：表单定义管理 CRUD）。
 *
 * <p>{@code schemaJson} 为 version + fields[] 的 JSON 字符串，落库前由
 * {@link com.acme.scaffold.system.form.domain.rule.FormSchemaRules#validate} 校验结构合法性；
 * {@code targetType} 白名单见 {@code FormSchemaRules.TARGET_TYPES}，空/null 按 NONE 兜底。</p>
 */
public record CreateFormDefinitionRequest(
        @NotBlank
        @Pattern(regexp = "^[A-Za-z][A-Za-z0-9_-]{0,63}$",
                message = "表单编码须以字母开头，仅含字母、数字、下划线或连字符，最长 64 位")
        String formCode,
        @NotBlank String formName,
        @NotBlank String schemaJson,
        String targetType,
        Boolean enabled,
        String remark) {
}
