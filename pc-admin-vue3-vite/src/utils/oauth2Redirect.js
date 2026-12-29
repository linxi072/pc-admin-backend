const LOOPBACK_HOSTS = new Set(['localhost', '127.0.0.1', '[::1]'])

/**
 * 校验 OAuth2 redirect_uri 是否与后端 OpenApiClientRules.isValidRedirectUri 口径一致：
 * https 任意主机，http 仅回环地址；拒绝 userinfo、fragment 与非 http(s) 协议，
 * 防止展示用（未验签）consent_token 中的回调地址被用作 XSS 或开放重定向。
 * @param {string} uri 回调地址
 * @returns {boolean}
 */
export function isValidRedirectUri(uri) {
  if (typeof uri !== 'string' || !uri.trim() || uri.length > 256) return false
  let u
  try {
    u = new URL(uri)
  } catch (e) {
    return false
  }
  if (u.username || u.password || u.hash) return false
  if (u.protocol === 'https:') return !!u.hostname
  if (u.protocol === 'http:') return LOOPBACK_HOSTS.has(u.hostname)
  return false
}

function appendQueryParams(uri, params) {
  const sep = uri.includes('?') ? '&' : '?'
  let url = uri
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null || v === '') continue
    url += `${url === uri ? sep : '&'}${k}=${encodeURIComponent(v)}`
  }
  return url
}

/**
 * 拼接「授权码回跳客户端」的完整 URL：redirect_uri?code=...&state=...
 * @param {string} redirectUri 客户端登记的回调地址（来自 consent_token，展示用）
 * @param {string} code 授权码
 * @param {string} [state] 透传的 state
 * @returns {string|null} 完整回跳 URL；redirectUri 非法或缺失返回 null
 */
export function buildCodeRedirectUrl(redirectUri, code, state) {
  if (!isValidRedirectUri(redirectUri)) return null
  return appendQueryParams(redirectUri, { code, state })
}

/**
 * 拼接「用户拒绝授权」回跳 URL：redirect_uri?error=access_denied&state=...
 * @returns {string|null} redirectUri 非法或缺失返回 null
 */
export function buildConsentErrorUrl(redirectUri, state) {
  if (!isValidRedirectUri(redirectUri)) return null
  return appendQueryParams(redirectUri, { error: 'access_denied', state })
}
