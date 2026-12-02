#!/usr/bin/env python3
"""在 github.com 的 git 端口不可用时，用 Git Data API 复现本地提交。

只处理 70e074a -> 4afa1a4 -> 9683bcc 两个提交（均为修改，无增删文件）。
尽量复现树的 sha、作者时间和 message，使远端 commit hash 与本地完全一致。
"""
import base64
import datetime
import json
import os
import re
import subprocess
import sys
import urllib.request

TOKEN = open(os.path.expanduser("~/.github-pat"), encoding="utf-8").read().strip()
OWNER, REPO = "litong168", "foldledger"
API = f"https://api.github.com/repos/{OWNER}/{REPO}"
BRANCH = "main"

COMMITS = sys.argv[1:]  # 留空则自动取「远端 HEAD..本地 HEAD」之间尚未推送的提交


def gh(method, url, payload=None, raw=False):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", f"Bearer {TOKEN}")
    req.add_header("Accept", "application/vnd.github+json")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, timeout=120) as r:
        body = r.read()
        return body if raw else (json.loads(body) if body else {})


def git(*args):
    return subprocess.check_output(["git"] + list(args))


def parse_ident(line):
    m = re.match(r"^(.*?) <([^>]*)> (\d+) ([+-]\d{4})$", line)
    name, email, ts, tz = m.group(1), m.group(2), int(m.group(3)), m.group(4)
    off = int(tz[:3]) * 60 + int(tz[3:]) * (1 if tz[0] == "+" else -1)
    iso = datetime.datetime.fromtimestamp(
        ts, datetime.timezone(datetime.timedelta(minutes=off))
    ).isoformat()
    return {"name": name, "email": email, "date": iso}


def commit_meta(sha):
    raw = git("cat-file", "-p", sha).decode("utf-8")
    head, _, message = raw.partition("\n\n")
    tree = parent = author = committer = None
    for line in head.splitlines():
        if line.startswith("tree "):
            tree = line[5:]
        elif line.startswith("parent "):
            parent = line[7:]
        elif line.startswith("author "):
            author = parse_ident(line[7:])
        elif line.startswith("committer "):
            committer = parse_ident(line[10:])
    return tree, parent, author, committer, message


def sync_commit(sha, base_tree):
    tree, parent, author, committer, message = commit_meta(sha)
    diff = git("diff", "--name-status", parent, sha).decode("utf-8").strip().splitlines()
    entries = []
    for row in diff:
        status, path = row.split("\t", 1)
        if status == "D":
            # 删除：tree 条目给 null sha
            entries.append({"path": path, "mode": "100644", "type": "blob", "sha": None})
            print(f"  delete {path}")
            continue
        if status not in ("A", "M"):
            raise SystemExit(f"{sha}: 不支持的状态 {status} {path}")
        blob = git("show", f"{sha}:{path}")
        created = gh("POST", f"{API}/git/blobs",
                     {"content": base64.b64encode(blob).decode(), "encoding": "base64"})
        entries.append({"path": path, "mode": "100644", "type": "blob", "sha": created["sha"]})
        print(f"  {'add' if status == 'A' else 'blob'} {path} -> {created['sha'][:8]} ({len(blob)}B)")

    new_tree = gh("POST", f"{API}/git/trees", {"base_tree": base_tree, "tree": entries})["sha"]
    print(f"  tree {new_tree[:8]} (本地 {tree[:8]}) {'一致' if new_tree == tree else '不一致!'}")

    new_commit = gh("POST", f"{API}/git/commits", {
        "message": message,
        "tree": new_tree,
        "parents": [parent],
        "author": author,
        "committer": committer,
    })["sha"]
    print(f"  commit {new_commit[:8]} (本地 {sha}) {'一致' if new_commit.startswith(sha) else '不一致'}")
    return new_commit, new_tree


ref = gh("GET", f"{API}/git/ref/heads/{BRANCH}")
print("远端", BRANCH, "=", ref["object"]["sha"])
head = ref["object"]["sha"]
if not COMMITS:
    COMMITS = git("rev-list", "--reverse", f"{head}..HEAD").decode().split()
    if not COMMITS:
        print("远端已是最新，无需推送")
        sys.exit(0)
    print("待推送：", " ".join(c[:8] for c in COMMITS))
# 基准树取远端当前 HEAD 的树：远端还没我们本地的 tree 对象
base = gh("GET", f"{API}/git/commits/{head}")["tree"]["sha"]
for c in COMMITS:
    print("同步", c)
    head, base = sync_commit(c, base)

gh("PATCH", f"{API}/git/refs/heads/{BRANCH}", {"sha": head, "force": True})
print("已更新", BRANCH, "->", head)
