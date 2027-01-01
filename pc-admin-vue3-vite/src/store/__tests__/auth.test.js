import { beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

const storage = new Map()
vi.stubGlobal('localStorage', {
  getItem: (k) => (storage.has(k) ? storage.get(k) : null),
  setItem: (k, v) => storage.set(k, String(v)),
  removeItem: (k) => storage.delete(k)
})
vi.mock('@/api/menu', () => ({ myMenus: vi.fn() }))

let auth
let myMenus

beforeAll(async () => {
  auth = await import('../auth')
  myMenus = (await import('@/api/menu')).myMenus
  myMenus.mockResolvedValue([])
  // 预热 loadMenus 的动态 import，避免首次转换耗时干扰并发时序断言
  await auth.loadMenus()
})

beforeEach(() => {
  vi.clearAllMocks()
  auth.clearAuth()
})

function deferred() {
  let resolve
  const promise = new Promise((r) => { resolve = r })
  return { promise, resolve }
}

describe('auth 菜单加载并发与会话隔离', () => {
  it('旧会话在途响应不得覆盖新会话菜单', async () => {
    auth.setAuth('tok-A', 'alice')
    const first = deferred()
    myMenus.mockReturnValueOnce(first.promise)
    const p1 = auth.loadMenus()
    // 等待旧请求真正发出，再切换会话发起新请求，保证并发时序确定
    await vi.waitFor(() => expect(myMenus).toHaveBeenCalledTimes(1))

    auth.clearAuth()
    auth.setAuth('tok-B', 'bob')
    const second = deferred()
    myMenus.mockReturnValueOnce(second.promise)
    const p2 = auth.loadMenus()

    second.resolve([{ routePath: '/b' }])
    await p2
    first.resolve([{ routePath: '/a' }])
    await p1

    expect(auth.authState.menus).toEqual([{ routePath: '/b' }])
    expect(auth.authState.menusLoaded).toBe(true)
  })

  it('同会话并发调用只发一次请求且均返回本代次菜单树', async () => {
    auth.setAuth('tok-A', 'alice')
    const pending = deferred()
    myMenus.mockReturnValueOnce(pending.promise)
    const p1 = auth.loadMenus()
    const p2 = auth.loadMenus()
    await vi.waitFor(() => expect(myMenus).toHaveBeenCalledTimes(1))
    expect(p1).toBe(p2)

    pending.resolve([{ routePath: '/a' }])
    expect(await p1).toEqual([{ routePath: '/a' }])
    expect(await p2).toEqual([{ routePath: '/a' }])
    expect(auth.authState.menus).toEqual([{ routePath: '/a' }])
    expect(auth.authState.menusLoaded).toBe(true)
  })

  it('菜单拉取失败降级为空菜单并标记已加载', async () => {
    auth.setAuth('tok-A', 'alice')
    myMenus.mockRejectedValueOnce(new Error('network'))
    await auth.loadMenus()
    expect(auth.authState.menus).toEqual([])
    expect(auth.authState.menusLoaded).toBe(true)
  })
})
