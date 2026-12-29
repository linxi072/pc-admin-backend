/**
 * 前端路由菜单范围鉴权（纯函数，可离线单测）。
 *
 * 区分「菜单尚未加载」与「菜单已加载但为空」：前者放行首屏以避免误拦截，
 * 后者按 fail-closed 拒绝所有受保护业务路由，避免鉴权失效。
 */

export function collectAuthorizedPaths(menus) {
  const set = new Set()
  const seen = new Set()
  const walk = (nodes) => {
    for (const n of nodes || []) {
      if (!n || typeof n !== 'object' || seen.has(n)) continue
      seen.add(n)
      if (n.routePath) set.add(n.routePath)
      walk(n.children)
    }
  }
  walk(menus)
  return set
}

export function collectAuthorizedPermissions(menus) {
  const set = new Set()
  const seen = new Set()
  const walk = (nodes) => {
    for (const n of nodes || []) {
      if (!n || typeof n !== 'object' || seen.has(n)) continue
      seen.add(n)
      if (n.permissionCode) set.add(n.permissionCode)
      walk(n.children)
    }
  }
  walk(menus)
  return set
}

const ALWAYS_ALLOWED = new Set(['/', '/dashboard', '/profile'])
const prefixOf = (code) => (code ? String(code).split(':').slice(0, 2).join(':') : '')
const moduleOf = (path) => (path ? String(path).split('/').filter(Boolean)[0] || '' : '')

/**
 * 判断目标路由是否在当前用户菜单授权范围内。
 *
 * @param {{menus: Array, menusLoaded: boolean, path: string, permission?: string}} input
 * @returns {boolean}
 */
export function isRouteAuthorized({ menus, menusLoaded, path, permission }) {
  // 菜单尚未加载完成（首屏/刷新瞬间）时不拦截，避免误跳工作台
  if (!menusLoaded) return true
  if (ALWAYS_ALLOWED.has(path)) return true

  const paths = collectAuthorizedPaths(menus)
  const perms = collectAuthorizedPermissions(menus)
  if (paths.has(path)) return true

  const targetModule = moduleOf(path)
  const sameModuleAuthorized = [...paths].some((p) => moduleOf(p) === targetModule)

  // 参数化详情页 / 设计器页：上级列表路由已授权，且目标权限与菜单权限同资源前缀
  if (sameModuleAuthorized && permission) {
    const targetPrefix = prefixOf(permission)
    if (targetPrefix && [...perms].some((p) => prefixOf(p) === targetPrefix)) {
      return true
    }
  }

  // 带路径参数的详情页（如 /workflow/definition/:id）仅在其上级列表路由已授权时放行
  return [...paths].some((p) => p && p !== '/' && path.startsWith(`${p}/`))
}
