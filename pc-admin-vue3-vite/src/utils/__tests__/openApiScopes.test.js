import { describe, it, expect } from 'vitest'
import { splitOpenApiScopes, validateOpenApiScopes } from '../openApiScopes'

describe('openApiScopes', () => {
  it('逗号/分号/空白分隔并去重保序，与后端 parseScopes 一致', () => {
    expect(splitOpenApiScopes('read write;read,order:read\torder:read')).toEqual([
      'read', 'write', 'order:read'
    ])
    expect(splitOpenApiScopes('  ')).toEqual([])
  })

  it('留空放行；去重后不超过 10 个；非法格式报错', () => {
    expect(validateOpenApiScopes('')).toBe('')
    expect(validateOpenApiScopes('read write;read')).toBe('')
    expect(validateOpenApiScopes(Array(11).fill('read').join(','))).toBe('')
    expect(validateOpenApiScopes('a,b,c,d,e,f,g,h,i,j,k')).toBe('授权 scope 不超过 10 个')
    expect(validateOpenApiScopes('Read')).toBe('scope 非法：Read（小写字母开头）')
  })
})
