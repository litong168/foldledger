#!/usr/bin/env python3
"""真机走查小工具：dump / tap / swipe / shot。

用法：
  python scripts/ui.py dump            # 打印当前屏文本节点 (y,x,text)
  python scripts/ui.py dump 备注       # 只看含关键词的节点
  python scripts/ui.py tap 500 900
  python scripts/ui.py swipe 500 900 500 400 400
  python scripts/ui.py shot name       # 截图并缩放存到 shot/name_small.png
"""
import os
import re
import subprocess
import sys
import time

ADB = r"C:\UnionAPKBuild\sdk\platform-tools\adb.exe"
ENV = dict(os.environ, MSYS_NO_PATHCONV="1")
REMOTE = "/sdcard/_ui.xml"
LOCAL = r"C:\Users\16039\shot\_ui.xml"


def adb(*args, timeout=40):
    return subprocess.run([ADB, *args], capture_output=True, text=True,
                          env=ENV, timeout=timeout, errors="ignore")


def dump_nodes():
    adb("shell", "uiautomator", "dump", "--compressed", REMOTE)
    adb("pull", REMOTE, LOCAL)
    s = open(LOCAL, encoding="utf-8", errors="ignore").read()
    out = []
    for m in re.finditer(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', s):
        t = m.group(1).strip()
        if not t:
            continue
        x1, y1, x2, y2 = map(int, m.groups()[1:])
        out.append(((x1 + x2) // 2, (y1 + y2) // 2, t, y1))
    out.sort(key=lambda r: (r[3], r[0]))
    return out


def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else "dump"
    if cmd == "dump":
        kw = sys.argv[2].lower() if len(sys.argv) > 2 else None
        for x, y, t, _ in dump_nodes():
            if kw and kw not in t.lower():
                continue
            print(f"{t!r} @({x},{y})")
    elif cmd == "tap":
        x, y = int(sys.argv[2]), int(sys.argv[3])
        for _ in range(2):
            adb("shell", "input", "swipe", str(x), str(y), str(x), str(y), "80")
            time.sleep(0.35)
    elif cmd == "swipe":
        x1, y1, x2, y2 = (int(v) for v in sys.argv[2:6])
        dur = sys.argv[6] if len(sys.argv) > 6 else "500"
        adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), dur)
    elif cmd == "shot":
        name = sys.argv[2] if len(sys.argv) > 2 else "s"
        adb("shell", "screencap", "-p", "/sdcard/_s.png")
        adb("pull", "/sdcard/_s.png", rf"C:\Users\16039\shot\{name}.png")
        from PIL import Image
        im = Image.open(rf"C:\Users\16039\shot\{name}.png")
        w = 720
        im.resize((w, round(im.height * w / im.width))).save(rf"C:\Users\16039\shot\{name}_small.png")
        print("saved", name)
    else:
        print(__doc__)


if __name__ == "__main__":
    main()
