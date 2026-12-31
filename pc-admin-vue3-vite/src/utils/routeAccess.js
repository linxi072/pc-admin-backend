/**
 * 前端路由菜单范围鉴权（纯函数，可离线单测）。
 *
 * 一律 fail-closed：菜单尚未加载或已加载但为空时均拒绝受保护业务路由，
 * 由路由守卫先 await loadMenus() 再调用本函数，避免首屏/硬刷新绕过鉴权。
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
  if (ALWAYS_ALLOWED.has(path)) return true
  // 菜单未加载时 fail-closed：由守卫等待 loadMenus 完成后再判定
  if (!menusLoaded) return false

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

  // 目标路由声明了权限码时，放行前必须命中同资源前缀的已授权菜单权限，
  // 避免独立子菜单（如 /dashboard/template）借公共上级 /dashboard 的前缀旁路进入。
  if (permission) {
    const targetPrefix = prefixOf(permission)
    if (!targetPrefix || ![...perms].some((p) => prefixOf(p) === targetPrefix)) {
      return false
    }
  }

  // 带路径参数的详情页（如 /workflow/definition/:id）仅在其上级列表路由已授权时放行；
  // ALWAYS_ALLOWED 公共路径不参与前缀展开，防止其成为独立子菜单的鉴权跳板。
  return [...paths].some((p) => p && p !== '/' && !ALWAYS_ALLOWED.has(p)
    && path.startsWith(`${p}/`))
}
