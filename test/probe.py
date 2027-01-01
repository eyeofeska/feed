"""Tries feeds and how deep their archives go. Writes test/results.json; touches no live data."""
import json, sys, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent.parent))
import feedparser, requests, trafilatura
import build

def get(feed):
    reply = requests.get(feed, headers={"User-Agent": build.AGENT}, timeout=20)
    return reply.status_code, feedparser.parse(reply.content).entries

def probe(line):
    topic, name, feeds = line.split("|")
    out = {"topic": topic, "name": name, "problems": [], "items": []}
    for feed in feeds.split():
        try:
            code, entries = get(feed)
        except Exception as error:
            out["problems"].append(type(error).__name__); continue
        if not entries:
            out["problems"].append(f"{code} empty"); continue
        out["feed"] = feed
        row = lambda e: [time.strftime("%Y-%m-%d", e.get("published_parsed") or e.get("updated_parsed") or time.gmtime(0)), build.clean(e.get("title"))[:110], len(build.prose(max([c.get("value") or "" for c in e.get("content", [])] + [e.get("summary") or ""], key=len))), e.get("link", "")]
        out["items"] = [row(e) for e in entries]
        try:  # page 2 of a WordPress archive
            code, more = get(feed + ("&" if "?" in feed else "?") + ("start-index=26" if "blogspot" in feed else "paged=2"))
            out["page2"] = [row(e) for e in more if e.get("link") not in {x[3] for x in out["items"]}]
        except Exception as error:
            out["page2"] = []
        out["pages"] = []
        for item in out["items"][:2]:
            try:
                if not build.allowed(item[3]):
                    out["pages"].append("robots"); continue
                page = build.load(item[3], 5_000_000)
                about = trafilatura.extract_metadata(page)
                out["pages"].append(["LOCKED" if build.is_locked(page) else "open", len(trafilatura.extract(page) or ""), bool(about and about.image)])
            except Exception as error:
                out["pages"].append(str(error)[:16])
        break
    return out

here = Path(__file__).parent
lines = [l for l in (here / "candidates.txt").read_text().splitlines() if l.strip()]
with ThreadPoolExecutor(30) as pool:
    (here / "results.json").write_text(json.dumps(list(pool.map(probe, lines)), ensure_ascii=False))
