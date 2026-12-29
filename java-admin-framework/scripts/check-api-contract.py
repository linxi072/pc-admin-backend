#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
check-api-contract.py：前后端契约扫描（check-all.py 第 7 步硬性门禁）。

行为：
- 扫描 15 个 scaffold-*/src/main/java 中所有 @RestController 的
  @RequestMapping/@*Mapping 拼装后端路由，键为「HTTP 方法 + 归一化路径」；
- 扫描前端 src/api/*.js 中的 '/api/...' 请求路径（含模板字符串 ${id} 归一化）；
- 输出三类差异：frontend_only（前端调用但后端未见）、backend_only（信息性，不必处置）、
  duplicate_backend（后端同方法同路径重复注册）；
- 默认不阻断；--strict 时 frontend_only 非空返回 1。

退出码：0 通过（或 strict 下无 frontend_only）；1 strict 且有 frontend_only。
"""
from __future__ import annotations

import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from gate_lib import BACKEND_ROOT, FRONTEND_ROOT, info, walk_files, read_text  # noqa: E402

CONTROLLER_ANNO_RE = re.compile(r"@RestController\b")
CLASS_BASE_RE = re.compile(
    r"@RequestMapping\s*\(([^)]*)\)", re.S)
SYMBOLIC_BASE_RE = re.compile(
    r"@RequestMapping\s*\(\s*([A-Za-z_][\w.]*)\s*\)")
STRING_CONST_RE = re.compile(
    r"\bString\s+([A-Z][A-Z0-9_]*)\s*=\s*[\"'](/[^\"']+)[\"']")
METHOD_MAP_RE = re.compile(
    r"@(Get|Post|Put|Delete|Patch)Mapping(?:\s*\(([^)]*)\))?", re.S)
REQUEST_METHOD_MAP_RE = re.compile(
    r"@RequestMapping\s*\(([^)]*method\s*=[^)]*)\)", re.S)
ATTRIBUTE_RE = re.compile(r"(?:value|path)\s*=\s*(\{[^}]*\}|[\"'][^\"']+[\"'])", re.S)
PLAIN_PATH_RE = re.compile(r"[\"'](/[^\"']*)[\"']")
REQUEST_METHOD_RE = re.compile(r"RequestMethod\.(GET|POST|PUT|DELETE|PATCH)")
METHOD_DECL_RE = re.compile(
    r"\b(?:public|protected|private)\s+[\w<>\[\].,?\s]+?\s+(\w+)\s*\(", re.S)
FRONT_URL_RE = re.compile(r"[\"'`](/api/[A-Za-z0-9_\-/${}:.]*)[\"'`]")
FRONT_CALL_RE = re.compile(
    r"\b(get|post|put|delete|patch)\s*\(\s*[\"'`](/api/[A-Za-z0-9_\-/${}:.]*)[\"'`]", re.I)
OBJ_REQUEST_RE = re.compile(
    r"\b(?:request|requestRaw|rawAxios)\s*\(\s*\{(?P<body>[^{}]*)\}", re.S)
OBJ_METHOD_RE = re.compile(r"\bmethod\s*:\s*[\"'`](get|post|put|delete|patch)[\"'`]", re.I)
OBJ_URL_RE = re.compile(r"\burl\s*:\s*[\"'`](/api/[A-Za-z0-9_\-/${}:.]*)[\"'`]")
# 代码生成器模板源中的 @RestController/@GetMapping 是生成产物样例，不是真实路由
TEMPLATE_SOURCE_FILES = {"CodeTemplates.java"}


def norm(path: str) -> str:
    """归一化路径参数与尾斜杠：${id}/{id}/:id → {}。"""
    p = re.sub(r"\$\{[^}]+\}|\{[^}]+\}|:[A-Za-z0-9_-]+", "{}", path.rstrip("/"))
    return re.sub(r"/\{\}+", "/{}", p)


def extract_paths(annotation_body: str, has_attribute: bool) -> list[str]:
    """从注解参数中提取 value/path（支持简写 @GetMapping("/x") 与数组 {"/a","/b"}）。"""
    if has_attribute:
        m = ATTRIBUTE_RE.search(annotation_body)
        if m:
            candidate = m.group(1)
            if candidate.startswith("{"):
                return PLAIN_PATH_RE.findall(candidate) or [""]
            return [candidate.strip("\"'")]
    found = PLAIN_PATH_RE.findall(annotation_body)
    return found or [""]


def java_path_constants() -> dict[str, str]:
    """收集 String 常量路径定义，解析 @RequestMapping(ClassName.CONST) 形式。"""
    constants: dict[str, str] = {}
    for path in walk_files(BACKEND_ROOT, (".java",)):
        if "/src/main/java/" not in path.replace("\\", "/"):
            continue
        cls = os.path.splitext(os.path.basename(path))[0]
        for name, value in STRING_CONST_RE.findall(read_text(path)):
            constants.setdefault(f"{cls}.{name}", value)
            constants.setdefault(name, value)
    return constants


def strip_js_comments(text: str) -> str:
    """剥离 JS 块注释与行注释，避免文档注释中的示例 URL 被误判为真实调用。"""
    text = re.sub(r"/\*.*?\*/", lambda m: "\n" * m.group(0).count("\n"), text, flags=re.S)
    return re.sub(r"//[^\n]*", "", text)


def backend_routes() -> tuple[dict, dict]:
    """返回 ({"METHOD /api/...": [Controller#method]}, {"/api/...": {METHOD...}})。"""
    routes: dict[str, list[str]] = {}
    path_methods: dict[str, set[str]] = {}
    constants = java_path_constants()
    for path in walk_files(BACKEND_ROOT, (".java",)):
        norm_path = path.replace("\\", "/")
        filename = os.path.basename(path)
        if "/src/main/java/" not in norm_path or filename in TEMPLATE_SOURCE_FILES:
            continue
        text = read_text(path)
        if not CONTROLLER_ANNO_RE.search(text):
            continue
        cls = os.path.splitext(filename)[0]
        base_m = CLASS_BASE_RE.search(text)
        bases = extract_paths(base_m.group(1), True) if base_m else [""]
        bases = [b for b in bases if b]
        if not bases:
            sym = SYMBOLIC_BASE_RE.search(text)
            resolved = constants.get(sym.group(1)) if sym else None
            bases = [resolved] if resolved else [""]

        for m in METHOD_MAP_RE.finditer(text):
            method = m.group(1).upper()
            subs = extract_paths(m.group(2) or "", bool(m.group(2)))
            decl = METHOD_DECL_RE.search(text, m.end())
            member = decl.group(1) if decl else "?"
            for base in bases:
                for sub in subs:
                    full = base + sub if sub.startswith("/") else base + ("/" + sub if sub else "")
                    key = f"{method} {norm(full)}"
                    routes.setdefault(key, []).append(f"{cls}#{member}")
                    path_methods.setdefault(norm(full), set()).add(method)

        for m in REQUEST_METHOD_MAP_RE.finditer(text):
            method_m = REQUEST_METHOD_RE.search(m.group(1))
            if not method_m:
                continue
            method = method_m.group(1).upper()
            subs = extract_paths(m.group(1), bool(ATTRIBUTE_RE.search(m.group(1))))
            decl = METHOD_DECL_RE.search(text, m.end())
            member = decl.group(1) if decl else "?"
            for base in bases:
                for sub in subs:
                    full = base + sub if sub.startswith("/") else base + ("/" + sub if sub else "")
                    key = f"{method} {norm(full)}"
                    routes.setdefault(key, []).append(f"{cls}#{member}")
                    path_methods.setdefault(norm(full), set()).add(method)
    return routes, path_methods


def frontend_urls() -> dict:
    """返回 {normalized_path: (relpath, inferred_http_methods:set)}。"""
    urls = {}
    for path in walk_files(FRONTEND_ROOT, (".js",), skip_dirs=(".git", "node_modules", "dist")):
        rel_path = os.path.relpath(path, FRONTEND_ROOT).replace("\\", "/")
        if "/src/api/" not in "/" + rel_path:
            continue
        text = strip_js_comments(read_text(path))
        inferred: dict[str, set[str]] = {}

        def remember(url: str, method: str) -> None:
            inferred.setdefault(norm(url), set()).add(method.upper())

        for call in FRONT_CALL_RE.finditer(text):
            remember(call.group(2), call.group(1))
        for call in OBJ_REQUEST_RE.finditer(text):
            body = call.group("body")
            method_m = OBJ_METHOD_RE.search(body)
            url_m = OBJ_URL_RE.search(body)
            if method_m and url_m:
                remember(url_m.group(1), method_m.group(1))
        for m in FRONT_URL_RE.finditer(text):
            raw = m.group(1)
            # '/api/x/' + encodeURIComponent(id) 属动态路径前缀，补占位符避免误报前端独有
            u = norm(raw + "{}" if raw.endswith("/") else raw)
            urls.setdefault(u, (rel_path, inferred.get(u, set())))
    return urls


def main() -> int:
    strict = "--strict" in sys.argv
    be, path_methods = backend_routes()
    fe = frontend_urls()

    dupes = {k: v for k, v in be.items() if len(v) > 1}
    # 严格按 HTTP method 对齐：已推断出方法时逐方法核对后端同法同路径路由；
    # 未推断出方法（动态拼装等）时退化为路径级存在性判断，避免误报
    fe_only = sorted(u for u in fe
                     if not ((fe[u][1] and all(f"{m} {u}" in be for m in fe[u][1]))
                             or (not fe[u][1] and u in path_methods)))
    be_only = sorted(k for k in be if norm(k.split(" ", 1)[1]) not in fe)

    for u, members in sorted(dupes.items()):
        print(f"[WARN] duplicate_backend: {u} 注册于 {members}")
    for u in fe_only:
        print(f"[WARN] frontend_only: {u}（{fe[u][0]}）→ 后端未见同形路由")
    for u in be_only:
        print(f"[INFO] backend_only: {u}")

    info(f"后端路由 {len(be)} 条；前端引用 {len(fe)} 条；frontend_only {len(fe_only)}；duplicate {len(dupes)}")
    if strict and fe_only:
        print("[check-api-contract] EXIT=1（strict：存在 frontend_only）")
        return 1
    print("[check-api-contract] EXIT=0" + ("（strict 通过）" if strict else "（信息性模式）"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
