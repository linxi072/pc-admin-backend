package com.acme.scaffold.system.form.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 更新表单定义请求（M22 深化：表单定义管理 CRUD）。
 *
 * <p>字段语义同 {@link CreateFormDefinitionRequest}；{@code enabled} 为 null 时保留原值，
 * 其余字段一律以请求值为准覆盖。</p>
 */
public record UpdateFormDefinitionRequest(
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
