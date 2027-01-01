import { beforeEach, describe, expect, it, vi } from 'vitest'

const storage = new Map()
vi.stubGlobal('localStorage', {
  getItem: (k) => (storage.has(k) ? storage.get(k) : null),
  setItem: (k, v) => storage.set(k, String(v)),
  removeItem: (k) => storage.delete(k)
})
vi.stubGlobal('window', { location: { protocol: 'https:', host: 'example.test' } })

class FakeWebSocket {
  static CONNECTING = 0
  static OPEN = 1
  static CLOSING = 2
  static CLOSED = 3
  static instances = []
  constructor(url) {
    this.url = url
    this.readyState = FakeWebSocket.CONNECTING
    FakeWebSocket.instances.push(this)
  }
  close() { this.readyState = FakeWebSocket.CLOSED }
  send() {}
}
vi.stubGlobal('WebSocket', FakeWebSocket)

let realtime
let auth

beforeEach(async () => {
  storage.clear()
  storage.set('pc_admin_token', 'tok-1')
  FakeWebSocket.instances = []
  realtime = await import('../realtime')
  auth = await import('../../store/auth')
  realtime.closeRealtime()
  vi.useFakeTimers()
})

describe('实时 WebSocket 连接实例隔离', () => {
  it('旧连接的迟到 open/close 事件不得干扰新会话连接', () => {
    realtime.initRealtime()
    const first = FakeWebSocket.instances[0]
    expect(first).toBeTruthy()

    realtime.closeRealtime()
    auth.setAuth('tok-2', 'bob')
    realtime.initRealtime()
    const second = FakeWebSocket.instances[1]
    expect(second).toBeTruthy()
    expect(second.url).toContain('token=tok-2')

    // 模拟旧 socket 在关闭队列中的迟到事件
    first.readyState = FakeWebSocket.OPEN
    first.onopen?.()
    first.onclose?.()
    first.onerror?.()

    expect(realtime.getRealtimeState()).toMatchObject({ state: 'connecting' })
    expect(vi.getTimerCount()).toBe(0)
    second.onopen?.()
    expect(realtime.getRealtimeState()).toMatchObject({ state: 'open' })
  })
})
