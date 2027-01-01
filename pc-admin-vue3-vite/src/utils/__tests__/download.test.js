import { describe, it, expect, vi } from 'vitest'
import { parseFileName } from '../download'

vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn() } }))

describe('parseFileName', () => {
  it('优先 RFC 5987 编码文件名并正确解码', () => {
    const resp = { headers: { 'content-disposition': "attachment; filename*=UTF-8''%E6%8A%A5%E8%A1%A8.csv" } }
    expect(parseFileName(resp, 'export', 'csv')).toBe('报表.csv')
  })

  it('仅保留基名并剥离路径段、引号与控制字符', () => {
    const resp = { headers: { 'content-disposition': 'attachment; filename="../../evil\\name\r\n.csv"' } }
    expect(parseFileName(resp, 'export', 'csv')).toBe('name.csv')
  })

  it('RFC 5987 解码后的路径段同样被剥离', () => {
    const resp = { headers: { 'content-disposition': "attachment; filename*=UTF-8''%2E%2E%2Fsecret.txt" } }
    expect(parseFileName(resp, 'export', 'txt')).toBe('secret.txt')
  })

  it('清洗后为空或非法百分号编码时回退到默认文件名', () => {
    expect(parseFileName({ headers: { 'content-disposition': 'attachment; filename="/"' } }, 'export', 'csv'))
      .toBe('export.csv')
    expect(parseFileName({ headers: { 'content-disposition': "attachment; filename*=UTF-8''%ZZ.csv" } }, 'export', 'csv'))
      .toBe('export.csv')
    expect(parseFileName({}, 'export', 'csv')).toBe('export.csv')
  })

  it('普通文件名中的字面百分号不被误解码', () => {
    const resp = { headers: { 'content-disposition': 'attachment; filename="100%_report.csv"' } }
    expect(parseFileName(resp, 'export', 'csv')).toBe('100%_report.csv')
  })
})
