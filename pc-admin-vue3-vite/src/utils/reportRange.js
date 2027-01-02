// 报表自定义时间范围纯函数校验（零依赖，与后端 ReportRange.resolve 保持一致）。
// 查询与导出共用，避免导出绕过前端预校验直接报通用服务端错误。

/** 与后端 ReportRange.MAX_CUSTOM_SPAN_DAYS 保持一致（闭区间天数）。 */
export const MAX_CUSTOM_SPAN_DAYS = 366

/**
 * 校验报表请求参数的自定义时间范围；合法返回空串。
 * @param {{rangeType?: string, start?: string, end?: string}} params
 * @returns {string} 中文错误提示，空串表示合法
 */
export function customRangeError(params) {
  if (!params || params.rangeType !== 'CUSTOM') return ''
  const { start, end } = params
  if (!start || !end) return '请选择自定义时间范围的开始与结束日期'
  const startMs = Date.parse(`${start}T00:00:00Z`)
  const endMs = Date.parse(`${end}T00:00:00Z`)
  if (!Number.isFinite(startMs) || !Number.isFinite(endMs)) return '自定义时间范围日期格式无效'
  if (start > end) return '自定义时间范围的开始日期不能晚于结束日期'
  const span = Math.round((endMs - startMs) / 86400000) + 1
  if (span > MAX_CUSTOM_SPAN_DAYS) {
    return `自定义时间范围跨度不能超过 ${MAX_CUSTOM_SPAN_DAYS} 天`
  }
  return ''
}
