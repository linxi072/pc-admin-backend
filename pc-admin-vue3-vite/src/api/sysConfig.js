import { request } from './http'

// GET /api/system/configs -> List<ConfigVO>
export const listConfigs = () =>
  request({ method: 'GET', url: '/api/system/configs' })

// GET /api/system/configs/key/{key} -> ConfigVO（动态读取，后端带缓存）
export const getConfigByKey = (key) =>
  request({ method: 'GET', url: `/api/system/configs/key/${encodeURIComponent(key)}` })

// POST /api/system/configs -> Long (CreateConfigRequest)
export const createConfig = (data) =>
  request({ method: 'POST', url: '/api/system/configs', data })

// PUT /api/system/configs/{id} -> Void (UpdateConfigRequest)
export const updateConfig = (id, data) =>
  request({ method: 'PUT', url: `/api/system/configs/${id}`, data })

// DELETE /api/system/configs/{id}
export const deleteConfig = (id) =>
  request({ method: 'DELETE', url: `/api/system/configs/${id}` })

// GET /api/system/configs/groups -> List<ConfigGroupVO>（M36 按 key 命名空间前缀聚合）
export const listConfigGroups = () =>
  request({ method: 'GET', url: '/api/system/configs/groups' })

// POST /api/system/configs/refresh -> Void（M36 热更新：直改库/参数中心界面调整后无需重启即生效）
export const refreshConfigs = () =>
  request({ method: 'POST', url: '/api/system/configs/refresh' })
