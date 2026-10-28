#!/usr/bin/env python3
"""Regenerate app/src/main/assets/spam_seed.json.

Usage:
  make_seed.py [path/to/spam_numbers.json]

With no argument, downloads the latest CallShield community database
(MIT license; includes US FCC/FTC complaint data, PhoneBlock and community
reports). The seed is a compact parallel-array form of that database so the
APK bundles a working offline list from first install.

  python3 scripts/make_seed.py          # download + regenerate
  python3 scripts/make_seed.py file.json  # regenerate from a local copy
"""
import json
import sys
import urllib.request

URL = "https://raw.githubusercontent.com/SysAdminDoc/CallShield/master/data/spam_numbers.json"
OUT = "app/src/main/assets/spam_seed.json"

# Must mirror NumberNormalizer.EMERGENCY in the app.
EMERGENCY = {"112", "911", "999", "10111", "10128", "10177", "10133", "10122"}


def main() -> int:
    src = sys.argv[1] if len(sys.argv) > 1 else URL
    if src.startswith("http"):
        with urllib.request.urlopen(src, timeout=600) as r:
            raw = r.read()
    else:
        raw = open(src, "rb").read()
    db = json.loads(raw)

    numbers, types, reports = [], [], []
    seen = set()
    for n in db.get("numbers", []):
        num = (n.get("number") or "").lstrip("+")
        if not (num.isdigit() and 6 <= len(num) <= 15):
            continue
        if num in EMERGENCY or num in seen:
            continue
        seen.add(num)
        numbers.append(num)
        types.append(n.get("type") or "spam")
        reports.append(int(n.get("reports") or 1))

    seed = {
        "version": db.get("version"),
        "updated": db.get("updated"),
        "source": "CallShield community spam database (MIT license)",
        "numbers": numbers,
        "types": types,
        "reports": reports,
    }
    import os

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w") as f:
        json.dump(seed, f, separators=(",", ":"))
    size = os.path.getsize(OUT)
    print(f"{OUT}: {len(numbers)} numbers, {size // 1024} KiB (version {seed['version']})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
