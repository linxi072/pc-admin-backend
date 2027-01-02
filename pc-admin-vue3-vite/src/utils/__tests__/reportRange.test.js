import { describe, it, expect } from 'vitest'
import { customRangeError, MAX_CUSTOM_SPAN_DAYS } from '../reportRange'

describe('customRangeError', () => {
  it('非 CUSTOM 范围不校验起止日期', () => {
    expect(customRangeError({ rangeType: 'LAST_7D' })).toBe('')
    expect(customRangeError({})).toBe('')
  })

  it('CUSTOM 缺起止 / 起止倒置 / 非法日期分别报错', () => {
    expect(customRangeError({ rangeType: 'CUSTOM' })).toBe('请选择自定义时间范围的开始与结束日期')
    expect(customRangeError({ rangeType: 'CUSTOM', start: '2026-01-10', end: '' }))
      .toBe('请选择自定义时间范围的开始与结束日期')
    expect(customRangeError({ rangeType: 'CUSTOM', start: '2026-01-10', end: '2026-01-01' }))
      .toBe('自定义时间范围的开始日期不能晚于结束日期')
    expect(customRangeError({ rangeType: 'CUSTOM', start: 'not-a-date', end: '2026-01-01' }))
      .toBe('自定义时间范围日期格式无效')
  })

  it('跨度与后端 366 天上限一致，闰年边界按闭区间计数', () => {
    expect(customRangeError({ rangeType: 'CUSTOM', start: '2025-01-01', end: '2025-12-31' })).toBe('')
    expect(customRangeError({ rangeType: 'CUSTOM', start: '2024-01-01', end: '2024-12-31' })).toBe('')
    expect(customRangeError({ rangeType: 'CUSTOM', start: '2025-01-01', end: '2026-01-02' }))
      .toBe(`自定义时间范围跨度不能超过 ${MAX_CUSTOM_SPAN_DAYS} 天`)
  })
})
