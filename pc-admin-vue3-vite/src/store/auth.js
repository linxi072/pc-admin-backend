import { reactive } from 'vue'

const TOKEN_KEY = 'pc_admin_token'
const USER_KEY = 'pc_admin_user'

// 菜单请求代次：登录 / 退出时递增，丢弃旧会话在途响应，防止覆盖新会话菜单
let menusRequestSeq = 0
// 同会话在途菜单请求复用：路由守卫并发导航与布局挂载可能同时调用 loadMenus，
// 不再重复发请求或因代次互相作废导致守卫读到空菜单误跳转
let menusInFlight = null

export const authState = reactive({
  token: localStorage.getItem(TOKEN_KEY) || '',
  username: localStorage.getItem(USER_KEY) || '',
  // 当前登录用户「按角色动态加载」的菜单树（来自 GET /api/system/menus/mine），
  // 驱动侧边栏渲染与路由守卫鉴权；非前端硬编码。
  menus: [],
  // 区分「菜单未加载」与「已加载但无授权」：路由守卫据此 fail-closed
  menusLoaded: false
})

export function isAuthenticated() {
  return !!authState.token
}

// 实时通道会话代次：会话切换与每次新连接递增，用于作废旧会话迟到的异步复位。
// 动态 import 避免与 api/realtime 形成静态循环依赖，代次本身在 store 中同步递增。
let realtimeEpoch = 0

export function nextRealtimeEpoch() {
  return ++realtimeEpoch
}

function resetRealtime() {
  const epoch = ++realtimeEpoch
  import('@/api/realtime').then((m) => m.closeIfEpoch(epoch)).catch(() => {})
}

export function setAuth(token, username) {
  menusRequestSeq++
  menusInFlight = null
  resetRealtime()
  authState.token = token
  authState.username = username || ''
  authState.menus = []
  authState.menusLoaded = false
  localStorage.setItem(TOKEN_KEY, token)
  if (username) localStorage.setItem(USER_KEY, username)
}

export function clearAuth() {
  menusRequestSeq++
  menusInFlight = null
  resetRealtime()
  authState.token = ''
  authState.username = ''
  authState.menus = []
  authState.menusLoaded = false
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(USER_KEY)
}

/**
 * 拉取当前用户的角色菜单树并写入 authState.menus。
 * 采用动态 import 避免与 api/http 形成静态循环依赖（http 内部又引用本 store）。
 *
 * @returns {Promise<Array>} 菜单树（可能为 [])
 */
export function loadMenus() {
  const tokenAtStart = authState.token
  if (menusInFlight && menusInFlight.token === tokenAtStart) {
    return menusInFlight.promise
  }
  const seq = ++menusRequestSeq
  const current = () => seq === menusRequestSeq && tokenAtStart === authState.token
  const promise = (async () => {
    let tree = []
    try {
      const { myMenus } = await import('@/api/menu')
      const data = await myMenus()
      tree = Array.isArray(data) ? data : []
    } catch (e) {
      // 拉取失败（如未登录 / 无菜单权限）降级为空菜单，不阻塞页面
      tree = []
    }
    if (current()) {
      authState.menus = tree
      authState.menusLoaded = true
    }
    // 返回本代次实际解析到的菜单树，避免旧代次先返回时读到仍为空的共享状态
    return tree
  })()
  menusInFlight = { token: tokenAtStart, promise }
  promise.finally(() => {
    if (menusInFlight && menusInFlight.promise === promise) menusInFlight = null
  })
  return promise
}
