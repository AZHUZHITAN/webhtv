"""同步本地源码到 GitHub 分支并上传 Release 资产（不上传源码包）。

用法：
  GITHUB_TOKEN=xxx python scripts/sync_branch_and_release.py --version 5.6.54 --code 614

流程：
  1. GitHub Git Data API 增量提交（added + modified，远端独有的 local.properties 保留）
  2. 创建/复用 Release v<version>
  3. 仅上传双端 APK 与两份 JSON（源码 zip 明确排除）

凭证通过环境变量 GITHUB_TOKEN 读取，不写入脚本或日志。
"""
import argparse
import base64
import hashlib
import json
import os
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OWNER = "AZHUZHITAN"
REPO = "webhtv"
BRANCH = "AZHUZHITAN-patch-1"
API = "https://api.github.com/repos/%s/%s" % (OWNER, REPO)
UPLOAD = "https://uploads.github.com/repos/%s/%s" % (OWNER, REPO)

EX_DIRS = {"build", ".gradle", ".cxx", ".externalNativeBuild", "node_modules",
           ".idea", ".git", "Release", ".venv", "__pycache__", ".workbuddy"}
EX_FILES = {"local.properties"}
# 本地签名证书/密钥库永不进入仓库：只在本机保留，不上传、不落仓库历史。
EX_SUFFIX = (".apk", ".aab", ".jks", ".keystore", ".p12", ".pfx", ".pem", ".key")


def api_headers(token, content_type="application/json"):
    h = {
        "Authorization": "Bearer " + token,
        "Accept": "application/vnd.github+json",
        "User-Agent": "workbuddy-sync",
        "X-GitHub-Api-Version": "2022-11-28",
    }
    if content_type:
        h["Content-Type"] = content_type
    return h


def request(url, token, data=None, method=None, content_type="application/json", retries=3, timeout=120):
    body = None
    if data is not None:
        body = data if isinstance(data, bytes) else json.dumps(data).encode("utf-8")
    for attempt in range(retries):
        try:
            req = urllib.request.Request(url, data=body, headers=api_headers(token, content_type),
                                         method=method or ("POST" if body is not None else "GET"))
            with urllib.request.urlopen(req, timeout=timeout) as r:
                raw = r.read()
                return (json.loads(raw) if raw else {}), dict(r.headers)
        except urllib.error.HTTPError as e:
            detail = e.read().decode("utf-8", "ignore")[:400]
            if attempt == retries - 1:
                raise RuntimeError("HTTP %s %s -> %s" % (e.code, url, detail))
        except (urllib.error.URLError, TimeoutError, OSError) as e:
            if attempt == retries - 1:
                raise RuntimeError("network error %s -> %s" % (url, e))
        time.sleep(2 * (attempt + 1))


def local_files():
    result = {}
    for cur, dirs, files in os.walk(ROOT):
        dirs[:] = [d for d in dirs if d not in EX_DIRS]
        rel = os.path.relpath(cur, ROOT).replace("\\", "/")
        for name in files:
            if name in EX_FILES or name.endswith(EX_SUFFIX):
                continue
            path = (rel + "/" if rel != "." else "") + name
            with open(os.path.join(cur, name), "rb") as f:
                blob = f.read()
            result[path] = blob
    return result


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", required=True)
    ap.add_argument("--code", type=int, required=True)
    ap.add_argument("--message", default=None)
    args = ap.parse_args()

    token = os.environ.get("GITHUB_TOKEN", "")
    if not token:
        raise SystemExit("GITHUB_TOKEN 未设置")
    message = args.message or ("v%s: 详情页芯片黄字修复 + 加速源二维码远程填写 + 历史页焦点落在第一条"
                               % args.version)

    # --- 1. 计算差异 ---
    br, _ = request(API + "/branches/" + BRANCH, token)
    base = br["commit"]["sha"]
    tree, _ = request(API + "/git/trees/" + base + "?recursive=1", token, timeout=180)
    remote = {i["path"]: i["sha"] for i in tree["tree"] if i["type"] == "blob"}
    local = local_files()
    changed = {}
    for path, blob in local.items():
        sha = hashlib.sha1(b"blob " + str(len(blob)).encode() + b"\0" + blob).hexdigest()
        if remote.get(path) != sha:
            changed[path] = blob
    print("base commit : %s" % base)
    print("changed     : %d files (remote-only preserved: %d)"
          % (len(changed), len(set(remote) - set(local))))
    if not changed:
        print("无源码差异，跳过提交")
        return

    # --- 2. 创建 blobs 与 tree ---
    entries = []
    for i, (path, blob) in enumerate(sorted(changed.items()), 1):
        obj, _ = request(API + "/git/blobs", token,
                         {"content": base64.b64encode(blob).decode("ascii"), "encoding": "base64"})
        entries.append({"path": path, "mode": "100644", "type": "blob", "sha": obj["sha"]})
        if i % 10 == 0 or i == len(changed):
            print("  blobs %d/%d" % (i, len(changed)))
    new_tree, _ = request(API + "/git/trees", token, {"base_tree": tree["sha"], "tree": entries})
    commit, _ = request(API + "/git/commits", token,
                        {"message": message, "tree": new_tree["sha"], "parents": [base]})
    request(API + "/git/refs/heads/" + BRANCH, token,
            {"sha": commit["sha"], "force": False}, method="PATCH")
    print("new commit  : %s" % commit["sha"])
    print("branch      : %s" % BRANCH)
    # 同步默认分支 main：创建 Release 时 GitHub 默认从 main 打 tag，
    # 若 main 落后于本分支，tag 会指向旧版源码（历史坑：v5.6.81 tag 源码实际是 5.6.80）。
    try:
        request(API + "/git/refs/heads/main", token,
                {"sha": commit["sha"], "force": False}, method="PATCH")
        print("main        : synced to %s" % commit["sha"][:12])
    except RuntimeError as e:
        raise SystemExit("main 无法 fast-forward 到本次提交，拒绝发布以免 tag 落后：%s" % e)

    # --- 3. 创建或复用 Release ---
    tag = "v" + args.version
    created = False
    meta = json.load(open(os.path.join(ROOT, "Release", "leanback-armeabi_v7a.json"),
                          encoding="utf-8"))
    raw_notes = meta.get("notes", "")
    notes = raw_notes.splitlines() if isinstance(raw_notes, str) else list(raw_notes)
    body_lines = ["%s（versionCode %d）" % (meta.get("desc", tag), args.code), ""]
    body_lines += ["- " + n for n in notes if n.strip()]
    body_lines += ["- " + n for n in meta.get("changelog", [])[:8]]
    body = "\n".join(body_lines)
    try:
        rel, _ = request(API + "/releases/tags/" + tag, token)
        # Release 已存在时同步一次说明正文（JSON 更新后保持一致）
        if rel.get("body") != body:
            rel, _ = request(API + "/releases/" + str(rel["id"]), token,
                             {"body": body}, method="PATCH")
        # 校正已存在 tag 的指向，避免历史遗留的“tag 落后一版”
        try:
            ref, _ = request(API + "/git/ref/tags/" + tag, token)
            target = ref["object"]
            if target["type"] == "tag":
                tag_obj, _ = request(API + "/git/tags/" + target["sha"], token)
                target_sha = tag_obj["object"]["sha"]
            else:
                target_sha = target["sha"]
            if target_sha != commit["sha"]:
                request(API + "/git/refs/tags/" + tag, token,
                        {"sha": commit["sha"], "force": True}, method="PATCH")
                print("tag fixed   : %s -> %s" % (tag, commit["sha"][:12]))
        except RuntimeError as e:
            if "HTTP 404" not in str(e):
                raise
    except RuntimeError as e:
        if "HTTP 404" not in str(e):
            raise
        rel, _ = request(API + "/releases", token, {
            "tag_name": tag, "name": tag, "body": body,
            "target_commitish": commit["sha"],
            "draft": False, "prerelease": False,
        })
        created = True
    print("release     : %s (%s), body updated" % (tag, "created" if created else "reused"))

    # --- 4. 上传资产（明确不含源码 zip）---
    # APK 用清单里的带版本号文件名（如 leanback-armeabi_v7a-5.6.66.apk），
    # 避免与旧版本同名文件命中代理缓存，或被手机里旧下载文件覆盖安装。
    assets = []
    for base_apk, manifest in [
        ("Release/apk/leanback-armeabi_v7a.apk", "Release/leanback-armeabi_v7a.json"),
        ("Release/apk/mobile-arm64_v8a.apk", "Release/mobile-arm64_v8a.json"),
    ]:
        meta = json.load(open(os.path.join(ROOT, manifest), encoding="utf-8"))
        apk_name = meta.get("apk") or os.path.basename(base_apk)
        local_apk = "Release/apk/" + apk_name
        if not os.path.isfile(os.path.join(ROOT, local_apk)):
            local_apk = base_apk
        # 只上传带版本号的 APK 资产（用户约定）：下载地址由清单指向版本化 URL。
        assets.append((local_apk, apk_name))
        assets.append((manifest, os.path.basename(manifest)))
    existing = {a["name"]: a for a in rel.get("assets", [])}
    for rel_path, name in assets:
        fpath = os.path.join(ROOT, rel_path)
        if not os.path.isfile(fpath):
            raise SystemExit("资产缺失: " + rel_path)
        size = os.path.getsize(fpath)
        with open(fpath, "rb") as f:
            data = f.read()
        digest = "sha256:" + hashlib.sha256(data).hexdigest()
        if name in existing and existing[name].get("digest") == digest:
            print("  skip       : %s (%.1f MB, already uploaded)" % (name, size / 1024 / 1024))
            continue
        if name in existing:
            # 内容不一致（同名同大小也可能内容不同）-> 删除旧资产再传
            request(API + "/releases/assets/" + str(existing[name]["id"]), token, method="DELETE")
        upload_url = "%s/releases/%s/assets?name=%s" % (
            UPLOAD, rel["id"], urllib.parse.quote(name))
        asset, _ = request(upload_url, token, data, content_type="application/octet-stream",
                           retries=4, timeout=600)
        print("  uploaded   : %s (%.1f MB, id %s)" % (name, size / 1024 / 1024, asset["id"]))
    # 固定名别名与版本化资产同内容，无需额外清理：内容一致时按 digest 跳过上传。
    # 更新检测主通道：客户端优先读 releases/download/update-channel/<manifest>.json，
    # 该 Release 不存在时会回退到易被 CDN/代理缓存的 releases/latest/download，从而拿到旧清单。
    sync_update_channel(token)

    print("DONE: %s" % rel["html_url"])


def sync_update_channel(token):
    """把双端清单同步到常驻 update-channel 通道（预发布标记，避免影响 releases/latest）。"""
    tag = "update-channel"
    try:
        rel, _ = request(API + "/releases/tags/" + tag, token)
    except RuntimeError as e:
        if "HTTP 404" not in str(e):
            raise
        rel, _ = request(API + "/releases", token, {
            "tag_name": tag, "name": tag,
            "body": "更新检测常驻清单通道，由发布脚本自动覆盖，请勿手工修改。",
            "draft": False, "prerelease": True,
        })
    existing = {a["name"]: a for a in rel.get("assets", [])}
    # update-channel 只承载清单 JSON：APK 下载地址在清单内指向版本化 Release，
    # 通道上放 APK 属冗余（旧客户端的固定名回退由最新 Release 的固定名别名承担）。
    channel_assets = [
        ("Release/leanback-armeabi_v7a.json", "leanback-armeabi_v7a.json"),
        ("Release/mobile-arm64_v8a.json", "mobile-arm64_v8a.json"),
    ]
    for rel_path, name in channel_assets:
        fpath = os.path.join(ROOT, rel_path)
        with open(fpath, "rb") as f:
            data = f.read()
        digest = "sha256:" + hashlib.sha256(data).hexdigest()
        current = existing.get(name)
        if current is not None and current.get("digest") == digest:
            print("  channel    : %s already current" % name)
            continue
        if current is not None:
            request(API + "/releases/assets/" + str(current["id"]), token, method="DELETE")
        upload_url = "%s/releases/%s/assets?name=%s" % (
            UPLOAD, rel["id"], urllib.parse.quote(name))
        request(upload_url, token, data, content_type="application/octet-stream",
                retries=4, timeout=120)
        print("  channel    : %s updated" % name)


if __name__ == "__main__":
    main()
