// IconPicker 中文关键字 → Element Plus 图标名映射，与英文名称匹配互补。
// 仅收录 GROUPS 中真实存在的图标名，保证搜索结果与可选项一致。
export const ICON_KEYWORDS = {
  监控: ['Monitor', 'Odometer', 'DataLine', 'DataAnalysis', 'DataBoard', 'Aim', 'Cpu'],
  仪表盘: ['Odometer', 'DataBoard', 'DataAnalysis'],
  用户: ['User', 'UserFilled', 'Avatar', 'OfficeBuilding'],
  组织: ['OfficeBuilding', 'School', 'Briefcase', 'Suitcase'],
  部门: ['OfficeBuilding', 'School', 'Briefcase'],
  定时: ['AlarmClock', 'Timer', 'Stopwatch'],
  计划: ['AlarmClock', 'Timer', 'Stopwatch', 'Calendar'],
  告警: ['Bell', 'Warning', 'WarningFilled'],
  通知: ['Bell', 'Message', 'ChatDotRound', 'Comment'],
  设置: ['Setting', 'SetUp', 'Tools', 'Operation'],
  安全: ['Lock', 'Unlock', 'Key', 'Stamp', 'Warning'],
  权限: ['Lock', 'Unlock', 'Key', 'Stamp'],
  图表: ['PieChart', 'TrendCharts', 'Histogram', 'DataAnalysis', 'DataBoard', 'Sort'],
  报表: ['DataBoard', 'Histogram', 'DataAnalysis', 'Tickets', 'Document'],
  工作流: ['Share', 'Switch', 'Guide', 'Edit', 'MagicStick', 'Rank'],
  流程: ['Share', 'Switch', 'Guide', 'Rank', 'Finished'],
  文件: ['Document', 'Files', 'Folder', 'FolderOpened', 'FolderAdd', 'Collection', 'Notebook', 'Paperclip'],
  文档: ['Document', 'Notebook', 'Reading', 'Collection', 'Tickets'],
  目录: ['Menu', 'Folder', 'FolderOpened', 'Files', 'Grid'],
  搜索: ['Search', 'View'],
  新增: ['Plus', 'CirclePlus', 'FolderAdd', 'EditPen'],
  添加: ['Plus', 'CirclePlus', 'FolderAdd'],
  删除: ['Delete', 'Close', 'CircleClose', 'Minus'],
  编辑: ['Edit', 'EditPen', 'MagicStick'],
  下载: ['Download', 'Bottom'],
  上传: ['Upload', 'Top'],
  刷新: ['Refresh', 'RefreshLeft', 'RefreshRight'],
  提交: ['Check', 'CircleCheck', 'Finished', 'Select'],
  成功: ['CircleCheck', 'Check', 'Finished', 'Select'],
  消息: ['Message', 'Comment', 'ChatDotRound', 'ChatLineRound', 'Phone'],
  聊天: ['ChatDotRound', 'ChatLineRound', 'Message', 'Comment'],
  主题: ['Sunny', 'Moon', 'Sunrise', 'Brush'],
  帮助: ['QuestionFilled', 'InfoFilled', 'Guide'],
  信息: ['InfoFilled', 'QuestionFilled', 'Bell'],
  更多: ['More', 'MoreFilled', 'Operation'],
  收藏: ['Star', 'StarFilled', 'Medal', 'Trophy'],
  设备: ['Cpu', 'Monitor', 'Iphone', 'Platform', 'Printer', 'Camera'],
  位置: ['Location', 'Position', 'Map'],
  财务: ['Wallet', 'Money', 'CreditCard', 'ShoppingCart', 'Goods', 'Coin', 'PriceTag']
}

/**
 * 按中文语义或英文图标名过滤图标列表；空查询返回原列表副本。
 * @param {string[]} names 候选图标名
 * @param {string} query 用户输入
 * @returns {string[]} 命中图标名（保序）
 */
export function matchIconNames(names, query) {
  const list = Array.isArray(names) ? names : []
  const q = String(query || '').trim().toLowerCase()
  if (!q) return list.slice()
  const semantic = new Set()
  for (const [keyword, icons] of Object.entries(ICON_KEYWORDS)) {
    if (keyword.includes(q) || q.includes(keyword)) {
      for (const icon of icons) semantic.add(icon)
    }
  }
  return list.filter((name) => name.toLowerCase().includes(q) || semantic.has(name))
}
