#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
check-cluster-layout.py：业务模块子域簇结构门禁（D12 重刻版）。

规则：docs/DIRECTORY.md §4 中六张「子域簇一览」表（6 模块共 56 簇）为唯一权威清单；
磁盘上对应模块包根下的一级子包必须与文档逐一相等，新增/删除子域簇须同步更新文档，
避免「文档与磁盘两套事实」。废弃脚本内 36 簇硬编码快照。

退出码：0 通过；1 漂移（阻断）。
"""
from __future__ import annotations

import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from gate_lib import BACKEND_ROOT, fail, finish, info, read_text  # noqa: E402

DOC_PATH = os.path.join(BACKEND_ROOT, "docs", "DIRECTORY.md")

# §4 覆盖的六个业务模块（模块名 → 一级子包名）
CLUSTERED_MODULES = {
    "scaffold-system": "system",
    "scaffold-cms": "cms",
    "scaffold-im": "im",
    "scaffold-workbench": "workbench",
    "scaffold-kafka": "kafka",
    "scaffold-workflow": "workflow",
}

CLUSTER_TABLE_RE = re.compile(r"子域簇一览（[`']?(scaffold-[a-z]+)[`']?[，,)）]")
CLUSTER_ROW_RE = re.compile(r"^\|\s*`([a-z][a-z0-9]*)`(?:\(\d+\))?\s*\|", re.M)


def documented_clusters(doc_text: str) -> dict[str, set[str]]:
    """从 §4 各模块「子域簇一览」表解析权威簇名集合。"""
    start = doc_text.find("## 4.")
    end = doc_text.find("## 5.", start) if start != -1 else -1
    section = doc_text[start:end if end != -1 else len(doc_text)]
    result: dict[str, set[str]] = {}
    current = None
    for line in section.splitlines():
        heading = CLUSTER_TABLE_RE.search(line)
        if heading:
            current = heading.group(1)
            result.setdefault(current, set())
            continue
        if current and line.startswith("|"):
            row = CLUSTER_ROW_RE.match(line)
            if row:
                result[current].add(row.group(1))
    return result


def disk_clusters(module: str, pkg: str) -> set[str]:
    root = os.path.join(BACKEND_ROOT, module, "src", "main", "java", "com", "acme", "scaffold", pkg)
    if not os.path.isdir(root):
        return set()
    return {
        d for d in os.listdir(root)
        if os.path.isdir(os.path.join(root, d)) and not d.startswith("__")
    }


def main() -> int:
    if not os.path.isfile(DOC_PATH):
        fail(f"权威簇清单文档缺失：{os.path.relpath(DOC_PATH, BACKEND_ROOT)}")
        return finish("check-cluster-layout")

    documented = documented_clusters(read_text(DOC_PATH))
    total = 0
    for module, pkg in sorted(CLUSTERED_MODULES.items()):
        expected = documented.get(module, set())
        if not expected:
            fail(f"docs/DIRECTORY.md §4 缺少 {module} 子域簇一览")
            continue
        on_disk = disk_clusters(module, pkg)
        if not on_disk:
            fail(f"{module} 子域包目录缺失：com/acme/scaffold/{pkg}")
            continue
        extra = sorted(on_disk - expected)
        missing = sorted(expected - on_disk)
        if extra:
            fail(f"{module} 子域簇新增未登记文档：{extra}")
        if missing:
            fail(f"{module} 文档登记簇在磁盘缺失：{missing}")
        total += len(on_disk)
    info(f"子域簇 {total} 个（{len(CLUSTERED_MODULES)} 模块，权威来源 docs/DIRECTORY.md §4）")
    return finish("check-cluster-layout")


if __name__ == "__main__":
    sys.exit(main())
