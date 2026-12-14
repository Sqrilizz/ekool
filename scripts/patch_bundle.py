#!/usr/bin/env python3
"""Apply the OLED palette to the extracted Hermes bundle.

Usage:
    scripts/patch_bundle.py [bundle] [output]

Default input/output: work/decoded/assets/index.android.bundle.
All replacements are same-length ASCII, so Hermes string table offsets stay valid.
"""

from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_BUNDLE = ROOT / "work" / "decoded" / "assets" / "index.android.bundle"

REPLACEMENTS = [
    (b"#161718", b"#000000"),  # base background -> true black
    (b"#1A2027", b"#0A0A0A"),  # dark palette / surfaces
    (b"#374151", b"#1A1A1A"),  # borders / secondary surfaces
    (b"#1a2027", b"#0C0C0C"),  # card surfaces -> neutral near-black
    (b"#1F1F1F", b"#1A1A1A"),  # borders -> neutral hairline
    (b"#F3F4F6", b"#E7E9EC"),  # primary text -> off-white
    (b"#489FFE", b"#4E9FE8"),  # accent -> slightly softened blue
]


def main() -> int:
    src = Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT_BUNDLE
    dst = Path(sys.argv[2]) if len(sys.argv) > 2 else src
    data = src.read_bytes()
    for old, new in REPLACEMENTS:
        assert len(old) == len(new), (old, new)
        count = data.count(old)
        if count:
            print(f"{old.decode()} -> {new.decode()} ({count})")
        data = data.replace(old, new)
    dst.write_bytes(data)
    print(f"written {dst} ({len(data)} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
