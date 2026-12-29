import { describe, expect, it } from 'vitest'
import { matchIconNames } from '../iconSearch'

const names = ['Monitor', 'Odometer', 'DataLine', 'User', 'UserFilled', 'Setting', 'Search', 'Delete', 'Moon']

describe('IconPicker 中英文搜索', () => {
  it('中文关键字命中语义关联图标', () => {
    expect(matchIconNames(names, '监控')).toEqual(['Monitor', 'Odometer', 'DataLine'])
    expect(matchIconNames(names, '用户')).toEqual(['User', 'UserFilled'])
    expect(matchIconNames(names, '设置')).toEqual(['Setting'])
    expect(matchIconNames(names, '主题')).toEqual(['Moon'])
  })

  it('英文名称与空查询保持原语义', () => {
    expect(matchIconNames(names, '')).toEqual(names)
    expect(matchIconNames(names, 'USER')).toEqual(['User', 'UserFilled'])
    expect(matchIconNames(names, '不存在的关键字')).toEqual([])
  })
})
