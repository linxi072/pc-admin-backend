import { describe, it, expect } from 'vitest'
import { clampPage } from '../pagination'

describe('clampPage', () => {
  it('页码在有效范围内时保持不变', () => {
    expect(clampPage(2, 25, 10)).toBe(2)
    expect(clampPage(3, 30, 10)).toBe(3)
  })

  it('删除末页最后一条后回退到新的末页', () => {
    expect(clampPage(3, 20, 10)).toBe(2)
    expect(clampPage(2, 1, 10)).toBe(1)
  })

  it('空结果或非法参数回落第 1 页', () => {
    expect(clampPage(5, 0, 10)).toBe(1)
    expect(clampPage(0, 50, 10)).toBe(1)
    expect(clampPage(NaN, 50, 10)).toBe(1)
    expect(clampPage(3, 50, 0)).toBe(3)
    expect(clampPage(3, null, undefined)).toBe(1)
  })
})
