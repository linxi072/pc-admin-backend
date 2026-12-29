import { requestRaw } from './http'

// 租户治理通道（M19 正式立项）：跨租户数据总览 / 存量归位 / 跨租户迁移，权限 system:tenant:manage。
// 后端直接返回裸 List/Map（非 Result 包络），须走 requestRaw 取出 data，
// 否则 isSuccessResult 恒为 false，会把已执行的写操作误报为失败。

// 跨租户数据总览：按租户聚合各业务表行数
export const fetchTenantDataOverview = () =>
  requestRaw({ method: 'GET', url: '/api/system/tenants/data-overview' }).then((resp) => resp.data)

// 存量数据归位到目标租户（历史数据 tenant_id 改写）
export const backfillTenantData = (body) =>
  requestRaw({ method: 'POST', url: '/api/system/tenants/backfill', data: body }).then((resp) => resp.data)

// 跨租户数据迁移（tables 空表示全部业务表）
export const reassignTenantData = (body) =>
  requestRaw({ method: 'POST', url: '/api/system/tenants/reassign', data: body }).then((resp) => resp.data)
