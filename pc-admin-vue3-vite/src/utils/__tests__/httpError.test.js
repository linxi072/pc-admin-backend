import { describe, expect, it } from 'vitest'
import { resolveErrorMessage } from '../httpError.js'

describe('resolveErrorMessage', () => {
  it('普通 JSON 错误直接读取 message', async () => {
    expect(await resolveErrorMessage({ response: { data: { code: 'COMMON_400', message: '参数非法' } } }))
      .toBe('参数非法')
  })

  it('Blob 型业务错误（下载/导出通道）解析 Result JSON 后返回业务文案', async () => {
    const blob = new Blob([JSON.stringify({ code: 'COMMON_400', message: '导出行数超限' })],
      { type: 'application/json' })
    expect(await resolveErrorMessage({ response: { status: 400, data: blob } }))
      .toBe('导出行数超限')
  })

  it('非 JSON Blob 与无响应异常回落默认文案', async () => {
    const blob = new Blob(['not json'], { type: 'text/plain' })
    expect(await resolveErrorMessage({ response: { status: 500, data: blob }, message: 'Request failed' }))
      .toBe('Request failed')
    expect(await resolveErrorMessage({})).toBe('网络错误')
  })
})
