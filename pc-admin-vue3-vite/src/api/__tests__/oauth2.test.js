import { describe, expect, it } from 'vitest'
import {
  buildCodeRedirectUrl,
  buildConsentErrorUrl,
  isValidRedirectUri
} from '../../utils/oauth2Redirect'

describe('OAuth2 redirect_uri 安全校验与回跳构造', () => {
  it('拒绝 userinfo 主机混淆、非 http(s) 协议与 fragment', () => {
    expect(isValidRedirectUri('http://127.0.0.1:8080@evil.com/cb')).toBe(false)
    expect(isValidRedirectUri('https://good.com@evil.com/cb')).toBe(false)
    expect(isValidRedirectUri('javascript:alert(1)')).toBe(false)
    expect(isValidRedirectUri('https://good.com/cb#frag')).toBe(false)
    expect(isValidRedirectUri('http://evil.com/cb')).toBe(false)
    expect(isValidRedirectUri('')).toBe(false)
    expect(isValidRedirectUri(null)).toBe(false)
  })

  it('允许 https 与回环 http 回调', () => {
    expect(isValidRedirectUri('https://client.example.com/cb?a=1')).toBe(true)
    expect(isValidRedirectUri('http://localhost:8080/cb')).toBe(true)
    expect(isValidRedirectUri('http://127.0.0.1:9000/cb')).toBe(true)
    expect(isValidRedirectUri('http://[::1]:8080/cb')).toBe(true)
  })

  it('非法回调地址不构造跳转 URL，合法地址保留既有查询参数', () => {
    expect(buildCodeRedirectUrl('javascript:alert(1)', 'c1', 's1')).toBeNull()
    expect(buildConsentErrorUrl('http://127.0.0.1:8080@evil.com/cb', 's1')).toBeNull()
    expect(buildCodeRedirectUrl('https://a.com/cb?x=1', 'c 1', 's&1'))
      .toBe('https://a.com/cb?x=1&code=c%201&state=s%261')
    expect(buildConsentErrorUrl('https://a.com/cb', 's 1'))
      .toBe('https://a.com/cb?error=access_denied&state=s%201')
  })
})
