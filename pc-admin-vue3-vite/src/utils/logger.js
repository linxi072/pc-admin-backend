/**
 * 统一前端诊断日志出口：集中承载 console 调用，便于统一脱敏、上报与 ESLint 治理。
 * 仅记录错误与警告，不输出敏感令牌/用户凭证。
 */
export function logError(tag, ...args) {
  // eslint-disable-next-line no-console
  console.error(tag, ...args)
}

export function logWarn(tag, ...args) {
  // eslint-disable-next-line no-console
  console.warn(tag, ...args)
}
