import { afterEach, describe, expect, it, vi } from 'vitest'
import { logError, logWarn } from '../logger'

describe('统一日志脱敏', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('脱敏 Bearer 令牌与 Authorization 请求头', () => {
    const spy = vi.spyOn(console, 'error').mockImplementation(() => {})
    const jwt = 'eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c'
    const err = new Error(`请求失败 Authorization: Bearer ${jwt}`)
    err.config = { headers: { Authorization: `Bearer ${jwt}` } }
    err.response = { status: 401, config: { headers: { Authorization: `Bearer ${jwt}` } } }
    logError('[请求异常]', err)
    const output = JSON.stringify(spy.mock.calls)
    expect(output).not.toContain(jwt)
    expect(output).not.toContain('Bearer eyJ')
    expect(output).toContain('[REDACTED]')
    expect(output).toContain('401')
  })

  it('脱敏敏感键、查询参数与嵌套对象，不泄露原始令牌', () => {
    const spy = vi.spyOn(console, 'warn').mockImplementation(() => {})
    logWarn('调试', {
      Authorization: 'Bearer secret-token-value',
      query: '/oauth2/consent?consent_token=abc123&state=ok',
      nested: { access_token: 'xyz', message: 'token=plaintext123' }
    })
    const output = JSON.stringify(spy.mock.calls)
    expect(output).not.toContain('secret-token-value')
    expect(output).not.toContain('abc123')
    expect(output).not.toContain('xyz')
    expect(output).not.toContain('plaintext123')
    expect(output).toContain('state=ok')
  })
})
