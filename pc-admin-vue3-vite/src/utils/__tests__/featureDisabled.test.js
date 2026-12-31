import { describe, expect, it } from 'vitest'
import { isFeatureDisabled } from '../featureDisabled.js'

describe('isFeatureDisabled', () => {
  it('识别 403 权限拒绝', () => {
    expect(isFeatureDisabled({ response: { status: 403 } })).toBe(true)
  })

  it('识别特性关闭的 404 COMMON_470（兼容响应体与顶层 code）', () => {
    expect(isFeatureDisabled({ response: { status: 404, data: { code: 'COMMON_470' } } })).toBe(true)
    expect(isFeatureDisabled({ response: { status: 404 }, code: 'COMMON_470' })).toBe(true)
  })

  it('普通 404 与网络错误不视为功能禁用', () => {
    expect(isFeatureDisabled({ response: { status: 404, data: { code: 'COMMON_404' } } })).toBe(false)
    expect(isFeatureDisabled(new Error('network'))).toBe(false)
    expect(isFeatureDisabled(null)).toBe(false)
  })
})
