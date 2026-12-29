#!/usr/bin/env node
/**
 * 前端产物体积预算门禁（P2-5 治理）：
 * 读取 pc-admin-vue3-vite/dist/index.html 的模块入口与 modulepreload，
 * 校验首屏 JS、最大单 chunk 与全量 JS 总量是否超出预算，防止性能回归。
 *
 * 用法（在 java-admin-framework/ 或仓库根执行均可）：
 *   node java-admin-framework/scripts/check-bundle-budget.mjs
 * 退出码：0 通过；1 超预算。
 */
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const SCRIPTS_DIR = path.dirname(fileURLToPath(import.meta.url))
const DIST_DIR = path.resolve(SCRIPTS_DIR, '..', '..', 'pc-admin-vue3-vite', 'dist')
const ASSETS_DIR = path.join(DIST_DIR, 'assets')

const BUDGET = {
  initialJs: 1536 * 1024,   // 1.5 MiB：首屏入口 + modulepreload JS
  singleChunk: 1024 * 1024, // 1.0 MiB：单个 JS chunk
  totalJs: 3584 * 1024      // 3.5 MiB：全部 JS chunk
}

const kib = (bytes) => `${(bytes / 1024).toFixed(1)} KiB`
const mib = (bytes) => `${(bytes / 1024 / 1024).toFixed(2)} MiB`

function fail(message) {
  console.error(`[FAIL] ${message}`)
  process.exitCode = 1
}

const htmlPath = path.join(DIST_DIR, 'index.html')
if (!fs.existsSync(htmlPath) || !fs.existsSync(ASSETS_DIR)) {
  fail(`未找到前端构建产物：${DIST_DIR}（请先执行 npm run build）`)
  process.exit(1)
}

const html = fs.readFileSync(htmlPath, 'utf8')
const initialFiles = [...new Set([...html.matchAll(/(?:src|href)="([^"]+\.js)"/g)].map((m) => path.basename(m[1])))]
let missingInitial = false
const initialBytes = initialFiles.reduce((sum, name) => {
  const file = path.join(ASSETS_DIR, name)
  if (!fs.existsSync(file)) {
    fail(`index.html 引用的首屏 JS 产物缺失：${name}`)
    missingInitial = true
    return sum
  }
  return sum + fs.statSync(file).size
}, 0)
if (missingInitial) process.exit(1)

const allJs = fs.readdirSync(ASSETS_DIR).filter((name) => name.endsWith('.js'))
const sizes = allJs.map((name) => ({ name, bytes: fs.statSync(path.join(ASSETS_DIR, name)).size }))
const totalBytes = sizes.reduce((sum, item) => sum + item.bytes, 0)
const largest = sizes.reduce((a, b) => (b.bytes > a.bytes ? b : a), { name: '-', bytes: 0 })

console.log(`[bundle-budget] 首屏 JS ${kib(initialBytes)} / ${kib(BUDGET.initialJs)}（${initialFiles.length} 个文件）`)
console.log(`[bundle-budget] 最大单 chunk ${kib(largest.bytes)} / ${kib(BUDGET.singleChunk)}（${largest.name}）`)
console.log(`[bundle-budget] 全量 JS ${mib(totalBytes)} / ${mib(BUDGET.totalJs)}（${allJs.length} 个文件）`)

if (initialBytes > BUDGET.initialJs) fail('首屏 JS 超出预算')
if (largest.bytes > BUDGET.singleChunk) fail('单 chunk 超出预算')
if (totalBytes > BUDGET.totalJs) fail('全量 JS 超出预算')

if (process.exitCode) {
  console.error('[bundle-budget] EXIT=1（存在体积预算违规）')
} else {
  console.log('[bundle-budget] EXIT=0')
}
