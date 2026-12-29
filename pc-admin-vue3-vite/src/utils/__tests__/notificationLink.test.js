import { describe, expect, it } from 'vitest'
import { parseNotificationLink } from '../notificationLink.js'

describe('parseNotificationLink', () => {
  it('解析站内路径与查询参数', () => {
    expect(parseNotificationLink('/system/notice?tab=announcement&id=123'))
      .toEqual({ path: '/system/notice', query: { tab: 'announcement', id: '123' } })
    expect(parseNotificationLink('/system/notice?title=%E6%B6%88%E6%81%AF'))
      .toEqual({ path: '/system/notice', query: { title: '消息' } })
  })

  it('非法 percent 编码不抛 URIError，保留原始片段', () => {
    expect(parseNotificationLink('/system/notice?tab=%E0%A4%A'))
      .toEqual({ path: '/system/notice', query: { tab: '%E0%A4%A' } })
  })

  it('空值、相对路径与协议相对地址回落为消息中心', () => {
    for (const bad of [null, undefined, '', 'system/notice', '//evil.example.com/x',
      '/\\evil.example.com/x', '/system/\tnotice', 'https://evil.example.com', '   ']) {
      expect(parseNotificationLink(bad)).toEqual({ path: '/system/notice', query: {} })
    }
  })
})
