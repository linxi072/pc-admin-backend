import { describe, expect, it } from 'vitest'
import { escapeCsvField, toCsv } from '../csv.js'

describe('escapeCsvField', () => {
  it('普通文本与 RFC 4180 转义保持不变', () => {
    expect(escapeCsvField('admin')).toBe('admin')
    expect(escapeCsvField(null)).toBe('')
    expect(escapeCsvField('a,b"c\nd')).toBe('"a,b""c\nd"')
  })

  it('中和 = + - @ 与前导控制字符的 CSV 公式注入', () => {
    expect(escapeCsvField('=HYPERLINK("http://evil","click")'))
      .toBe('"\'=HYPERLINK(""http://evil"",""click"")"')
    expect(escapeCsvField('@SUM(1+1)*cmd|\'/C calc\'!A1')).toMatch(/^"'@SUM/)
    expect(escapeCsvField('+1+1')).toBe('"\'+1+1"')
    expect(escapeCsvField('-2+3')).toBe('"\'-2+3"')
    expect(escapeCsvField('\t=1+1')).toBe('"\'\t=1+1"')
  })

  it('toCsv 输出字段逐项经过公式中和', () => {
    expect(toCsv(['name', 'ua'], [['alice', '=cmd|calc']]))
      .toBe('name,ua\r\nalice,"\'=cmd|calc"')
  })
})
