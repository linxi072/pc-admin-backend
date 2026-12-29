/**
 * 通知中心 link 解析（纯函数，可离线单测）。
 *
 * 后端通知 link 形如 /system/notice?tab=announcement&id=123。
 * 此前 NotificationBell 直接 decodeURIComponent(v)，若查询值含非法百分号转义
 * （如 %E0%A4%A）会抛 URIError，导致点击通知无法跳转；且外部/协议相对链接
 * 未做白名单校验。此处收敛为容错解析，非法片段回退原值或不跳转。
 */

const FALLBACK_PATH = '/system/notice'

/**
 * @param {*} raw 通知条目 link
 * @returns {{ path: string, query: Object<string, string> }}
 */
export function parseNotificationLink(raw) {
  if (typeof raw !== 'string' || !raw.trim()) {
    return { path: FALLBACK_PATH, query: {} }
  }
  const qIdx = raw.indexOf('?')
  const path = (qIdx < 0 ? raw : raw.slice(0, qIdx)).trim()
  // 仅允许站内绝对路径：拒绝 //、相对路径、反斜杠（WHATWG URL 将 /\evil.com 归一化为 //evil.com）
  // 及控制字符，防止开放重定向
  if (!path.startsWith('/') || path.startsWith('//') || path.includes('\\') || hasControlChar(raw)) {
    return { path: FALLBACK_PATH, query: {} }
  }
  const query = {}
  if (qIdx >= 0) {
    for (const kv of raw.slice(qIdx + 1).split('&')) {
      if (!kv) continue
      const eq = kv.indexOf('=')
      if (eq < 0) continue
      const key = safeDecode(kv.slice(0, eq))
      if (key) query[key] = safeDecode(kv.slice(eq + 1))
    }
  }
  return { path, query }
}

function hasControlChar(value) {
  for (let i = 0; i < value.length; i++) {
    const code = value.charCodeAt(i)
    if (code <= 0x1F || code === 0x7F) return true
  }
  return false
}

function safeDecode(value) {
  try {
    return decodeURIComponent(value)
  } catch {
    // 非法百分号编码不应阻断路由跳转，保留原始片段
    return value
  }
}
