import { describe, expect, it } from 'vitest'
import { formatStat, trendOf } from '../stat.js'

describe('formatStat', () => {
  it('正常数值、千分位与小数尾零裁剪', () => {
    expect(formatStat(1234567)).toEqual({ text: '1,234,567', value: 1234567, unit: '' })
    expect(formatStat('12.30', { decimals: 2, thousands: false }))
      .toEqual({ text: '12.3', value: 12.3, unit: '' })
    expect(formatStat(50, { decimals: 2, thousands: false }))
      .toEqual({ text: '50', value: 50, unit: '' })
  })

  it('空串、空白串、布尔与非有限数值统一回落为 -', () => {
    for (const v of [null, undefined, '', '   ', true, false, 'abc', Infinity, -Infinity, NaN]) {
      expect(formatStat(v).text).toBe('-')
      expect(formatStat(v).value).toBeNull()
    }
  })

  it('非法 decimals 钳制到安全范围，不抛 RangeError', () => {
    expect(formatStat(1.5, { decimals: -1, thousands: false }).text).toBe('2')
    expect(formatStat(1.5, { decimals: 999, thousands: false }).text).toMatch(/^1\.5/)
    expect(formatStat(1.5, { decimals: 'x', thousands: false }).text).toBe('2')
  })
})

describe('trendOf', () => {
  it('基线或当前值非有限数时返回 flat', () => {
    expect(trendOf(10, undefined)).toBe('flat')
    expect(trendOf(Infinity, 10)).toBe('flat')
    expect(trendOf(10, NaN)).toBe('flat')
  })

  it('上升/下降/持平方向正确', () => {
    expect(trendOf(12, 10)).toBe('up')
    expect(trendOf(8, 10)).toBe('down')
    expect(trendOf(10, 10)).toBe('flat')
  })
})
