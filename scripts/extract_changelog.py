#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""从 CHANGELOG.md 提取指定版本的更新日志（纯文本）。

用法: python scripts/extract_changelog.py <version>
输出: 纯文本日志（stdout）
失败: 非零退出码 + 错误信息（stderr）—— 发版必须写更新日志，不让脚本蒙混过关。

与 commonMain 的 com.foldledger.util.ChangelogExtract 逻辑保持一致：
- 版本段标题 `## <version>`（可带括号补充）
- `**` 加粗去星号、反引号去掉、`- ` 列表转 `· `
"""
import re
import sys
from pathlib import Path


def extract(changelog: str, version: str) -> str:
    lines = changelog.replace("\r\n", "\n").split("\n")
    heading = re.compile(r"^##\s+" + re.escape(version) + r"(\s|（|$)")
    start = -1
    for i, l in enumerate(lines):
        if heading.search(l):
            start = i
            break
    if start < 0:
        raise SystemExit(f"CHANGELOG.md 里没有 v{version} 的更新日志段（## {version}）")
    body = []
    for l in lines[start + 1:]:
        if l.startswith("## "):
            break
        body.append(l)
    text = "\n".join(body).strip()
    if not text:
        raise SystemExit(f"CHANGELOG.md 里 v{version} 的更新日志段是空的")
    return to_plain_text(text)


def to_plain_text(md: str) -> str:
    out = []
    for l in md.replace("**", "").replace("`", "").split("\n"):
        t = l.rstrip()
        if t.startswith("- ") or t.startswith("* "):
            out.append("· " + t[2:])
        else:
            out.append(t)
    return "\n".join(out).strip()


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("用法: python scripts/extract_changelog.py <version>")
    root = Path(__file__).resolve().parent.parent
    changelog = (root / "CHANGELOG.md").read_text(encoding="utf-8")
    sys.stdout.write(extract(changelog, sys.argv[1]))
