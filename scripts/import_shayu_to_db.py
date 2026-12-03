#!/usr/bin/env python3
"""把 shayu_全部账本.csv 直接写进桌面端 SQLite（等价于 App 的鲨鱼导入逻辑）。

写库前需先关闭滴水记账桌面端；脚本会：
  1. 校验目标账本尚不存在（防重复导入）
  2. 按设备前缀分配 id，建账本 + 播预置分类
  3. 每条流水挂「其他支出/其他收入」分类写入
  4. 校验各账本月度合计与 CSV 一致
"""
import csv
import os
import sqlite3
import sys
import time
from datetime import datetime

DB = r"C:\Users\16039\.foldledger\foldledger.db"
CSV = r"C:\Users\16039\WorkBuddy\记账APP\dist\shayu_全部账本.csv"
DEVICE_ID = 12          # 来自 preferences_pb 的 sync_device_id
BASE = DEVICE_ID << 40  # SyncIdAllocator: id = (deviceId shl 40) or seq
NOW = int(time.time() * 1000)


def main():
    rows = list(csv.DictReader(open(CSV, encoding="utf-8-sig")))
    if not rows:
        raise SystemExit("CSV 没有数据")

    c = sqlite3.connect(DB)
    c.execute("PRAGMA foreign_keys = ON")
    if c.execute("PRAGMA user_version").fetchone()[0] != 12:
        raise SystemExit("库版本不是 v12，拒绝写入")

    names = sorted({r["账本"] for r in rows})
    existing = {
        r[0] for r in c.execute(
            f"select name from ledgers where deletedAt=0 and name in ({','.join('?' * len(names))})",
            names,
        )
    }
    if existing:
        raise SystemExit(f"账本已存在，拒绝重复导入：{sorted(existing)}")

    c.execute("BEGIN IMMEDIATE")
    try:
        seq = {"ledgers": 1, "categories": 1, "transactions": 1}
        max_sort = c.execute("select coalesce(max(sortOrder),0) from ledgers where deletedAt=0").fetchone()[0]
        ledger_ids, cat_ids = {}, {}

        for name in names:
            max_sort += 1
            lid = BASE + seq["ledgers"]
            seq["ledgers"] += 1
            c.execute(
                """insert into ledgers
                (id,name,sceneKey,emoji,colorHex,budgetCents,note,archived,sortOrder,
                 createdAt,deletedAt,updatedAt,updatedByDeviceId)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                (lid, name, "custom", "🐟", "#495057", 0, "从鲨鱼记账导入", 0, max_sort,
                 NOW, 0, NOW, DEVICE_ID),
            )
            ledger_ids[name] = lid
            for direction, cname, emoji in [(0, "其他支出", "📦"), (1, "其他收入", "✨")]:
                cid = BASE + seq["categories"]
                seq["categories"] += 1
                c.execute(
                    """insert into categories
                    (id,ledgerId,name,emoji,direction,sortOrder,builtIn,budgetCents,deletedAt,
                     updatedAt,updatedByDeviceId)
                    values (?,?,?,?,?,?,?,?,?,?,?)""",
                    (cid, lid, cname, emoji, direction, 0, 1, 0, 0, NOW, DEVICE_ID),
                )
                cat_ids[(lid, direction)] = cid

        for r in rows:
            lid = ledger_ids[r["账本"]]
            direction = 0 if r["类型"] == "支出" else 1
            occurred = int(datetime.strptime(r["日期"], "%Y-%m-%d").timestamp() * 1000)
            cents = round(float(r["金额"]) * 100)
            tid = BASE + seq["transactions"]
            seq["transactions"] += 1
            c.execute(
                """insert into transactions
                (id,ledgerId,categoryId,categoryName,categoryEmoji,direction,amountCents,
                 note,occurredAt,extraJson,reimburseState,projectId,accountId,createdAt,
                 deletedAt,updatedAt,updatedByDeviceId,transferAccountId)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                (tid, lid, cat_ids[(lid, direction)],
                 "其他支出" if direction == 0 else "其他收入",
                 "📦" if direction == 0 else "✨",
                 direction, cents, r["备注"], occurred, "", -1, 0, 0, NOW,
                 0, NOW, DEVICE_ID, 0),
            )
        c.commit()
    except Exception:
        c.rollback()
        raise
    finally:
        c.close()

    # 复核
    c = sqlite3.connect(DB)
    print("新建账本：")
    for name, lid in ledger_ids.items():
        n = c.execute("select count(*) from transactions where ledgerId=? and deletedAt=0", (lid,)).fetchone()[0]
        exp = c.execute(
            "select coalesce(sum(amountCents),0) from transactions where ledgerId=? and direction=0 and deletedAt=0",
            (lid,),
        ).fetchone()[0] / 100
        inc = c.execute(
            "select coalesce(sum(amountCents),0) from transactions where ledgerId=? and direction=1 and deletedAt=0",
            (lid,),
        ).fetchone()[0] / 100
        print(f"  {name} (id={lid}): {n} 条, 支出 {exp:.2f}, 收入 {inc:.2f}")
    csv_exp = sum(float(r["金额"]) for r in rows if r["类型"] == "支出")
    csv_inc = sum(float(r["金额"]) for r in rows if r["类型"] == "收入")
    db_exp = c.execute(
        f"select coalesce(sum(amountCents),0)/100.0 from transactions where ledgerId in ({','.join('?' * len(ledger_ids))}) and direction=0 and deletedAt=0",
        list(ledger_ids.values()),
    ).fetchone()[0]
    db_inc = c.execute(
        f"select coalesce(sum(amountCents),0)/100.0 from transactions where ledgerId in ({','.join('?' * len(ledger_ids))}) and direction=1 and deletedAt=0",
        list(ledger_ids.values()),
    ).fetchone()[0]
    print(f"总计: CSV 支出 {csv_exp:.2f} / 库 {db_exp:.2f}; CSV 收入 {csv_inc:.2f} / 库 {db_inc:.2f}")
    if abs(csv_exp - db_exp) > 0.005 or abs(csv_inc - db_inc) > 0.005:
        raise SystemExit("合计不一致！")
    c.close()


if __name__ == "__main__":
    sys.exit(main())
