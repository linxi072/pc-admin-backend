import { describe, expect, it } from 'vitest'
import { mixHex, lighten, darken, generatePrimaryShades } from '../color.js'

describe('color utils', () => {
  it('合法 3 位与 6 位十六进制混合正确', () => {
    expect(mixHex('#000000', '#ffffff', 0.5)).toBe('#808080')
    expect(mixHex('#f00', '#00f', 0.5)).toBe('#800080')
    expect(lighten('#000000', 1)).toBe('#ffffff')
    expect(darken('#ffffff', 1)).toBe('#000000')
  })

  it('非法输入回落为黑色，不产生 #NaNNaNNaN', () => {
    for (const bad of ['', '#', '#12', 'zzzzzz', '#12345', null, undefined]) {
      expect(mixHex(bad, '#ffffff', 0.5)).toBe('#808080')
      expect(generatePrimaryShades(bad).base).toBe(bad)
      expect(generatePrimaryShades(bad).light3).not.toContain('NaN')
    }
  })
})
