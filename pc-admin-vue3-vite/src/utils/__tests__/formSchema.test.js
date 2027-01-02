import { describe, it, expect } from 'vitest'
import {
  FIELD_TYPES,
  defaultValueFor,
  visibleFields,
  buildRules,
  validateForm,
  numericBound,
  safeRegExp
} from '../formSchema'

describe('defaultValueFor', () => {
  it('SWITCH 默认 false，选择/数字默认 undefined，其余空串', () => {
    expect(defaultValueFor('SWITCH')).toBe(false)
    expect(defaultValueFor('SELECT')).toBeUndefined()
    expect(defaultValueFor('RADIO')).toBeUndefined()
    expect(defaultValueFor('NUMBER')).toBeUndefined()
    expect(defaultValueFor('INPUT')).toBe('')
    expect(defaultValueFor('DATE')).toBe('')
  })
})

describe('evalVisibility / visibleFields', () => {
  const schema = {
    fields: [
      { key: 'a', label: 'A' }, // 无条件：恒可见
      { key: 'b', label: 'B', visibleWhen: { field: 'a', op: 'eq', value: 'x' } },
      { key: 'c', label: 'C', visibleWhen: { field: 'a', op: 'in', value: ['x', 'y'] } },
      { key: 'd', label: 'D', visibleWhen: { field: 'a', op: 'truthy' } },
      { key: 'e', label: 'E', visibleWhen: { field: 'missing', op: 'eq', value: 1 } }
    ]
  }

  it('eq/in/truthy 操作符按依赖字段求值', () => {
    const model = { a: 'x' }
    expect(visibleFields(schema, model).map((f) => f.key)).toEqual(['a', 'b', 'c', 'd'])
  })

  it('truthy 操作符：非空字符串为真值，字段保持可见', () => {
    const model = { a: 'z' }
    expect(visibleFields(schema, model).map((f) => f.key)).toEqual(['a', 'd'])
  })

  it('依赖字段缺失时 visibleWhen 求值为不可见', () => {
    expect(visibleFields(schema, {}).map((f) => f.key)).toEqual(['a'])
  })
})

describe('buildRules', () => {
  const fields = [
    { key: 'name', label: '名称', type: 'INPUT', required: true, minLength: 2, maxLength: 5 },
    { key: 'age', label: '年龄', type: 'NUMBER', min: 1, max: 120 },
    { key: 'code', label: '编码', type: 'INPUT', pattern: '^[a-z]+$' },
    { key: 'on', label: '开关', type: 'SWITCH', required: true }
  ]

  const runRules = (rules, value) => new Promise((resolve) => {
    const rule = rules[0]
    rule.validator(rule, value, (err) => resolve(err ? err.message : null))
  })

  it('必填字段生成 required 规则且消息内联中文', () => {
    expect(buildRules(fields).name[0]).toMatchObject({ required: true, message: '名称不能为空' })
    expect(buildRules(fields).on[0].message).toBe('请开启开关')
  })

  it('长度校验器：过短/过长分别报错，合法通过', async () => {
    const rules = buildRules(fields)
    const lenRule = rules.name.find((r) => r.validator)
    expect(await runRules([lenRule], 'a')).toContain('至少 2 个字符')
    expect(await runRules([lenRule], 'abc')).toBeNull()
    expect(await runRules([lenRule], 'abcdef')).toContain('不超过 5 个字符')
  })

  it('数字范围校验器：NaN/越界报错，合法通过', async () => {
    const ageRule = buildRules(fields).age[0]
    expect(await runRules([ageRule], 'abc')).toContain('不能为空')
    expect(await runRules([ageRule], '0')).toContain('不能小于 1')
    expect(await runRules([ageRule], '121')).toContain('不能大于 120')
    expect(await runRules([ageRule], '30')).toBeNull()
  })

  it('非法正则不应抛异常而是生成规则缺失', () => {
    const bad = [{ key: 'x', label: 'X', type: 'INPUT', pattern: '([a-z' }]
    expect(buildRules(bad).x).toBeUndefined()
  })

  it('无边界 NUMBER 字段仍生成有限数字校验规则并拒绝 Infinity', async () => {
    const unbounded = buildRules([{ key: 'score', label: '分数', type: 'NUMBER' }]).score
    expect(unbounded).toHaveLength(1)
    expect(await runRules(unbounded, Infinity)).toContain('应为有限数字')
    expect(await runRules(unbounded, -Infinity)).toContain('应为有限数字')
    expect(await runRules(unbounded, 42)).toBeNull()
  })
})

describe('validateForm', () => {
  const schema = {
    fields: [
      { key: 'name', label: '名称', type: 'INPUT', required: true, minLength: 2 },
      { key: 'qty', label: '数量', type: 'NUMBER', min: 1 },
      { key: 'extra', label: '附加', type: 'INPUT', required: true,
        visibleWhen: { field: 'name', op: 'eq', value: 'show' } }
    ]
  }

  it('全部合法时 valid=true 且无错误', () => {
    const r = validateForm({ name: '订单', qty: 3 }, schema)
    expect(r.valid).toBe(true)
    expect(r.errors).toEqual({})
  })

  it('必填/长度/范围错误分别生成中文消息', () => {
    const r = validateForm({ name: 'A', qty: 0 }, schema)
    expect(r.valid).toBe(false)
    expect(r.errors.name).toBe('名称至少 2 个字符')
    expect(r.errors.qty).toBe('数量不能小于 1')
  })

  it('不可见字段不参与校验', () => {
    const r = validateForm({ name: 'hidden', qty: 1 }, schema)
    expect(r.errors.extra).toBeUndefined()
    expect(r.valid).toBe(true)
  })

  it('非 required 字段空值跳过范围校验（不报错）', () => {
    const r = validateForm({ name: '', qty: '' }, schema)
    expect(r.errors.name).toBe('名称不能为空')
    expect(r.errors.qty).toBeUndefined()
  })

  it('字符串数值边界与 buildRules 口径一致，空串不生成 min=0', () => {
    const strSchema = { fields: [{ key: 'qty', label: '数量', type: 'NUMBER', min: '10', max: '20' }] }
    expect(validateForm({ qty: 5 }, strSchema).errors.qty).toBe('数量不能小于 10')
    expect(buildRules(strSchema.fields).qty.length).toBe(1)
    const emptyMin = { fields: [{ key: 'qty', label: '数量', type: 'NUMBER', min: '' }] }
    expect(buildRules(emptyMin.fields).qty).toHaveLength(1)
    expect(numericBound('abc')).toBeUndefined()
  })

  it('非有限数字与非数字输入在离线校验与规则校验中均被拒绝', () => {
    const unbounded = { fields: [{ key: 'qty', label: '数量', type: 'NUMBER' }] }
    expect(validateForm({ qty: Infinity }, unbounded).errors.qty).toBe('数量应为有限数字')
    expect(validateForm({ qty: -Infinity }, unbounded).errors.qty).toBe('数量应为有限数字')
    expect(validateForm({ qty: 'abc' }, unbounded).errors.qty).toBe('数量不能为空')
    expect(validateForm({ qty: 12 }, unbounded).valid).toBe(true)
  })
})

describe('条件数值比较与正则复杂度护栏', () => {
  it('依赖字段为空时 gt/gte 条件不误命中', () => {
    const schema = {
      fields: [
        { key: 'score', label: '分数', type: 'NUMBER' },
        { key: 'detail', label: '详情', type: 'INPUT', visibleWhen: { field: 'score', op: 'gte', value: -1 } }
      ]
    }
    expect(visibleFields(schema, {})).toHaveLength(1)
    expect(visibleFields(schema, { score: null })).toHaveLength(1)
    expect(visibleFields(schema, { score: 0 })).toHaveLength(2)
  })

  it('拒绝灾难性回溯正则与超长模式，允许常规模式', () => {
    expect(safeRegExp('^(a+)+$')).toBeNull()
    expect(safeRegExp('a++')).toBeNull()
    expect(safeRegExp('^(a|a?)+$')).toBeNull()
    expect(safeRegExp('^(a|aa)+$')).toBeNull()
    expect(safeRegExp('^(a+){2,}$')).toBeNull()
    expect(safeRegExp('(a)\\1+')).toBeNull()
    expect(safeRegExp('(?=(a+))a+')).toBeNull()
    expect(safeRegExp('x'.repeat(201))).toBeNull()
    expect(safeRegExp('^[A-Za-z0-9_-]{3,20}$')).not.toBeNull()
    expect(safeRegExp('^1[3-9]\\d{9}$')).not.toBeNull()
    expect(safeRegExp('^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$')).not.toBeNull()
    expect(safeRegExp('^(\\d{3}-)?\\d{8}$')).not.toBeNull()
    const schema = { fields: [{ key: 'name', label: '名称', type: 'INPUT', pattern: '^(a+)+$' }] }
    expect(validateForm({ name: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaa!' }, schema).valid).toBe(true)
  })

  it('超长输入不得绕过 pattern 校验，buildRules 与 validateForm 口径一致', async () => {
    const field = { key: 'code', label: '编码', type: 'TEXTAREA', pattern: '^[a-z]+$', maxLength: 3000 }
    const overlong = 'a'.repeat(2049)
    expect(validateForm({ code: overlong }, { fields: [field] }).errors.code).toBe('编码格式不正确')
    expect(validateForm({ code: 'abc' }, { fields: [field] }).valid).toBe(true)
    const rules = buildRules([field]).code
    expect(rules).toHaveLength(2) // 长度规则 + 正则规则
    const patternRule = rules[1]
    const result = await new Promise((resolve) => patternRule.validator(patternRule, overlong, (err) => resolve(err ? err.message : null)))
    expect(result).toBe('编码格式不正确')
  })
})

describe('FIELD_TYPES', () => {
  it('应覆盖全部 7 种字段类型', () => {
    expect(FIELD_TYPES).toEqual(['INPUT', 'TEXTAREA', 'NUMBER', 'SELECT', 'RADIO', 'SWITCH', 'DATE'])
  })
})
