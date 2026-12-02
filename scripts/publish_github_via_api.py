#!/usr/bin/env python3
"""github.com 的 git 端口不可用时的备用发版：走 REST API 建 Release 并上传资产。

与 scripts/publish_github_release.sh 的产物口径完全一致（同样的资产名、同样的
update-manifest.json 结构 —— 不含 url 字段，客户端按 asset 名去 Release 里找）。
用法：python scripts/publish_github_via_api.py
"""
import hashlib
import json
import os
import re
import sys
import urllib.error
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TOKEN = open(os.path.expanduser("~/.github-pat"), encoding="utf-8").read().strip()
OWNER, REPO = "litong168", "foldledger"
API = f"https://api.github.com/repos/{OWNER}/{REPO}"

info = open(os.path.join(ROOT, "common/src/commonMain/kotlin/com/foldledger/AppInfo.kt"),
            encoding="utf-8").read()
VERSION = re.search(r'APP_VERSION_NAME = "([^"]+)"', info).group(1)
CODE = int(re.search(r"APP_VERSION_CODE = (\d+)", info).group(1))
TAG = f"v{VERSION}"

APK = os.path.join(ROOT, "dist", f"滴水记账-v{VERSION}-release.apk")
EXE = os.path.join(ROOT, "dist", f"滴水记账-v{VERSION}-win-x64-setup.exe")
for p in (APK, EXE):
    if not os.path.isfile(p):
        sys.exit(f"缺少 {p}")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def gh(method, url, payload=None):
    data = json.dumps(payload).encode() if payload is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", f"Bearer {TOKEN}")
    req.add_header("Accept", "application/vnd.github+json")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, timeout=300) as r:
        body = r.read()
        return json.loads(body) if body else {}


def upload(rid, path, name):
    size = os.path.getsize(path)
    print(f"  上传 {name} ({size} 字节)...")
    with open(path, "rb") as f:
        data = f.read()
    req = urllib.request.Request(
        f"https://uploads.github.com/repos/{OWNER}/{REPO}/releases/{rid}/assets?name={name}",
        data=data, method="POST")
    req.add_header("Authorization", f"Bearer {TOKEN}")
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("Content-Type", "application/octet-stream")
    with urllib.request.urlopen(req, timeout=900) as r:
        return json.loads(r.read())


apk_sha, exe_sha = sha256(APK), sha256(EXE)
apk_size, exe_size = os.path.getsize(APK), os.path.getsize(EXE)
apk_name = f"drip-ledger-v{VERSION}-arm64.apk"
exe_name = f"drip-ledger-v{VERSION}-win-x64-setup.exe"
notes = (f"滴水记账 v{VERSION}（versionCode {CODE}），双端同版。"
         f"内置简体中文 / English 界面，下载对应平台的安装包即可。")
manifest = {
    "versionCode": CODE, "versionName": VERSION, "minVersionCode": 1, "notes": notes,
    "assets": {
        "android": {"name": apk_name, "size": apk_size, "sha256": apk_sha},
        "windows": {"name": exe_name, "size": exe_size, "sha256": exe_sha},
    },
}
mfont = os.path.join(ROOT, "update-manifest.json")
with open(mfont, "w", encoding="utf-8") as f:
    json.dump(manifest, f, ensure_ascii=False, indent=2)

print(f"== {TAG} / {CODE} ==")
head = gh("GET", f"{API}/git/ref/heads/main")["object"]["sha"]
print("main =", head)

try:
    rel = gh("GET", f"{API}/releases/tags/{TAG}")
    print("复用 Release", rel["id"])
    for a in rel.get("assets", []):
        if a["name"] in (apk_name, exe_name, "update-manifest.json"):
            gh("DELETE", f"{API}/releases/assets/{a['id']}")
            print("  删旧资产", a["name"])
except urllib.error.HTTPError as e:
    if e.code != 404:
        raise
    rel = gh("POST", f"{API}/releases", {
        "tag_name": TAG, "target_commitish": head, "name": f"滴水记账 {TAG}",
        "body": notes, "draft": False, "prerelease": False,
    })
    print("新建 Release", rel["id"])

rid = rel["id"]
for path, name in ((APK, apk_name), (EXE, exe_name), (mfont, "update-manifest.json")):
    res = upload(rid, path, name)
    print(f"    -> {res.get('state')} {res.get('size')}")
os.remove(mfont)
print(f"完成 https://github.com/{OWNER}/{REPO}/releases/tag/{TAG}")
