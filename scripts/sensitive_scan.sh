#!/usr/bin/env bash
# 发布前敏感扫描（开源平台发布检查清单的可执行版，2026-12-19 重写）。
# 退出码: 0=通过, 1=硬敏感命中, 2=本地具体值配置缺失（不许静默报 0）。
# 用法: bash scripts/sensitive_scan.sh
#
# 设计（上一版的毛病逐条对着改的）:
#  - 具体值（设备序列号/公网与内网地址/debug token/内部邮箱）不在仓库里，
#    读仓库外配置: $NYRAL_SENSITIVE_CONFIG，默认 ~/.config/nyral/sensitive_scan.local，
#    一行一个字面值，# 开头是注释。没配置直接报错退出 2。
#  - 不再整文件豁免任何文件。协作声明早已移到独立仓库，README 里的披露句也没了，
#    旧豁免只会藏东西。本脚本自己也不排除，词表运行时拼接所以不会自命中。
#    唯一的窄豁免是一行真实的第三方记功（见下），认文件、认上游地址、认许可证，
#    三样齐了才放行，身份名这个词本身在别处照样硬敏感。
#  - 品牌只查 AI 助手身份名。模型供应商的功能性引用（API 端点、模型名、协议差异
#    注释、界面里的供应商选项）是产品事实，不算命中，口径见发布检查清单 4.1。
#  - 具体值连二进制和文件名一起查；软敏感全量输出，不再截前 20 行。
set -u
cd "$(git rev-parse --show-toplevel)"

CONFIG="${NYRAL_SENSITIVE_CONFIG:-$HOME/.config/nyral/sensitive_scan.local}"
if [[ ! -f "$CONFIG" ]]; then
  echo "错误: 没找到本地具体值配置 $CONFIG" >&2
  echo "没有它脚本查不了序列号/地址/token 这类具体值，所以拒绝报通过。" >&2
  echo "建法: mkdir -p ~/.config/nyral, 把具体值一行一个写进该文件, chmod 600" >&2
  exit 2
fi
mapfile -t VALUES < <(grep -vE '^\s*(#|$)' "$CONFIG")
if [[ ${#VALUES[@]} -eq 0 ]]; then
  echo "错误: $CONFIG 里一个具体值都没有，拒绝报通过。" >&2
  exit 2
fi

# 词表运行时拼接，避免脚本源码自身命中
B1="$(printf 'Mar%s' 'vis')"; B2="$(printf 'Droid%s' 'Agent')"; B3="$(printf 'Chat%s' 'GPT')"
IDENTITY="${B1}|${B2}|${B3}"
# 通用凭据形态: GitHub(经典+细粒度+OAuth/App)、GitLab、sk-、AWS、Google API key、私钥头
SHAPES='gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|glpat-[A-Za-z0-9_-]{20,}|sk-[A-Za-z0-9]{20,}|AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{30,}|BEGIN (RSA|OPENSSH|EC|DSA|PGP) PRIVATE KEY'
S1="$(printf '连接%s' '卡')"; S2="$(printf '老%s' '板')"; S3="$(printf 'vps_%s' 'key')"
S4="$(printf 'droidagent.%s' 'local')"; S5="$(printf '/opt/%s-memory' 'marvis')"
D="$(printf '1%s' '88')"; A="$(printf 'atin.%s' 'asia')"
SOFT="\\b${D}\\b|dev${D}|${A//./\\.}|${S4}|${S5}|${S1}|${S2}|${S3}|192\\.168\\.[0-9]{1,3}\\.[0-9]{1,3}"

fail=0
echo "== 硬敏感: 本地具体值（${#VALUES[@]} 个，含二进制与文件名，值本身不打印）"
for v in "${VALUES[@]}"; do
  # -a 连二进制一起查, -F 字面值, 只报文件名和行号, 不把命中行打出来
  while IFS= read -r hit; do
    echo "  [命中] ${hit%%:*} (具体值)"; fail=1
  done < <(git grep -a -n -F -e "$v" -- . 2>/dev/null | cut -d: -f1,2)
  while IFS= read -r f; do
    echo "  [命中] 文件名含具体值: $(dirname "$f")/<已隐藏>"; fail=1
  done < <(git ls-files | grep -F -e "$v" || true)
done

echo "== 硬敏感: 凭据形态 + AI 助手身份名"
# 窄豁免（2026-12-21）: THIRD_PARTY_NOTICES.md 里那行「思路参考」是真实的第三方
# 记功——参考过人家的设计就该记人家的名，把它中性化反而是把功劳抹掉。豁免只认
# 这一行的形态: 这份文件、这个上游仓库地址、标了许可证。词表没放开，同一个名字
# 出现在代码注释、README 或这份文件的别处，照样报命中；记功行要是被改得不带
# 地址或许可证了，也会重新报出来，逼人看一眼。
CREDIT="^THIRD_PARTY_NOTICES\\.md:[0-9]+:.*${B2}.*MIT.*github\\.com/muzhou07/${B2}"
while IFS= read -r line; do
  if [[ "$line" =~ $CREDIT ]]; then
    echo "  [豁免] 第三方记功一行（THIRD_PARTY_NOTICES.md，上游地址与许可证俱全）"
    continue
  fi
  echo "  [命中] $line"; fail=1
done < <(git grep -InE "$SHAPES|$IDENTITY" -- . 2>/dev/null)

echo "== 软敏感（人工判断语境，全量）"
SOFT_OUT="$(git grep -InE "$SOFT" -- . 2>/dev/null || true)"
if [[ -n "$SOFT_OUT" ]]; then
  echo "$SOFT_OUT"
  echo "  软敏感共 $(echo "$SOFT_OUT" | wc -l) 行"
else
  echo "  0 行"
fi

if [[ $fail -ne 0 ]]; then echo "结论: 未通过，处理命中项后再发布"; exit 1; fi
echo "结论: 通过（硬敏感 0 命中，无整文件豁免，第三方记功一行除外；软敏感见上，人工判断）"
