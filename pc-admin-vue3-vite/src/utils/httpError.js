/**
 * 解析 HTTP 错误响应中的业务提示文案。
 * 下载/导出/导入通道使用 responseType: 'blob'，4xx/5xx 时后端 Result JSON 以 Blob 返回，
 * 直接读取 err.response.data.message 会得到 undefined，需先读取文本再解析 JSON。
 */
export async function resolveErrorMessage(err) {
  const data = err?.response?.data
  if (typeof Blob !== 'undefined' && data instanceof Blob) {
    try {
      const parsed = JSON.parse(await data.text())
      if (parsed && typeof parsed.message === 'string' && parsed.message) {
        return parsed.message
      }
    } catch {
      // 非 JSON 的二进制错误响应，回落默认文案
    }
  }
  return data?.message || err?.message || '网络错误'
}
