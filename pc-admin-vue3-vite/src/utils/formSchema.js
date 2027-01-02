// 低代码表单 Schema 纯函数工具（零依赖，可被 node:test 直接单测）。
//
// 与后端 FormSchemaRules（白名单字段类型与校验语义）保持单一事实来源：
// - 校验规则同时供 DynamicForm 渲染与 validateForm 离线校验；
// - 条件可见性 evalVisibility 同时决定字段是否渲染与是否参与校验；
// - 全部逻辑不依赖 Vue / DOM，便于前后端契约一致性测试。

/** 受支持的字段类型白名单（与后端 FormSchemaRules 对齐）。 */
export const FIELD_TYPES = ['INPUT', 'TEXTAREA', 'NUMBER', 'SELECT', 'RADIO', 'SWITCH', 'DATE']

/** 条件可见性支持的运算符。 */
export const VISIBILITY_OPS = ['eq', 'ne', 'in', 'gt', 'lt', 'gte', 'lte', 'truthy', 'falsy']

const MAX_PATTERN_LENGTH = 200
const MAX_PATTERN_INPUT_LENGTH = 2048

/** 解析从 idx 起始的量词 token（+ * ? {m} {m,} {m,n}），返回结束下标；非量词返回 -1。 */
function quantifierEnd(pattern, idx) {
  const c = pattern[idx]
  if (c === '+' || c === '*' || c === '?') return idx + 1
  if (c !== '{') return -1
  const m = /^\{(\d+)(?:,(\d*))?\}/.exec(pattern.slice(idx))
  return m ? idx + m[0].length : -1
}

/** 可变量词（重复次数不固定）是歧义回溯的根源之一；固定 {n} 不是。 */
function isVariableQuantifier(token) {
  if (token === '+' || token === '*' || token === '?') return true
  const m = /^\{(\d+)(?:,(\d*))?\}$/.exec(token)
  if (!m) return false
  const min = Number(m[1])
  const max = m[2] === undefined ? min : m[2] === '' ? Infinity : Number(m[2])
  return max !== min
}

/**
 * 静态识别潜在灾难性回溯（ReDoS）模式，保守拒绝：
 * 反向引用、环视/复杂断言、连续量词，以及作用在「变长分组」上的量词
 * （含嵌套量词 (a+)+、歧义交替 (a|a?)+ / (a|aa)+）。
 * @param {string} pattern
 * @returns {boolean}
 */
export function hasReDoSRisk(pattern) {
  if (typeof pattern !== 'string' || !pattern) return false
  const frames = [{ variable: false, branchLen: 0, lengths: [] }]
  let inClass = false
  for (let i = 0; i < pattern.length; i++) {
    const c = pattern[i]
    if (c === '\\') {
      const next = pattern[i + 1]
      if (next === undefined) return true
      // \1..\9 与 \k<name> 反向引用
      if ((next >= '1' && next <= '9') || next === 'k') return true
      i++
      frames.at(-1).branchLen++
      continue
    }
    if (inClass) {
      if (c === ']') inClass = false
      continue
    }
    if (c === '[') {
      inClass = true
      frames.at(-1).branchLen++
      continue
    }
    if (c === '(') {
      if (pattern[i + 1] === '?') return true // 环视等复杂断言一律拒绝
      frames.push({ variable: false, branchLen: 0, lengths: [] })
      continue
    }
    if (c === ')') {
      if (frames.length === 1) return true
      const group = frames.pop()
      group.lengths.push(group.branchLen)
      const variable = group.variable || new Set(group.lengths).size > 1
      const parent = frames.at(-1)
      parent.variable = parent.variable || variable
      parent.branchLen++
      const end = quantifierEnd(pattern, i + 1)
      if (end !== -1) {
        const token = pattern.slice(i + 1, end)
        // 变长分组上的量词存在指数级拆分歧义：(a+)+ / (a|a?)+ / (a|aa)+
        if (variable && token !== '{1}') return true
        if (quantifierEnd(pattern, end) !== -1) return true // 连续量词
        i = end - 1
      }
      continue
    }
    if (c === '|') {
      const f = frames.at(-1)
      f.lengths.push(f.branchLen)
      f.branchLen = 0
      continue
    }
    const end = quantifierEnd(pattern, i)
    if (end !== -1) {
      if (quantifierEnd(pattern, end) !== -1) return true // 连续量词 a++ / a{2}+
      frames.at(-1).variable = frames.at(-1).variable || isVariableQuantifier(pattern.slice(i, end))
      i = end - 1
      continue
    }
    frames.at(-1).branchLen++
  }
  return inClass || frames.length !== 1
}

/** 构造安全的字段正则：拒绝超长与潜在回溯模式（ReDoS），非法返回 null。 */
export function safeRegExp(pattern) {
  if (typeof pattern !== 'string' || !pattern || pattern.length > MAX_PATTERN_LENGTH) return null
  if (hasReDoSRisk(pattern)) return null
  try {
    return new RegExp(pattern)
  } catch (e) {
    return null
  }
}

/**
 * 字段默认初始值（与 DynamicForm 既有规则一致）。
 * @param {string} type
 * @returns {*}
 */
export function defaultValueFor(type) {
  if (type === 'SWITCH') return false
  if (type === 'SELECT' || type === 'RADIO' || type === 'NUMBER') return undefined
  return ''
}

/** 统一解析数值边界：仅有限数字或非空数字字符串生效，避免空串被 Number('') 误判为 0。 */
export function numericBound(raw) {
  if (raw === undefined || raw === null || raw === '') return undefined
  const n = typeof raw === 'number' ? raw : Number(raw)
  return Number.isFinite(n) ? n : undefined
}

function isBlank(value, type) {
  if (type === 'SWITCH') return value !== true
  if (value === undefined || value === null) return true
  if (typeof value === 'string') return value.trim().length === 0
  if (Array.isArray(value)) return value.length === 0
  return false
}

function isTruthy(v) {
  if (v === undefined || v === null || v === '') return false
  if (v === false) return false
  if (v === 0) return false
  if (Array.isArray(v)) return v.length > 0
  if (typeof v === 'string') return v.trim().length > 0
  return true
}

/**
 * 评估单个字段的条件可见性。
 * 无条件（无 visibleWhen 或缺失依赖字段）时恒为可见。
 * @param {{visibleWhen?: {field?: string, op?: string, value?: *}}} field
 * @param {Object} model 当前表单数据
 * @returns {boolean}
 */
export function evalVisibility(field, model) {
  const cond = field && field.visibleWhen
  if (!cond || !cond.field) return true
  const actual = model ? model[cond.field] : undefined
  const expect = cond.value
  switch (cond.op) {
    case 'eq':
      return String(actual) === String(expect)
    case 'ne':
      return String(actual) !== String(expect)
    case 'in': {
      const arr = Array.isArray(expect)
        ? expect.map(String)
        : String(expect ?? '').split(',').map((s) => s.trim()).filter(Boolean)
      return arr.includes(String(actual))
    }
    case 'gt':
    case 'lt':
    case 'gte':
    case 'lte':
      return numericCompare(actual, expect, cond.op)
    case 'truthy':
      return isTruthy(actual)
    case 'falsy':
      return !isTruthy(actual)
    default:
      return true
  }
}

/** 数值比较前判空并要求有限数字，避免 Number(null)===0 使空值误命中 gt/gte 条件 */
function numericCompare(actual, expect, op) {
  if (actual == null || actual === '' || expect == null || expect === '') return false
  const a = Number(actual)
  const b = Number(expect)
  if (!Number.isFinite(a) || !Number.isFinite(b)) return false
  switch (op) {
    case 'gt': return a > b
    case 'lt': return a < b
    case 'gte': return a >= b
    case 'lte': return a <= b
    default: return false
  }
}

/**
 * 返回当前应渲染（可见）的字段列表。
 * @param {{fields?: Array}} schema
 * @param {Object} model
 * @returns {Array}
 */
export function visibleFields(schema, model) {
  const fields = schema && Array.isArray(schema.fields) ? schema.fields : []
  return fields.filter((f) => evalVisibility(f, model))
}

/**
 * 由字段清单生成 element-plus 校验规则（供 el-form :rules 使用）。
 * 支持：必填、长度（INPUT/TEXTAREA）、数字范围（NUMBER）、正则（INPUT/TEXTAREA）。
 * @param {Array} fields
 * @returns {Object} { [key]: Array<Rule> }
 */
export function buildRules(fields) {
  const out = {}
  for (const f of fields) {
    const list = []
    if (f.required) {
      const msg = f.type === 'SWITCH'
        ? `请开启${f.label}`
        : `${f.label}不能为空`
      list.push({ required: true, message: msg, trigger: f.type === 'SWITCH' ? 'change' : 'blur' })
    }
    const min = Number.isInteger(f.minLength) ? f.minLength : undefined
    const max = Number.isInteger(f.maxLength) ? f.maxLength : undefined
    if ((min !== undefined || max !== undefined) && (f.type === 'INPUT' || f.type === 'TEXTAREA')) {
      list.push({ validator: makeLengthValidator(f, min, max), trigger: 'blur' })
    }
    const nmin = numericBound(f.min)
    const nmax = numericBound(f.max)
    if (f.type === 'NUMBER') {
      list.push({ validator: makeNumberRangeValidator(f, nmin, nmax), trigger: 'blur' })
    }
    if (f.pattern && (f.type === 'INPUT' || f.type === 'TEXTAREA')) {
      const re = safeRegExp(f.pattern)
      if (re) {
        list.push({
          validator: (rule, value, cb) => {
            if (value == null || value === '') return cb()
            // 超长输入不得静默跳过正则校验，否则 maxLength > 2048 的字段可绕过格式约束
            const text = String(value)
            if (text.length > MAX_PATTERN_INPUT_LENGTH
              || !re.test(text)) {
              return cb(new Error(`${f.label}格式不正确`))
            }
            cb()
          },
          trigger: 'blur'
        })
      }
    }
    if (list.length) out[f.key] = list
  }
  return out
}

function makeLengthValidator(f, min, max) {
  return (rule, value, cb) => {
    const len = value == null ? 0 : String(value).length
    if (min !== undefined && len < min) return cb(new Error(`${f.label}至少 ${min} 个字符`))
    if (max !== undefined && len > max) return cb(new Error(`${f.label}不超过 ${max} 个字符`))
    cb()
  }
}

function makeNumberRangeValidator(f, nmin, nmax) {
  return (rule, value, cb) => {
    if (value == null || value === '') return cb()
    const n = Number(value)
    if (Number.isNaN(n)) return cb(new Error(`${f.label}不能为空`))
    // Infinity / -Infinity 不是合法 JSON 数值，提交后会被后端判为非法，前端先拦住
    if (!Number.isFinite(n)) return cb(new Error(`${f.label}应为有限数字`))
    if (nmin !== undefined && n < nmin) return cb(new Error(`${f.label}不能小于 ${nmin}`))
    if (nmax !== undefined && n > nmax) return cb(new Error(`${f.label}不能大于 ${nmax}`))
    cb()
  }
}

/**
 * 离线校验整个 model（与 buildRules 语义一致，但返回结构化错误便于调用方精细处理）。
 * 不可见字段不参与校验。
 * @param {Object} model
 * @param {{fields?: Array}} schema
 * @returns {{valid: boolean, errors: Object}}
 */
export function validateForm(model, schema) {
  const errors = {}
  const fields = schema && Array.isArray(schema.fields) ? schema.fields : []
  for (const f of fields) {
    if (!evalVisibility(f, model)) continue
    const value = model ? model[f.key] : undefined
    const label = f.label || f.key
    if (f.required) {
      if (isBlank(value, f.type)) {
        errors[f.key] = `${label}不能为空`
        continue
      }
    }
    if (isBlank(value, f.type)) continue
    if (f.type === 'INPUT' || f.type === 'TEXTAREA') {
      const len = String(value).length
      if (Number.isInteger(f.minLength) && len < f.minLength) {
        errors[f.key] = `${label}至少 ${f.minLength} 个字符`
        continue
      }
      if (Number.isInteger(f.maxLength) && len > f.maxLength) {
        errors[f.key] = `${label}不超过 ${f.maxLength} 个字符`
        continue
      }
    }
    if (f.type === 'NUMBER') {
      const n = Number(value)
      if (Number.isNaN(n)) {
        errors[f.key] = `${label}不能为空`
        continue
      }
      if (!Number.isFinite(n)) {
        errors[f.key] = `${label}应为有限数字`
        continue
      }
      const nmin = numericBound(f.min)
      const nmax = numericBound(f.max)
      if (nmin !== undefined && n < nmin) {
        errors[f.key] = `${label}不能小于 ${nmin}`
        continue
      }
      if (nmax !== undefined && n > nmax) {
        errors[f.key] = `${label}不能大于 ${nmax}`
        continue
      }
    }
    if ((f.type === 'INPUT' || f.type === 'TEXTAREA') && f.pattern) {
      const re = safeRegExp(f.pattern)
      const text = String(value)
      if (re && (text.length > MAX_PATTERN_INPUT_LENGTH || !re.test(text))) {
        errors[f.key] = `${label}格式不正确`
        continue
      }
    }
  }
  return { valid: Object.keys(errors).length === 0, errors }
}
