#!/usr/bin/env python3
"""Build the bundled South African community spam list (assets/spam_sa.json).

No machine-readable public SA spam feed exists, so this script scrapes the
public community reports that do exist:

  - whocallsme.co.za   recent reports + per-category pages
  - petsplace.co.za    static scam-number lists (aa419.org-verified)
  - checkjobscam.co.za scam name pages with reported phone numbers

Usage:
    python3 scripts/make_sa_seed.py [output.json]
    # default output: app/src/main/assets/spam_sa.json

Output format matches scripts/make_seed.py so the app's SeedLoader parses
it. Re-run any time to refresh the bundled snapshot, then commit the
generated asset. The app loads it on first run (origin "sa"); users toggle
it on the Feeds screen.

Numbers are community reports, not verified fraud determinations; the app
mitigates false positives with the 24 h permit escape hatch.
"""

import json
import re
import sys
import time
import urllib.request
from datetime import date
from pathlib import Path

UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126 Safari/537.36"
TIMEOUT = 25

# SA numbers are 10 digits starting with 0 (06x/07x/08x mobile, 01x-05x landline).
SA_NUM = re.compile(r"(?<!\d)(0\d{9})(?!\d)")
INTL_27 = re.compile(r"(?<!\d)\+27(\d{9})(?!\d)")
INTL_0027 = re.compile(r"(?<!\d)0027(\d{9})(?!\d)")
WCM_NUMBER = re.compile(r"href=\"https?://whocallsme\.co\.za/number/(\d+)\"")
SLUG = re.compile(r"href=\"/scams/([a-z0-9-]+)\"")


def fetch(url: str) -> str:
    """GET a URL; retry twice; decode utf-8 with cp1252 fallback (petsplace)."""
    last = None
    for attempt in range(3):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=TIMEOUT) as r:
                raw = r.read()
            try:
                return raw.decode("utf-8")
            except UnicodeDecodeError:
                return raw.decode("cp1252", errors="replace")
        except Exception as e:  # noqa: BLE001 - network; report and retry
            last = e
            time.sleep(2 * (attempt + 1))
    print(f"  ! giving up on {url}: {last}", file=sys.stderr)
    return ""


def normalize(tok: str) -> str:
    """Normalize a raw token to a 10-digit SA national number, or ''."""
    m = INTL_27.fullmatch(tok) or INTL_0027.fullmatch(tok)
    if m:
        return "0" + m.group(1)
    m = SA_NUM.fullmatch(tok)
    if m:
        return m.group(1)
    return ""


def extract(html: str) -> set[str]:
    out = set()
    for m in SA_NUM.finditer(html):
        out.add(m.group(1))
    for m in INTL_27.finditer(html):
        out.add("0" + m.group(1))
    for m in INTL_0027.finditer(html):
        out.add("0" + m.group(1))
    return out


def keep(n: str) -> bool:
    """10-digit SA national format; drop all-same-digit placeholders."""
    return bool(n) and len(n) == 10 and n[0] == "0" and len(set(n)) > 1


def main() -> None:
    out_path = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent.parent / "app/src/main/assets/spam_sa.json"
    per_source: dict[str, set[str]] = {}

    print("whocallsme.co.za …")
    wcm = set()
    for page in ("/recent-reports", "/category/scam", "/category/fraud", "/category/spam", "/category/telemarketer"):
        h = fetch("https://whocallsme.co.za" + page)
        if not h:
            continue
        nums = set(WCM_NUMBER.findall(h))
        wcm |= {n for n in nums if keep(n)}
        wcm |= {n for n in extract(h) if keep(n)}
        time.sleep(0.5)
    per_source["whocallsme"] = wcm

    print("petsplace.co.za …")
    pp = set()
    for page in ("scam-numbers.htm", "scam-numbers1.htm", "scam-numbers2.htm", "scam-numbers3.htm"):
        h = fetch("https://www.petsplace.co.za/" + page)
        if not h:
            continue
        pp |= {n for n in extract(h) if keep(n)}
        time.sleep(0.5)
    per_source["petsplace"] = pp

    print("checkjobscam.co.za …")
    cj = set()
    h = fetch("https://checkjobscam.co.za/scams")
    if h:
        cj |= {n for n in extract(h) if keep(n)}
        slugs = sorted(set(SLUG.findall(h)))
        print(f"  {len(slugs)} scam pages")
        for i, s in enumerate(slugs, 1):
            page = fetch(f"https://checkjobscam.co.za/scams/{s}")
            if page:
                cj |= {n for n in extract(page) if keep(n)}
            if i % 20 == 0:
                print(f"  {i}/{len(slugs)}")
            time.sleep(0.3)
    per_source["checkjobscam"] = cj

    all_numbers = sorted(set().union(*per_source.values()))
    for name, nums in per_source.items():
        print(f"  {name}: {len(nums)}")
    print(f"total unique: {len(all_numbers)}")
    if not all_numbers:
        sys.exit("no numbers extracted; aborting (check the sites)")

    today = date.today().isoformat()
    doc = {
        "version": f"snapshot-{today}",
        "updated": today,
        "source": "whocallsme.co.za + petsplace.co.za (aa419.org-verified) + checkjobscam.co.za — community reports, build-time snapshot",
        "numbers": all_numbers,
        "types": ["spam"] * len(all_numbers),
        "reports": [1] * len(all_numbers),
    }
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(doc, indent=1) + "\n", encoding="utf-8")
    print(f"wrote {out_path} ({out_path.stat().st_size // 1024} KiB)")
    print("sample:", all_numbers[:10])


if __name__ == "__main__":
    main()
