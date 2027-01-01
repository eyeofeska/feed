"""Opens every article of the live feed and notes the signs of a paywall. Writes test/locks.json; touches no live data."""
import json, re, sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent.parent))
import requests, trafilatura
import build
WORDS = re.compile(r"[^.<>]{0,90}\b(subscribe to (read|continue|unlock|access)|subscribers? only|for subscribers|already a (subscriber|member)|(to|and) continue reading|keep reading|area is reserved|register (for|to|now)|free articles?|articles? (remaining|left)|members?[- ]only|unlock (this|the|full|unlimited)|paywall|create (a|your) free account|log ?in to (read|view|continue)|full access|sign in to)[^.<>]{0,90}", re.I)

def signs(item):
    out = {"source": item["source"], "title": item["title"][:90], "url": item["url"]}
    try:
        if not build.allowed(item["url"]):
            return {**out, "state": "robots"}
        page = build.load(item["url"], 5_000_000).decode("utf-8", "replace")
    except Exception as error:
        return {**out, "state": str(error)[:60]}
    out["state"] = "ok"
    out["free"] = re.findall(r'isAccessibleForFree"?\s*:\s*"?(\w+)', page)[:6]
    out["tier"] = re.findall(r"""(?i)<meta[^>]*(?:content_tier|paywall|access-?(?:level|type)|premium)[^>]*>""", page)[:3]
    out["cls"] = sorted(set(re.findall(r"""(?i)(?:class|id)=["'][^"']*?([\w-]*(?:paywall|regwall|piano|locked|tp-container|metered|restricted-content|leaky)[\w-]*)""", page)))[:8]
    seen = re.sub(r"(?is)<(script|style|noscript)\b.*?</\1>", " ", page)
    out["words"] = [re.sub(r"\s+", " ", m[0]).strip()[:150] for m in WORDS.finditer(re.sub(r"<[^>]+>", " ", seen))][:5]
    out["len"] = len(trafilatura.extract(page) or "")
    return out

def group(items):
    return [signs(item) for item in items]

feed = requests.get("https://raw.githubusercontent.com/eyeofeska/feed/data/feed.json", timeout=30).json()
groups = {}
for item in feed["items"]:
    groups.setdefault(item["source"], []).append(item)
with ThreadPoolExecutor(30) as pool:
    results = [row for rows in pool.map(group, groups.values()) for row in rows]
(Path(__file__).parent / "locks.json").write_text(json.dumps(results, indent=0, ensure_ascii=False))
