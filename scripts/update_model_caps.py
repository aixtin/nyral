#!/usr/bin/env python3
"""从 models.dev 拉三家预设供应商的模型能力, 生成 ModelCapsGenerated.kt。

只对准内置预设三家: deepseek / zhipu(zhipuai) / mimo(xiaomi)。
人工修正放 scripts/model_caps_overrides.json, 脚本合并但不覆盖该文件。
拉取/校验失败直接退出非零, 不写半成品。
"""
import json
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "app/src/main/java/all/ModelCapsGenerated.kt"
OVERRIDES = ROOT / "scripts/model_caps_overrides.json"
API = "https://models.dev/api.json"
# 咱们预设 id -> models.dev provider id
PROVIDERS = {"deepseek": "deepseek", "zhipu": "zhipuai", "mimo": "xiaomi"}
CAP_ORDER = ["text", "image", "video", "audio", "tool"]


def fetch() -> dict:
    req = urllib.request.Request(API, headers={"User-Agent": "nyral-model-caps-updater"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.load(r)


def caps_of(m: dict) -> list:
    inputs = (m.get("modalities") or {}).get("input") or []
    caps = [c for c in CAP_ORDER if c in inputs]
    if "text" not in caps:
        caps.insert(0, "text")
    if m.get("tool_call"):
        caps.append("tool")
    return caps


def main() -> int:
    data = fetch()
    overrides = {}
    if OVERRIDES.exists():
        overrides = json.loads(OVERRIDES.read_text(encoding="utf-8"))

    table = {}
    for ours, theirs in PROVIDERS.items():
        models = (data.get(theirs) or {}).get("models") or {}
        if not models:
            print(f"FAIL: models.dev 无 {theirs} 模型, 不写半成品", file=sys.stderr)
            return 1
        entries = {}
        for mid, m in models.items():
            caps = caps_of(m)
            ov = (overrides.get(ours) or {}).get(mid.lower()) or {}
            for c in ov.get("add_caps", []):
                if c not in caps:
                    caps.append(c)
            caps = [c for c in CAP_ORDER if c in caps and c not in ov.get("remove_caps", [])]
            entries[mid.lower()] = {
                "caps": caps,
                "context": int((m.get("limit") or {}).get("context") or 0),
                "reasoning": bool(m.get("reasoning")),
            }
        # 人工补充 models.dev 还没有的型号
        for mid, ov in (overrides.get(ours) or {}).items():
            if mid not in entries and ov.get("caps"):
                entries[mid] = {
                    "caps": [c for c in CAP_ORDER if c in ov["caps"]],
                    "context": int(ov.get("context") or 0),
                    "reasoning": bool(ov.get("reasoning")),
                }
        table[ours] = dict(sorted(entries.items()))
        print(f"{ours} ({theirs}): {len(entries)} models")

    lines = [
        "package io.github.aixtin.nyral",
        "",
        "// 自动生成, 勿手改: scripts/update_model_caps.py 每日从 models.dev 拉取三家预设供应商能力。",
        "// 人工修正放 scripts/model_caps_overrides.json, 脚本合并生成, 不会被冲掉。",
        "// 思考档位参数映射与视频直发标记仍是人工规则(ApiCurrent/ModelSnapshot), 不在此表。",
        "internal data class GeneratedModelCaps(val caps: Set<String>, val context: Int, val reasoning: Boolean)",
        "",
        "internal val GENERATED_MODEL_CAPS: Map<String, Map<String, GeneratedModelCaps>> = mapOf(",
    ]
    for ours in PROVIDERS:
        lines.append(f'    "{ours}" to mapOf(')
        for mid, e in table[ours].items():
            caps = ", ".join(f'"{c}"' for c in e["caps"])
            lines.append(
                f'        "{mid}" to GeneratedModelCaps(setOf({caps}), {e["context"]}, '
                f'{"true" if e["reasoning"] else "false"}),'
            )
        lines.append("    ),")
    lines.append(")")
    lines.append("")
    OUT.write_text("\n".join(lines), encoding="utf-8")
    print(f"wrote {OUT.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
