#!/usr/bin/env python3
# -*- coding: utf-8 -*-
r"""
check-java-hygiene.py：Java 常见并发/资源泄漏/日志卫生静态门禁（H10–H15）。

检查项（仅扫描各模块 src/main/java，剥离注释与文本块后匹配）：
  H10 禁止 static SimpleDateFormat（线程不安全，改用 DateTimeFormatter / ThreadLocal）
  H11 禁止 printStackTrace / System.out / System.err（统一 SLF4J 日志）
  H12 每处 new URLClassLoader 之后必须存在 close()（防止类加载器泄漏）
  H13 每处 Zip*/File* 流/读取器构造必须位于 try-with-resources 资源列表中（防止流泄漏）
  H14 scaffold-security 内禁止 Math.random / new Random（安全随机须用 SecureRandom）
  H15 Java 字符串字面量禁止非法正则转义（如 "\s"，须写 "\\s"，否则 javac 编译失败）

退出码：0 通过；1 存在违规（阻断）。
"""
from __future__ import annotations

import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from gate_lib import (  # noqa: E402
    BACKEND_ROOT, fail, finish, info, iter_java_files, read_text, rel,
    strip_java_comments_and_textblocks,
)

STATIC_SDF_RE = re.compile(r"\bstatic\b(?:(?!ThreadLocal)[^;=])*\bSimpleDateFormat\b")
PRINT_DEBUG_RE = re.compile(r"\.printStackTrace\s*\(|System\.(?:out|err)\.print")
URL_CL_RE = re.compile(r"\bnew\s+URLClassLoader\s*\(")
RAW_STREAM_RE = re.compile(
    r"\bnew\s+(?:ZipInputStream|ZipOutputStream|ZipFile|FileInputStream|FileOutputStream"
    r"|FileReader|FileWriter)\s*\(")
TRY_RES_OPEN_RE = re.compile(r"\btry\s*\([^;{}]*$")
WEAK_RANDOM_RE = re.compile(r"\bMath\.random\s*\(|\bnew\s+Random\s*\(")
JAVA_STRING_RE = re.compile(r'"(?:[^"\\]|\\.)*"', re.S)
ILLEGAL_ESCAPE_RE = re.compile(r"(?<!\\)\\[sdwSDWbBpPQEAZzG]")


def main() -> int:
    checked = 0
    for path in iter_java_files():
        norm = path.replace("\\", "/")
        if "/src/main/java/" not in norm:
            continue
        checked += 1
        text = strip_java_comments_and_textblocks(read_text(path))
        display = rel(path)

        if STATIC_SDF_RE.search(text):
            fail(f"H10 {display}: 禁止 static SimpleDateFormat（非线程安全；ThreadLocal 除外）")
        if PRINT_DEBUG_RE.search(text):
            fail(f"H11 {display}: 禁止 printStackTrace / System.out / System.err，请使用 SLF4J")
        for m in URL_CL_RE.finditer(text):
            if ".close(" not in text[m.end():]:
                fail(f"H12 {display}: 创建 URLClassLoader 后未调用 close()")
        for m in RAW_STREAM_RE.finditer(text):
            prefix = text[max(0, m.start() - 300):m.start()]
            if not TRY_RES_OPEN_RE.search(prefix):
                fail(f"H13 {display}: 压缩/文件流构造未置于 try-with-resources 中")
        if "/scaffold-security/" in norm and WEAK_RANDOM_RE.search(text):
            fail(f"H14 {display}: 安全模块禁止弱随机源，请使用 SecureRandom")
        for sm in JAVA_STRING_RE.finditer(text):
            if ILLEGAL_ESCAPE_RE.search(sm.group(0)):
                fail(f"H15 {display}: Java 字符串含非法正则转义（须双写反斜杠）: {sm.group(0)[:80]}")

    info(f"Java 卫生检查 {checked} 个主源码文件（H10–H14）")
    return finish("check-java-hygiene")


if __name__ == "__main__":
    sys.exit(main())
