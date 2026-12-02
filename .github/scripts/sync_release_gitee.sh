#!/usr/bin/env bash
# 把一个 GitHub Release（含 .apk 资产）同步成 Gitee Release。
# 用法: TAG=v2.15.0 GITEE_TOKEN=xxx GH_TOKEN=yyy REPO=aixtin/nyral bash sync_release_gitee.sh
# 幂等: Gitee 上已有同名 release 就复用，已有同名附件就跳过。
set -euo pipefail

API="https://gitee.com/api/v5/repos/aixtin/Nyral"
TAG="${TAG:?缺少 TAG}"
GITEE_TOKEN="${GITEE_TOKEN:?缺少 GITEE_TOKEN}"
GH_TOKEN="${GH_TOKEN:?缺少 GH_TOKEN}"
REPO="${REPO:?缺少 REPO}"

echo "tag=$TAG repo=$REPO"

REL=$(curl -sSL -H "Authorization: Bearer $GH_TOKEN" \
  -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/$REPO/releases/tags/$TAG")

APK_URL=$(printf '%s' "$REL" | python3 -c '
import json, sys
d = json.load(sys.stdin)
print(next((a["browser_download_url"] for a in d.get("assets", []) if a["name"].endswith(".apk")), ""))
')

BODY=$(printf '%s' "$REL" | python3 -c '
import json, sys
print(json.load(sys.stdin).get("body") or "")
')

if [ -z "$APK_URL" ]; then
  echo "GitHub Release 里没有 .apk 资产，跳过"
  exit 0
fi

APK_NAME=$(basename "$APK_URL")
echo "apk=$APK_NAME"
curl -sSL -o /tmp/app.apk "$APK_URL"
ls -l /tmp/app.apk

RID=$(curl -sS "$API/releases/tags/$TAG" 2>/dev/null | python3 -c '
import json, sys
try:
    print(json.load(sys.stdin).get("id") or "")
except Exception:
    print("")
')

if [ -z "$RID" ]; then
  echo "Gitee 上没有该 tag 的 Release，创建之"
  RID=$(curl -sS -X POST "$API/releases" \
    --data-urlencode "access_token=$GITEE_TOKEN" \
    --data-urlencode "tag_name=$TAG" \
    --data-urlencode "name=Nyral $TAG" \
    --data-urlencode "body=$BODY" \
    --data-urlencode "target_commitish=main" \
    | python3 -c '
import json, sys
raw = sys.stdin.read()
try:
    d = json.loads(raw)
except Exception:
    print("创建失败，原始返回: " + raw[:300], file=sys.stderr)
    print("")
    sys.exit(0)
if d.get("id"):
    print(d["id"])
else:
    print("创建失败: " + str(d)[:300], file=sys.stderr)
    print("")
')
fi

if [ -z "$RID" ]; then
  echo "拿不到 Gitee release id，退出"
  exit 1
fi
echo "release_id=$RID"

HAS=$(curl -sS "$API/releases/$RID" | APK_NAME="$APK_NAME" python3 -c '
import json, os, sys
d = json.load(sys.stdin)
name = os.environ["APK_NAME"]
print(1 if any(a.get("name") == name for a in (d.get("assets") or [])) else 0)
')

if [ "$HAS" = "1" ]; then
  echo "同名附件已存在，跳过上传"
  exit 0
fi

echo "上传 $APK_NAME"
curl -sS -X POST "$API/releases/$RID/attach_files" \
  -F "access_token=$GITEE_TOKEN" \
  -F "file=@/tmp/app.apk;filename=$APK_NAME" | head -c 400
echo
echo "完成：$APK_NAME"
