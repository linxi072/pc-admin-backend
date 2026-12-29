/**
 * gate-js-lib.mjs：前端门禁脚本共享的词法工具。
 *
 * 所有剥离函数保持「等长空白替换」以保留行号与列偏移，避免误报/漏报。

 */

/**
 * 字符串感知的 JS 注释剥离：将 // 与 /* *\/ 注释等非换行字符替换为空格，
 * 字符串/模板字面量内部的 //、/* 不视作注释（避免提前截断后续代码造成静默放行）。
 */
export function stripJsComments(text) {
  let out = "";
  let quote = null;
  let i = 0;
  const n = text.length;
  while (i < n) {
    const c = text[i];
    if (quote !== null) {
      out += c;
      if (c === "\\" && i + 1 < n) {
        out += text[i + 1];
        i += 2;
        continue;
      }
      if (c === quote) quote = null;
      i++;
      continue;
    }
    if (c === "'" || c === '"' || c === "`") {
      quote = c;
      out += c;
      i++;
      continue;
    }
    if (c === "/" && text[i + 1] === "/") {
      while (i < n && text[i] !== "\n") {
        out += " ";
        i++;
      }
      continue;
    }
    if (c === "/" && text[i + 1] === "*") {
      out += "  ";
      i += 2;
      while (i < n && !(text[i] === "*" && text[i + 1] === "/")) {
        out += text[i] === "\n" ? "\n" : " ";
        i++;
      }
      if (i < n) {
        out += "  ";
        i += 2;
      }
      continue;
    }
    out += c;
    i++;
  }
  return out;
}

/** Vue 单文件组件分块注释剥离：<template> 仅剥离 HTML 注释，<script>/<style> 按 JS 词法剥离。 */
export function stripVueComments(text) {
  return text.replace(/<(template|script|style)\b[^>]*>([\s\S]*?)<\/\1>/g, (match, tag, body) => {
    const stripped = tag === "template"
      ? body.replace(/<!--[\s\S]*?-->/g, (c) => c.replace(/[^\n]/g, " "))
      : stripJsComments(body);
    return match.replace(body, stripped);
  });
}
