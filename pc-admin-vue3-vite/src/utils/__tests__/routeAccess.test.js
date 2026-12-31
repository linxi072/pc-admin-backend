import { describe, expect, it } from 'vitest'
import { collectAuthorizedPaths, collectAuthorizedPermissions, isRouteAuthorized } from '../routeAccess.js'

const menus = [
  {
    routePath: '/workflow/definition',
    permissionCode: 'workflow:definition:read',
    children: [{ routePath: '/workflow/definition/:id', permissionCode: 'workflow:definition:read' }]
  },
  { routePath: '/system/user', permissionCode: 'system:user:read' }
]

describe('routeAccess', () => {
  it('菜单未加载与已加载为空均 fail-closed，公共页放行', () => {
    expect(isRouteAuthorized({ menus: [], menusLoaded: false, path: '/system/user' })).toBe(false)
    expect(isRouteAuthorized({ menus: [], menusLoaded: true, path: '/system/user' })).toBe(false)
    expect(isRouteAuthorized({ menus: [], menusLoaded: false, path: '/dashboard' })).toBe(true)
    expect(isRouteAuthorized({ menus: [], menusLoaded: true, path: '/dashboard' })).toBe(true)
  })

  it('已授权菜单路径放行，未授权模块拦截', () => {
    expect(collectAuthorizedPaths(menus).has('/system/user')).toBe(true)
    expect(collectAuthorizedPermissions(menus).has('workflow:definition:read')).toBe(true)
    expect(isRouteAuthorized({ menus, menusLoaded: true, path: '/system/user' })).toBe(true)
    expect(isRouteAuthorized({ menus, menusLoaded: true, path: '/cms/article' })).toBe(false)
  })

  it('流程设计器按同模块菜单权限前缀放行，未授权模块不借用', () => {
    expect(isRouteAuthorized({
      menus, menusLoaded: true, path: '/workflow/designer/123', permission: 'workflow:definition:update'
    })).toBe(true)
    expect(isRouteAuthorized({
      menus, menusLoaded: true, path: '/cms/designer/123', permission: 'workflow:definition:update'
    })).toBe(false)
  })

  it('参数详情页仅在上级列表已授权时放行', () => {
    expect(isRouteAuthorized({ menus, menusLoaded: true, path: '/workflow/definition/123' })).toBe(true)
    expect(isRouteAuthorized({ menus, menusLoaded: true, path: '/system/user/123' })).toBe(true)
  })

  it('公共路径 /dashboard 不得作为前缀旁路放行独立子菜单 /dashboard/template', () => {
    const menusWithDashboard = [
      { routePath: '/dashboard', permissionCode: null },
      { routePath: '/system/user', permissionCode: 'system:user:read' }
    ]
    expect(isRouteAuthorized({
      menus: menusWithDashboard, menusLoaded: true,
      path: '/dashboard/template', permission: 'dashboard:template:manage'
    })).toBe(false)
    expect(isRouteAuthorized({
      menus: menusWithDashboard, menusLoaded: true, path: '/dashboard'
    })).toBe(true)
  })

  it('菜单树异常成环时不无限递归', () => {
    const cyclic = { routePath: '/system/user', permissionCode: 'system:user:read' }
    cyclic.children = [cyclic]
    expect(() => collectAuthorizedPaths([cyclic])).not.toThrow()
    expect(() => collectAuthorizedPermissions([cyclic])).not.toThrow()
    expect(collectAuthorizedPaths([cyclic]).has('/system/user')).toBe(true)
  })
})
