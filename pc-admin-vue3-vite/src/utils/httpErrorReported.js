// 标记「HTTP 拦截器已弹出 ElMessage.error」的异常，独立无依赖模块供 main.js 与 http.js 共享，
// 避免全局错误边界静态引入 axios 而抬高首屏包体。

export const HTTP_ERROR_REPORTED = Symbol.for('pc-admin.http-error-reported')

/**
 * 打上已提示标记并以拒绝态返回，供 axios 响应拦截器直接 return。
 * 模板 @click 调用 async 方法且未 catch 时，拒绝会冒泡到 window.unhandledrejection；
 * 全局错误边界据此跳过重复「页面渲染出错」通知（仅保留诊断日志）。
 *
 * @param {*} err 原始异常
 * @returns {Promise<never>}
 */
export function markHttpErrorReported(err) {
  if (err != null && typeof err === 'object') {
    err[HTTP_ERROR_REPORTED] = true
  }
  return Promise.reject(err)
}
