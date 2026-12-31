/**
 * 识别后端特性开关关闭与权限拒绝，统一供可选功能模块使用。
 *
 * 后端 GlobalExceptionHandler 对未启用的控制器路径（如 /api/system/chaos、
 * /api/system/config-center）返回 HTTP 404 + COMMON_470，而非 403；
 * 仅判断 403 会把禁用态误判为「暂无数据」，并继续展示可点击的操作按钮。
 */
export function isFeatureDisabled(err) {
  if (err?.response?.status === 403) return true
  const code = err?.response?.data?.code ?? err?.code
  return err?.response?.status === 404 && code === 'COMMON_470'
}
