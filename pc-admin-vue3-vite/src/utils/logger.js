/**
 * 统一前端诊断日志出口：集中承载 console 调用，便于统一脱敏、上报与 ESLint 治理。
 *
 * <p> AxiosError 等异常对象可能携带 {@code config.headers.Authorization}、
 * {@code response.config.headers} 或含 JWT 的 message；直接 console.error 会把
 * {@code Bearer <JWT>} 打印到控制台/采集端。故所有参数在输出前统一脱敏，
 * 且对 Error 仅提取安全摘要字段，不复制 config/request/response 对象。</p>
 */

const REDACTED = '[REDACTED]'
const MAX_DEPTH = 3

const JWT_PATTERN = /\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b/g
const BEARER_PATTERN = /(Bearer\s+)[A-Za-z0-9._~+/-]+=*/gi
const AUTH_HEADER_PATTERN = /(authorization\s*[:=]\s*)([^\s,;}"']+)/gi
const SECRET_KV_PATTERN =
  /\b(password|passwd|secret|access[_-]?token|refresh[_-]?token|consent[_-]?token|id[_-]?token|token|api[_-]?key|cookie)\s*[:=]\s*([^\s,;}"'&?]+)/gi
const QUERY_SECRET_PATTERN =
  /([?&](?:token|access_token|refresh_token|consent_token|id_token|password|secret|api_key)=)([^&#\s]+)/gi

const SENSITIVE_KEY =
  /^(authorization|proxy-authorization|cookie|set-cookie|token|access[_-]?token|refresh[_-]?token|consent[_-]?token|id[_-]?token|password|passwd|secret|api[_-]?key|x-api-key|jwt)$/i

function sanitizeText(value) {
  return String(value)
    .replace(JWT_PATTERN, REDACTED)
    .replace(BEARER_PATTERN, `$1${REDACTED}`)
    .replace(AUTH_HEADER_PATTERN, `$1${REDACTED}`)
    .replace(QUERY_SECRET_PATTERN, `$1${REDACTED}`)
    .replace(SECRET_KV_PATTERN, `$1=${REDACTED}`)
}

function sanitizeValue(value, depth, seen) {
  if (value == null) return value
  if (typeof value === 'string') return sanitizeText(value)
  if (typeof value !== 'object') return value
  if (seen.has(value)) return '[Circular]'
  seen.add(value)
  if (depth >= MAX_DEPTH) return '[Truncated]'

  if (value instanceof Error) {
    return {
      name: value.name,
      message: sanitizeText(value.message || ''),
      stack: value.stack ? sanitizeText(value.stack) : undefined,
      status: value.response?.status,
      code: value.code
    }
  }
  if (Array.isArray(value)) {
    return value.map((item) => sanitizeValue(item, depth + 1, seen))
  }
  const out = {}
  for (const [key, item] of Object.entries(value)) {
    out[key] = SENSITIVE_KEY.test(key) ? REDACTED : sanitizeValue(item, depth + 1, seen)
  }
  return out
}

function sanitizedArgs(args) {
  return args.map((arg) => sanitizeValue(arg, 0, new WeakSet()))
}

export function logError(tag, ...args) {
  const safe = sanitizedArgs([tag, ...args])
  // eslint-disable-next-line no-console
  console.error(safe[0], ...safe.slice(1))
}

export function logWarn(tag, ...args) {
  const safe = sanitizedArgs([tag, ...args])
  // eslint-disable-next-line no-console
  console.warn(safe[0], ...safe.slice(1))
}
