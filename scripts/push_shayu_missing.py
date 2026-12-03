#!/usr/bin/env python3
"""把合并后缺失的装修流水补到同步服务端 + 桌面库（v16.10.0）。

只补「服务端没有、合并 CSV 里有」的行，按 (occurredAt, amountCents, note)
多重集匹配，避免重复。
"""
import collections
import csv
import io
import json
import os
import sqlite3
import time
import urllib.request
from datetime import datetime

SERVER = "http://192.168.110.57:10097/sync"
DEVICE_ID = 12
BASE = DEVICE_ID << 40
LEDGER_ID = 13194139533314          # 装修账本
CATEGORY_ID = 13194139533315        # 其他支出
CSV = r"C:\Users\16039\WorkBuddy\记账APP\dist\shayu_全部账本_合并.csv"
DB = r"C:\Users\16039\.foldledger\foldledger.db"


def post_sync(payload):
    req = urllib.request.Request(
        SERVER, data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.loads(r.read())


def occ(date_str):
    return int(datetime.strptime(date_str, "%Y-%m-%d").timestamp() * 1000)


def main():
    remote = post_sync({"deviceId": DEVICE_ID, "watermarks": {}, "rows": []})
    server_rows = remote["rows"]
    have = collections.Counter(
        (json.loads(r["payload"]).get("occurredAt"),
         json.loads(r["payload"]).get("amountCents"),
         json.loads(r["payload"]).get("note", ""))
        for r in server_rows
        if r["table"] == "transactions"
        and json.loads(r["payload"]).get("ledgerId") == LEDGER_ID
    )
    max_txn = max(
        (r["id"] for r in server_rows if r["table"] == "transactions" and r["id"] >= BASE),
        default=BASE,
    )

    rows = [r for r in csv.DictReader(io.open(CSV, encoding="utf-8-sig"))
            if r["账本"] == "装修账本"]
    missing = []
    for r in rows:
        key = (occ(r["日期"]), round(float(r["金额"]) * 100), r["备注"])
        if have[key] > 0:
            have[key] -= 1
        else:
            missing.append(r)

    if not missing:
        print("没有缺失行")
        return

    now = int(time.time() * 1000)
    server_now = remote["serverTime"]
    upload, db_rows = [], []
    for i, r in enumerate(sorted(missing, key=lambda x: (x["日期"], x["备注"]))):
        tid = max_txn + 1 + i
        occurred = occ(r["日期"])
        cents = round(float(r["金额"]) * 100)
        updated = max(server_now, now) + i * 10 + 10
        payload = {
            "id": tid, "ledgerId": LEDGER_ID, "categoryId": CATEGORY_ID,
            "categoryName": "其他支出", "categoryEmoji": "📦", "direction": 0,
            "amountCents": cents, "note": r["备注"], "occurredAt": occurred,
            "extraJson": "", "reimburseState": -1, "projectId": 0, "accountId": 0,
            "createdAt": server_now, "deletedAt": 0, "updatedAt": updated,
            "updatedByDeviceId": DEVICE_ID, "transferAccountId": 0,
        }
        upload.append({
            "table": "transactions", "id": tid, "updatedAt": updated,
            "updatedByDeviceId": DEVICE_ID, "deletedAt": 0,
            "payload": json.dumps(payload, ensure_ascii=False),
        })
        db_rows.append(payload)

    resp = post_sync({"deviceId": DEVICE_ID, "watermarks": {}, "rows": upload})
    print(f"服务端上传 {len(upload)} 行，merged={resp.get('merged')}")

    c = sqlite3.connect(DB)
    c.execute("PRAGMA foreign_keys = ON")
    inserted = 0
    for p in db_rows:
        if c.execute("select 1 from transactions where id=?", (p["id"],)).fetchone():
            continue
        c.execute(
            """insert into transactions
            (id,ledgerId,categoryId,categoryName,categoryEmoji,direction,amountCents,note,occurredAt,
             extraJson,reimburseState,projectId,accountId,createdAt,deletedAt,updatedAt,updatedByDeviceId,transferAccountId)
            values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
            (p["id"], p["ledgerId"], p["categoryId"], p["categoryName"], p["categoryEmoji"],
             p["direction"], p["amountCents"], p["note"], p["occurredAt"], p["extraJson"],
             p["reimburseState"], p["projectId"], p["accountId"], p["createdAt"],
             p["deletedAt"], p["updatedAt"], p["updatedByDeviceId"], p["transferAccountId"]),
        )
        inserted += 1
    c.commit()
    total = c.execute(
        "select count(*), coalesce(sum(amountCents),0) from transactions where ledgerId=? and deletedAt=0",
        (LEDGER_ID,)).fetchone()
    c.close()
    print(f"桌面库插入 {inserted} 行；装修账本现 {total[0]} 笔，支出 {total[1]/100:.2f}")


if __name__ == "__main__":
    main()
