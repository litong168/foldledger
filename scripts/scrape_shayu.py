#!/usr/bin/env python3
"""通过 USB 调试从鲨鱼记账「明细」页逐屏读取流水（只读，不点击流水、不修改数据）。

前提：手机已开 USB 调试、鲨鱼记账已打开并停在「明细」页。
输出：CSV（日期,类型,金额,分类,备注,账本）+ JSON 原始记录。

用法：
    python scripts/scrape_shayu.py
"""
import csv
import json
import os
import re
import subprocess
import sys
import time

ADB = r"C:\UnionAPKBuild\sdk\platform-tools\adb.exe"
REMOTE_XML = "/sdcard/_shayu_scrape.xml"
OUT_DIR = r"C:\Users\16039\WorkBuddy\记账APP\dist"
CSV_PATH = os.path.join(OUT_DIR, "shayu_抓取结果.csv")
JSON_PATH = os.path.join(OUT_DIR, "shayu_抓取结果.json")

NODE_RE = re.compile(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
DATE_RE = re.compile(r"^(\d{2})月(\d{1,2})日")
AMOUNT_RE = re.compile(r"^[+-]?\d[\d,]*\.?\d*$")


def adb(*args):
    env = dict(os.environ, MSYS_NO_PATHCONV="1")
    return subprocess.run([ADB, *args], capture_output=True, text=True, env=env, timeout=30)


def dump_nodes():
    adb("shell", "uiautomator", "dump", "--compressed", REMOTE_XML)
    pull = adb("pull", REMOTE_XML, r"C:\Users\16039\shot\_shayu_scrape.xml")
    if pull.returncode != 0:
        raise RuntimeError("uiautomator dump/pull 失败：" + pull.stderr.strip())
    with open(r"C:\Users\16039\shot\_shayu_scrape.xml", encoding="utf-8", errors="ignore") as f:
        s = f.read()
    out = []
    for m in NODE_RE.finditer(s):
        text = m.group(1).strip()
        if not text:
            continue
        x1, y1, x2, y2 = map(int, m.groups()[1:])
        out.append({"text": text, "x1": x1, "y1": y1, "x2": x2, "y2": y2})
    return out


def page_info(nodes):
    year = None
    month = None
    totals = {}
    for n in nodes:
        if re.fullmatch(r"20\d{2}年", n["text"]) and n["x1"] < 120:
            year = int(n["text"][:4])
        if n["x1"] < 120 and 280 <= n["y1"] < 400 and re.fullmatch(r"\d{1,2}", n["text"]):
            month = int(n["text"])
        if 300 <= n["y1"] < 400 and AMOUNT_RE.match(n["text"]):
            key = "income" if n["x1"] < 600 else "expense"
            totals[key] = float(n["text"].replace(",", ""))
    empty = any(n["text"] == "暂无数据" for n in nodes)
    return year, month, empty, totals


def parse_page(nodes, fallback_year, fallback_month):
    year, month, empty, totals = page_info(nodes)
    year = year or fallback_year
    month = month or fallback_month

    headers = []
    for n in nodes:
        m = DATE_RE.match(n["text"])
        if m and n["x1"] < 120:
            headers.append({"y": n["y1"], "month": int(m.group(1)), "day": int(m.group(2))})
    headers.sort(key=lambda h: h["y"])

    records = []
    for i, h in enumerate(headers):
        y_end = headers[i + 1]["y"] if i + 1 < len(headers) else 1520
        inner = [n for n in nodes if h["y"] < n["y1"] < y_end]
        notes = sorted(
            [n for n in inner if 140 <= n["x1"] <= 200 and not AMOUNT_RE.match(n["text"])],
            key=lambda n: n["y1"],
        )
        amounts = sorted(
            [n for n in inner if n["x1"] >= 800 and n["text"].startswith(("-", "+"))
             and AMOUNT_RE.match(n["text"])],
            key=lambda n: n["y1"],
        )
        # 一年回绕：顶部月份与日期月份差 11 时说明跨年
        hy, hm = year, h["month"]
        if month == 1 and hm == 12:
            hy = year - 1
        elif month == 12 and hm == 1:
            hy = year + 1
        date_str = f"{hy:04d}-{hm:02d}-{h['day']:02d}"
        for idx, amt_node in enumerate(amounts):
            raw = amt_node["text"].replace(",", "")
            try:
                value = abs(float(raw))
            except ValueError:
                continue
            note = notes[idx]["text"] if idx < len(notes) else ""
            records.append({
                "date": date_str,
                "type": "支出" if raw.startswith("-") else "收入",
                "amount": f"{value:.2f}",
                "category": "",
                "note": note,
                "ledger": "鲨鱼记账",
            })
    return records, year, month, empty, totals


def swipe(x1, y1, x2, y2, duration=800):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(duration))


def main():
    print("先把列表滚回顶部…", flush=True)
    for _ in range(60):
        nodes = dump_nodes()
        first_dates = [n["text"] for n in nodes if DATE_RE.match(n["text"]) and n["x1"] < 120]
        year, month, _, _ = page_info(nodes)
        if first_dates and first_dates[0].startswith(f"{month:02d}月") and month >= 9:
            break
        # 起点必须落在列表区域内（y>=700），从顶部黄区开始滑不会触发列表滚动
        swipe(500, 700, 500, 1400)
        time.sleep(0.35)
    else:
        print("未能回到顶部，仍按当前位置开始抓取", flush=True)

    all_records = []
    seen = set()
    month_totals = {}
    empty_streak = 0
    last_signature = ""
    for page in range(300):
        nodes = dump_nodes()
        records, year, month, empty, totals = parse_page(nodes, 2026, 9)
        if totals:
            month_totals[f"{year}-{month:02d}"] = totals
        signature = "|".join(f"{r['date']}{r['amount']}{r['note']}" for r in records)
        added = 0
        for r in records:
            key = (r["date"], r["type"], r["amount"], r["note"])
            if key not in seen:
                seen.add(key)
                all_records.append(r)
                added += 1
        print(f"第 {page + 1:3d} 屏  {year}-{month:02d}  本屏 {len(records)} 条 / 新增 {added} 条", flush=True)

        if empty:
            empty_streak += 1
            if empty_streak >= 2:
                break
        else:
            empty_streak = 0

        if signature == last_signature and added == 0:
            empty_streak += 1
            if empty_streak >= 3:
                break
        last_signature = signature

        # 步长必须小于一屏高度（约 900px），否则会跳过中间的日期组
        swipe(500, 1200, 500, 700)
        time.sleep(0.45)

    all_records.sort(key=lambda r: (r["date"], r["note"]))
    os.makedirs(OUT_DIR, exist_ok=True)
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
    # 校验：抓到的月度合计必须等于 App 顶部汇总，差一分钱就说明漏屏了
    scraped = {}
    for r in all_records:
        key = r["date"][:7]
        d = scraped.setdefault(key, {"income": 0.0, "expense": 0.0})
        d["income" if r["type"] == "收入" else "expense"] += float(r["amount"])
    print("--- 月度校验 ---", flush=True)
    ok = True
    for key in sorted(set(month_totals) | set(scraped)):
        app = month_totals.get(key, {})
        got = scraped.get(key, {"income": 0.0, "expense": 0.0})
        exp_app = app.get("expense")
        match = exp_app is None or abs(exp_app - got["expense"]) < 0.005
        if not match:
            ok = False
        print(f"{key}  支出 App={exp_app} 抓取={got['expense']:.2f} "
              f"{'OK' if match else '不一致!'}", flush=True)
    if not ok:
        print("⚠️ 有月份对不上，请检查是否漏屏", flush=True)
    print(f"完成：共 {len(all_records)} 条 -> {CSV_PATH}", flush=True)


if __name__ == "__main__":
    sys.exit(main())
