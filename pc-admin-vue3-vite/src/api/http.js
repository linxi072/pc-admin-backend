import axios from 'axios'
import { ElMessage } from 'element-plus'
import { API_BASE } from './config'
import { clearAuth } from '../store/auth'
import { closeRealtime } from './realtime'

import { isSuccessResult, ResultError } from './result'
import { resolveErrorMessage } from '../utils/httpError'
import { HTTP_ERROR_REPORTED, markHttpErrorReported } from '../utils/httpErrorReported'

export { HTTP_ERROR_REPORTED }

const realAxios = axios.create({ baseURL: API_BASE, timeout: 15000 })

// 稳定的设备标识：每个浏览器首次访问时生成并持久化，用于后端「同账号多端登录限制」统计在线设备数。
// 该标识随每个请求经 X-Device-Id 头上报，后端据此区分不同登录设备。
function getDeviceId() {
  let id = localStorage.getItem('pc_admin_device_id')
  if (id) return id
  try {
    id = (typeof crypto !== 'undefined' && crypto.randomUUID)
      ? crypto.randomUUID()
      : 'dev-' + Date.now().toString(36) + Math.random().toString(36).slice(2, 10)
  } catch (e) {
    id = 'dev-' + Date.now().toString(36) + Math.random().toString(36).slice(2, 10)
  }
  localStorage.setItem('pc_admin_device_id', id)
  return id
}

function injectAuthHeaders(cfg) {
  const token = localStorage.getItem('pc_admin_token')
  if (token) cfg.headers.Authorization = `Bearer ${token}`
  if (!cfg.headers['X-Device-Id']) cfg.headers['X-Device-Id'] = getDeviceId()
  // 本地化：把当前语言随每个请求经 ?lang= 上报，后端 LocaleChangeInterceptor 据此切换语言，
  // 使后端异常 / 业务错误消息按用户语言返回（与 GlobalExceptionHandler 本地化对齐）。
  // 合并调用方已有的 params，避免覆盖（如分页 size/page）。
  cfg.params = { ...(cfg.params || {}), lang: 'zh_CN' }
  return cfg
}

/**
 * HTTP 层错误统一处理（realAxios 与 rawAxios 共用）：
 * - 401：清理登录态、关闭实时通道、带 redirect 回跳登录页
 * - 其余：弹出错误提示（调用方 catch 里无需重复提示）
 *
 * 早期 rawAxios 漏配本拦截器，导致下载/导出/导入类请求的 HTTP 错误完全静默，
 * 且 401 不清理登录态（用户卡在死页）。
 */
let authExpiredHandled = false

async function handleHttpError(err) {
  const status = err.response?.status
  // 登录接口本身的 401 是凭据错误提示，不是会话过期，避免跳登录造成 redirect 嵌套
  const isLoginRequest = typeof err.config?.url === 'string' && err.config.url.includes('/api/auth/login')
  if (status === 401 && !isLoginRequest) {
    if (!authExpiredHandled) {
      authExpiredHandled = true
      clearAuth()
      closeRealtime()
      import('../router').then((m) => {
        const current = m.default.currentRoute.value.fullPath
        const redirect = current.startsWith('/login') || current === '/' ? '' : current
        return m.default.replace({ path: '/login', query: redirect ? { redirect } : {} })
      }).finally(() => {
        authExpiredHandled = false
      })
    }
    // 401 已由本层清理会话并跳转登录，标记为已处理避免全局错误边界叠加「页面渲染出错」
    return markHttpErrorReported(err)
  }
  const msg = await resolveErrorMessage(err)
  ElMessage.error(msg)
  return markHttpErrorReported(err)
}

// 请求拦截：注入 JWT 与设备标识
realAxios.interceptors.request.use(injectAuthHeaders)

// 响应拦截：统一拆包 Result<T>{code,message,data}，兼容成功码 "0" 与 0（见 result.js）
realAxios.interceptors.response.use(
  (resp) => {
    const body = resp.data
    if (isSuccessResult(body)) return body.data
    const msg = body?.message || '请求失败'
    ElMessage.error(msg)
    return markHttpErrorReported(new ResultError(msg, body?.code, body?.data))
  },
  handleHttpError
)

/**
 * 统一请求入口：页面与组件获取数据的唯一通道（后端为唯一数据源，前端无任何 mock 分支）。
 *
 * 响应拦截器已拆包 Result<T>{code,message,data}，
 * 因此 API 模块与组件拿到的直接是 data，无需再判 code。
 */
export function request(config) {
  // 与 requestRaw 一致透传完整 axios 配置，避免白名单解构静默丢弃
  // signal / timeout / validateStatus / responseType / onUploadProgress 等设置
  return realAxios.request({ method: 'GET', ...config })
}

// 原始请求通道：不经过「拆包」响应拦截，用于文件下载（blob）等需要原始响应的场景。
// responseType 等调用方显式声明的 axios 配置必须透传——早前白名单式解构只取了
// method/url/params/data/headers，导致调用方传的 responseType: 'blob' 被静默丢弃，
// 文件下载按默认 JSON 解析响应（CSV/ZIP 文本以 string 形式返回），
// 调用方 URL.createObjectURL(string) 直接抛 "Overload resolution failed"。
// 响应错误拦截与 realAxios 共用 handleHttpError：401 清理登录态并跳登录，其余弹提示——
// 早期本通道无错误拦截，下载/导出/导入的 HTTP 失败完全静默。
export const rawAxios = axios.create({ baseURL: API_BASE, timeout: 30000 })

rawAxios.interceptors.request.use(injectAuthHeaders)

rawAxios.interceptors.response.use(
  (resp) => resp,
  handleHttpError
)

export function requestRaw(config) {
  // 透传完整 axios 配置（signal / timeout / validateStatus / onUploadProgress 等），
  // 避免白名单解构静默丢弃调用方配置
  return rawAxios.request({ method: 'GET', ...config })
}
