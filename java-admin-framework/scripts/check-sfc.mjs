#!/usr/bin/env node
/**
 * check-sfc.mjs：单文件组件（SFC）基础门禁（重刻版）。
 *
 * 用法：node scripts/check-sfc.mjs <file.vue> [...]
 *
 * 检查项：
 * S1 必须包含 <template> 与 <script> 块；
 * S2 script 块必须为 <script setup> 组合式 API；
 * S3 不得 import vue-i18n / useI18n（i18n 已移除，见 V1.0.9）；
 * S4 不得存在遗留独立 t('...') 调用（tx(...) 静态字典调用除外）；
 * S5 带分页的视图不得在筛选框回车事件中直接调用 load*（须经重置 page=1 的查询处理函数）。
 *
 * 退出码：0 通过；1 存在违规（阻断）。
 */
import { readFileSync } from "node:fs";
import { stripVueComments } from "./gate-js-lib.mjs";

const files = process.argv.slice(2);
if (files.length === 0) {
  console.error("[check-sfc] 未指定文件。用法：node scripts/check-sfc.mjs <file.vue> [...]");
  process.exit(1);
}

let failures = 0;
for (const file of files) {
  let text;
  try {
    text = readFileSync(file, "utf8");
  } catch (e) {
    console.error(`[FAIL] ${file}: 无法读取（${e.message}）`);
    failures++;
    continue;
  }
  const rel = file;
  const stripped = stripVueComments(text);
  if (!/<template[\s>]/.test(text)) { console.error(`[FAIL] ${rel}: S1 缺少 <template> 块`); failures++; }
  if (!/<script[\s>]/.test(text)) { console.error(`[FAIL] ${rel}: S1 缺少 <script> 块`); failures++; }
  else if (!/<script\s+setup[\s>]/.test(text)) { console.error(`[FAIL] ${rel}: S2 script 块未使用 <script setup>`); failures++; }
  if (/from\s+['"]vue-i18n['"]/.test(stripped) || /useI18n\s*\(/.test(stripped)) {
    console.error(`[FAIL] ${rel}: S3 引用已移除的 vue-i18n/useI18n`);
    failures++;
  }
  // 独立 t('...')：\bt\( 且不匹配 tx(
  const tCall = /(^|[^\w$.])t\(\s*['"][^'"]+['"]/.test(stripped);
  if (tCall) { console.error(`[FAIL] ${rel}: S4 遗留独立 t('...') 调用（应内联中文或改 tx 静态字典）`); failures++; }
  const template = text.match(/<template[\s>][\s\S]*?<\/template>/)?.[0] || "";
  if (/v-model:current-page/.test(template)) {
    for (const m of template.matchAll(/@keyup\.enter="(load[A-Za-z0-9_]*)"/g)) {
      console.error(`[FAIL] ${rel}: S5 分页筛选回车事件直接调用 ${m[1]}（未重置 page=1）`);
      failures++;
    }
  }
}

if (failures > 0) {
  console.error(`[check-sfc] EXIT=1（${failures} 处违规）`);
  process.exit(1);
}
console.log(`[check-sfc] EXIT=0（${files.length} 个文件通过）`);
