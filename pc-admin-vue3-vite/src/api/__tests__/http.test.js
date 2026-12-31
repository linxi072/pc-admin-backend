import { beforeEach, describe, expect, it, vi } from 'vitest'

const h = vi.hoisted(() => ({ error: null, request: vi.fn() }))
const m = vi.hoisted(() => ({
  clearAuth: vi.fn(),
  closeRealtime: vi.fn(),
  replace: vi.fn(() => Promise.resolve()),
  currentRoute: { value: { fullPath: '/system/user' } }
}))

vi.mock('axios', () => ({
  default: {
    create: () => ({
      interceptors: {
        request: { use: vi.fn() },
        response: { use: vi.fn((_ok, err) => { h.error = err }) }
      },
      request: (cfg) => h.request(cfg)
    })
  }
}))
vi.mock('../../store/auth', () => ({ clearAuth: m.clearAuth }))
vi.mock('../realtime', () => ({ closeRealtime: m.closeRealtime }))
vi.mock('../../router', () => ({ default: { replace: m.replace, currentRoute: m.currentRoute } }))
vi.mock('../../utils/httpError', () => ({ resolveErrorMessage: vi.fn(async () => 'error') }))

import { request, requestRaw } from '../http'

describe('http 拦截器与原始请求通道', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    h.request.mockResolvedValue({ data: 'ok' })
    m.currentRoute.value.fullPath = '/system/user'
  })

  it('requestRaw 透传 signal/validateStatus/responseType 等完整 axios 配置', async () => {
    const controller = new AbortController()
    const validateStatus = () => true
    await requestRaw({
      method: 'GET', url: 'mock/raw-config',
      signal: controller.signal, validateStatus, responseType: 'blob', timeout: 5000
    })
    expect(h.request).toHaveBeenCalledWith(expect.objectContaining({
      method: 'GET', url: 'mock/raw-config',
      signal: controller.signal, validateStatus, responseType: 'blob', timeout: 5000
    }))
  })

  it('request 同样透传 signal/timeout/validateStatus 等完整 axios 配置', async () => {
    const controller = new AbortController()
    const validateStatus = () => true
    await request({
      method: 'POST', url: 'mock/request-config',
      signal: controller.signal, validateStatus, timeout: 8000, onUploadProgress: vi.fn()
    })
    expect(h.request).toHaveBeenCalledWith(expect.objectContaining({
      method: 'POST', url: 'mock/request-config',
      signal: controller.signal, validateStatus, timeout: 8000
    }))
  })

  it('并发 401 只清理一次会话且捕获首次深链作为 redirect', async () => {
    const err = { response: { status: 401 }, config: { url: '/api/system/users' } }
    await Promise.allSettled([h.error(err), h.error(err)])
    await vi.waitFor(() => expect(m.replace).toHaveBeenCalledTimes(1))
    expect(m.clearAuth).toHaveBeenCalledTimes(1)
    expect(m.closeRealtime).toHaveBeenCalledTimes(1)
    expect(m.replace).toHaveBeenCalledWith({ path: '/login', query: { redirect: '/system/user' } })

    // 首次跳转完成后若后续请求仍 401，不得再拼接 /login?redirect=/login?redirect=...
    m.currentRoute.value.fullPath = '/login?redirect=/system/user'
    await Promise.allSettled([h.error(err)])
    await vi.waitFor(() => expect(m.replace).toHaveBeenCalledTimes(2))
    expect(m.replace).toHaveBeenLastCalledWith({ path: '/login', query: {} })
  })

  it('登录接口本身 401 不触发会话清理与跳转', async () => {
    await expect(h.error({ response: { status: 401 }, config: { url: '/api/auth/login' } }))
      .rejects.toBeTruthy()
    expect(m.clearAuth).not.toHaveBeenCalled()
    expect(m.replace).not.toHaveBeenCalled()
  })
})
