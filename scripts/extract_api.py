#!/usr/bin/env python3
"""Extract DataApi method keys and endpoints from the disassembled Hermes bundle.

Usage:
    scripts/extract_api.py [decompile/bundle.hasm]

Requires a local `decompile/bundle.hasm` (produced by hermes-dec from the
original APK; not committed). Prints a JSON array of discovered DataApi methods.
"""

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT = ROOT / "decompile" / "bundle.hasm"


def main() -> int:
    path = Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT
    text = path.read_text(encoding="utf-8", errors="replace")
    marker = "r0 = new Array(44);"
    idx = text.find(marker)
    if idx < 0:
        raise SystemExit("DataApi method array not found in bundle.hasm")
    block = text[max(0, idx - 4000): idx + 520000]
    keys = [
        (m.group(1), m.start())
        for m in re.finditer(
            r"r\d+ = '([A-Za-z0-9_]+)';\s*\n\s*r4\['key'\] = r\d+;", block
        )
    ]
    result = []
    for i, (key, pos) in enumerate(keys):
        end = keys[i + 1][1] if i + 1 < len(keys) else len(block)
        seg = block[pos:end]
        gen = seg.find("case 0:")
        g = seg[gen:] if gen >= 0 else seg
        strings = []
        for m in re.finditer(r"= '([^']*)';", g):
            value = m.group(1)
            if value.startswith("/") and value not in strings:
                strings.append(value)
        for m in re.finditer(r"'endpoint': '([^']+)'", g):
            value = m.group(1)
            if value.startswith("/") and value not in strings:
                strings.append(value)
        methods = []
        for m in re.finditer(r"= '(GET|POST|DELETE|PUT)'", g):
            if m.group(1) not in methods:
                methods.append(m.group(1))
        result.append({
            "method_key": key,
            "http_methods": methods,
            "path_fragments": strings[:12],
        })
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
