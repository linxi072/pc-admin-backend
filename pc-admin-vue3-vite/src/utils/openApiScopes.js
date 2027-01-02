// 开放平台授权 scope 解析纯函数（与后端 OpenApiClientRules.parseScopes 保持单一事实来源）。
// 逗号/分号/空白分隔，去空白去重保序；正则与数量上限由调用方按后端常量校验。

export const MAX_OPENAPI_SCOPES = 10
export const OPENAPI_SCOPE_PATTERN = /^[a-z][a-z0-9:_-]{0,31}$/

/** @param {string} s @returns {string[]} 去重保序的 scope 列表 */
export function splitOpenApiScopes(s) {
  return [...new Set(String(s || '').split(/[,;\s]+/).map((t) => t.trim()).filter(Boolean))]
}

/** @param {string} s @returns {string} 中文错误提示，空串表示合法（留空走默认 read） */
export function validateOpenApiScopes(s) {
  const scopes = splitOpenApiScopes(s)
  if (scopes.length === 0) return ''
  if (scopes.length > MAX_OPENAPI_SCOPES) return `授权 scope 不超过 ${MAX_OPENAPI_SCOPES} 个`
  for (const scope of scopes) {
    if (!OPENAPI_SCOPE_PATTERN.test(scope)) {
      return `scope 非法：${scope}（小写字母开头）`
    }
  }
  return ''
}
