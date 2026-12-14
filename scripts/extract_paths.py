#!/usr/bin/env python3
import collections
import re
import sys
from pathlib import Path

root = Path(__file__).resolve().parent.parent
target = Path(sys.argv[1]) if len(sys.argv) > 1 else root / "decompile" / "bundle.hasm"
lines = target.read_text(encoding="utf-8", errors="replace").split("\n")
res = collections.defaultdict(list)
for i, l in enumerate(lines, 1):
    for part in l.split("'"):
        if part.startswith("/") and 1 < len(part) < 120 and ' ' not in part and '\\' not in part:
            if any(x in part for x in ('node_modules', '/assets/', 'runner/work', '.ts', '.tsx', '/home/', '/array/')):
                continue
            res[part].append(i)
for s in sorted(res):
    print(s, '->', res[s][:6])
