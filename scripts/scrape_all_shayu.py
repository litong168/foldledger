#!/usr/bin/env python3
"""通过 USB 调试把鲨鱼记账所有账本的流水逐屏读出来（只读）。

从「账本管理」页开始，依次点开每个账本 → 明细页 → 滚到顶 → 小步长滚到底，
按日期/金额/备注去重，并用「每日汇总」校验是否漏行。
"""
import csv
import json
import os
import re
import subprocess
import time

ADB = r"C:\UnionAPKBuild\sdk\platform-tools\adb.exe"
ENV = dict(os.environ, MSYS_NO_PATHCONV="1")
REMOTE = "/sdcard/_shayu_all.xml"
LOCAL = r"C:\Users\16039\shot\_shayu_all.xml"
OUT_DIR = r"C:\Users\16039\WorkBuddy\记账APP\dist"
CSV_PATH = os.path.join(OUT_DIR, "shayu_全部账本.csv")
JSON_PATH = os.path.join(OUT_DIR, "shayu_全部账本.json")

# 账本卡片中心（实际像素，来自账本管理页截图）
LEDGERS = [
    ("装修账本", 949, 772),
    ("备用金账本", 584, 1162),
]

NODE_RE = re.compile(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
DATE_RE = re.compile(r"^(\d{2})月(\d{1,2})日")
NUM_RE = re.compile(r"^\d+(\.\d+)?$")
AMT_RE = re.compile(r"^[+-]?\d[\d,]*\.?\d*$")


def adb(*args):
    return subprocess.run([ADB, *args], capture_output=True, text=True, env=ENV, timeout=30)


def dump():
    adb("shell", "uiautomator", "dump", "--compressed", REMOTE)
    adb("pull", REMOTE, LOCAL)
    s = open(LOCAL, encoding="utf-8", errors="ignore").read()
    nodes = []
    for m in NODE_RE.finditer(s):
        t = m.group(1).strip()
        if not t:
            continue
        x1, y1, x2, y2 = map(int, m.groups()[1:])
        nodes.append({"t": t, "x": x1, "y": y1})
    return s, nodes


def tap_until_left(x, y, marker="账本管理", times=3):
    """只在仍停留在原页面时补点；一旦跳走就停，避免进页后误触流水。"""
    for _ in range(times):
        s, _ = dump()
        if marker not in s:
            return
        adb("shell", "input", "swipe", str(x), str(y), str(x), str(y), "80")
        time.sleep(0.7)


def swipe(x1, y1, x2, y2, dur=800):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(dur))


def top_month(nodes):
    year = month = None
    for n in nodes:
        if re.fullmatch(r"20\d{2}年", n["t"]) and n["x"] < 120:
            year = int(n["t"][:4])
        if n["x"] < 120 and 280 <= n["y"] < 400 and re.fullmatch(r"\d{1,2}", n["t"]):
            month = int(n["t"])
    return year, month


def parse_page(nodes, ledger, fallback_year=2026, fallback_month=9):
    year, month = top_month(nodes)
    year = year or fallback_year
    month = month or fallback_month
    headers = sorted(
        [n for n in nodes if DATE_RE.match(n["t"]) and n["x"] < 120],
        key=lambda n: n["y"],
    )
    records, daily, amounts_by_date = [], {}, {}
    for i, h in enumerate(headers):
        m = DATE_RE.match(h["t"])
        hm, hd = int(m.group(1)), int(m.group(2))
        hy = year
        if month == 1 and hm == 12:
            hy -= 1
        elif month == 12 and hm == 1:
            hy += 1
        date = f"{hy:04d}-{hm:02d}-{hd:02d}"
        y_end = headers[i + 1]["y"] if i + 1 < len(headers) else 1520
        inner = [n for n in nodes if h["y"] <= n["y"] < y_end]

        # 日汇总：与日期同一行的纯数字
        totals = [n["t"] for n in inner if abs(n["y"] - h["y"]) < 40 and n["x"] > 900 and NUM_RE.match(n["t"])]
        if totals:
            daily[date] = float(totals[-1])

        amts = [n for n in inner if n["x"] >= 800 and n["t"].startswith(("-", "+")) and AMT_RE.match(n["t"])]
        notes = [n for n in inner if 140 <= n["x"] <= 200 and not AMT_RE.match(n["t"])]
        amounts_by_date.setdefault(date, set()).update(n["t"] for n in amts)

        for a in sorted(amts, key=lambda n: n["y"]):
            raw = a["t"].replace(",", "")
            try:
                value = abs(float(raw))
            except ValueError:
                continue
            # 备注与金额同一行或紧随其后（最多 40px）
            note_node = min(
                (n for n in notes if a["y"] - 5 <= n["y"] <= a["y"] + 40),
                key=lambda n: abs(n["y"] - a["y"]),
                default=None,
            )
            records.append({
                "date": date,
                "type": "支出" if raw.startswith("-") else "收入",
                "amount": f"{value:.2f}",
                "category": "",
                "note": note_node["t"] if note_node else "",
                "ledger": ledger,
            })
    return records, daily, amounts_by_date


def scrape_ledger(ledger):
    # 回顶部
    for top_i in range(120):
        s, nodes = dump()
        y, m = top_month(nodes)
        first = [n["t"] for n in nodes if DATE_RE.match(n["t"]) and n["x"] < 120]
        if not first and any(n["t"] == "暂无数据" for n in nodes):
            break
        if first and m and first[0].startswith(f"{m:02d}月") and m >= 9:
            break
        if top_i % 20 == 0:
            print(f"  回顶部中 {top_i} … {y}-{m:02d}" if m else f"  回顶部中 {top_i} … {y}", flush=True)
        swipe(500, 700, 500, 1400)
        time.sleep(0.3)

    seen, records = set(), []
    daily, amounts_by_date = {}, {}
    empty_streak = 0
    stale_streak = 0
    last_sig = ""
    last_view = ""
    for page_i in range(600):
        if page_i % 20 == 0:
            print(f"  抓取中 {page_i} 屏，已 {len(records)} 条", flush=True)
        s, nodes = dump()
        recs, d, a = parse_page(nodes, ledger)
        for k, v in d.items():
            daily[k] = v
        for k, v in a.items():
            amounts_by_date.setdefault(k, set()).update(v)
        sig = "|".join(f"{r['date']}{r['amount']}{r['note']}" for r in recs)
        added = 0
        for r in recs:
            key = (r["date"], r["type"], r["amount"], r["note"])
            if key not in seen:
                seen.add(key)
                records.append(r)
                added += 1
        empty = any(n["t"] == "暂无数据" for n in nodes)
        empty_streak = empty_streak + 1 if empty else 0
        # 视口签名：滚不动了就停，不能只看「暂无数据」
        view_sigs = [n["t"] for n in nodes if DATE_RE.match(n["t"]) and n["x"] < 120]
        view = (view_sigs[0] if view_sigs else "") + "|" + (view_sigs[-1] if view_sigs else "")
        stale_streak = stale_streak + 1 if (view == last_view and added == 0) else 0
        last_view = view
        last_sig = sig
        if empty_streak >= 3 or stale_streak >= 5:
            break
        # 小步长，保证每行至少在两屏中出现
        swipe(500, 1150, 500, 850)
        time.sleep(0.4)

    # 按日汇总校验
    problems = []
    for date, expected in sorted(daily.items()):
        got = sum(abs(float(x)) for x in amounts_by_date.get(date, set()))
        if abs(got - expected) >= 0.005:
            problems.append(f"{date} 日汇总 {expected} != 抓到 {got:.2f}")
    print(f"  {ledger}: {len(records)} 条, {len(problems)} 个日汇总疑点", flush=True)
    for p in problems[:5]:
        print("   ", p, flush=True)
    return records, problems


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    all_records, all_problems = [], []
    for name, x, y in LEDGERS:
        print(f"打开账本 {name} …", flush=True)
        tap_until_left(x, y)
        time.sleep(0.8)
        s, nodes = dump()
        if "账本管理" in s:
            print("  未进入账本，跳过", flush=True)
            continue
        recs, probs = scrape_ledger(name)
        all_records += recs
        all_problems += [f"{name}: {p}" for p in probs]
        # 返回账本管理
        adb("shell", "input", "keyevent", "4")
        time.sleep(0.6)

    all_records.sort(key=lambda r: (r["ledger"], r["date"], r["note"]))
    with open(CSV_PATH, "w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=["日期", "类型", "金额", "分类", "备注", "账本"])
        w.writeheader()
        for r in all_records:
            w.writerow({
                "日期": r["date"], "类型": r["type"], "金额": r["amount"],
                "分类": r["category"], "备注": r["note"], "账本": r["ledger"],
            })
    with open(JSON_PATH, "w", encoding="utf-8") as f:
        json.dump(all_records, f, ensure_ascii=False, indent=2)
    print(f"完成：{len(all_records)} 条 -> {CSV_PATH}", flush=True)
    if all_problems:
        print("⚠️ 日汇总疑点：", flush=True)
        for p in all_problems:
            print("  ", p, flush=True)


if __name__ == "__main__":
    main()
