// 分页边界纯函数（零依赖）：删除末页最后一条或数据被并发删除后，页码回退到有效范围。

/**
 * 将当前页码钳制到 [1, max(1, ceil(total / size))]。
 * @param {number} page 当前页码
 * @param {number} total 总记录数
 * @param {number} size 每页条数
 * @returns {number} 有效页码
 */
export function clampPage(page, total, size) {
  const safeSize = Number.isInteger(size) && size > 0 ? size : 1
  const maxPage = Math.max(1, Math.ceil(Math.max(0, Number(total) || 0) / safeSize))
  const safePage = Number.isInteger(page) && page > 0 ? page : 1
  return Math.min(safePage, maxPage)
}
