import { beforeEach, describe, expect, it, vi } from 'vitest'

const pingMock = vi.fn()
vi.mock('@/api/connectivity', () => ({ ping: () => pingMock() }))

import { useConnectivity } from '../connectivity.js'

describe('useConnectivity', () => {
  beforeEach(() => {
    pingMock.mockReset()
    useConnectivity().stop()
  })

  it('探测成功且时钟/语言一致时状态为 ok', async () => {
    pingMock.mockResolvedValue({
      serverTime: new Date().toISOString(),
      receivedLocale: 'zh-CN',
      framework: 'scaffold'
    })
    const c = useConnectivity()
    await c.refresh()
    expect(c.status.value).toBe('ok')
    expect(c.lastError.value).toBe('')
    expect(c.localeMismatch.value).toBe(false)
  })

  it('兼容下划线形式的 zh_CN 语言标签', async () => {
    pingMock.mockResolvedValue({
      serverTime: new Date().toISOString(),
      receivedLocale: 'zh_CN',
      framework: 'scaffold'
    })
    const c = useConnectivity()
    await c.refresh()
    expect(c.status.value).toBe('ok')
    expect(c.localeMismatch.value).toBe(false)
  })

  it('语言协商不一致时降级为 degraded', async () => {
    pingMock.mockResolvedValue({
      serverTime: new Date().toISOString(),
      receivedLocale: 'en-US',
      framework: 'scaffold'
    })
    const c = useConnectivity()
    await c.refresh()
    expect(c.status.value).toBe('degraded')
    expect(c.localeMismatch.value).toBe(true)
  })

  it('探测失败达到连续失败阈值时判定 offline，成功后再失败仍可恢复 offline', async () => {
    pingMock.mockRejectedValueOnce(new Error('network down'))
    const c = useConnectivity()
    await c.refresh()
    expect(c.status.value).toBe('offline')
    expect(c.lastError.value).toBe('network down')

    pingMock.mockResolvedValueOnce({
      serverTime: new Date().toISOString(),
      receivedLocale: 'zh-CN',
      framework: 'scaffold'
    })
    await c.refresh()
    expect(c.status.value).toBe('ok')

    pingMock.mockRejectedValueOnce(new Error('network down again'))
    await c.refresh()
    expect(c.status.value).toBe('offline')
  })
})
