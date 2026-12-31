"""Tries feeds that are not in sources.json yet. Writes test/results.json; touches no live data."""
import json, re, sys, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import urljoin, urlsplit
sys.path.insert(0, str(Path(__file__).parent.parent))
import requests, trafilatura
import build

def probe(line):
    topic, name, feeds = line.split("|")
    source = {"id": name, "feeds": feeds.split()}
    home = "https://" + urlsplit(source["feeds"][0]).netloc + "/"
    out = {"topic": topic, "name": name}
    try:
        items, feed, out["problems"] = build.read(source)
        if not items:  # the site may name its feed on its front page
            try:
                page = requests.get(home, headers={"User-Agent": build.AGENT}, timeout=20)
                out["home"] = page.status_code
                links = [m for m in re.findall(r"<link[^>]+>", page.text) if re.search(r"application/(rss|atom)", m)]
                source["feeds"] = [urljoin(page.url, re.search(r"""href=["']([^"']+)""", m)[1].replace("&amp;", "&")) for m in links][:3]
                items, feed, more = build.read(source)
                out["problems"] += more
            except Exception as error:
                out["home"] = type(error).__name__
        out["feed"] = feed
        out["items"] = [[time.strftime("%Y-%m-%d", time.gmtime(i["at"])), i["title"], i["_blurb"][:160], len(i["_text"]), i["url"]] for i in items]
        out["pages"] = []
        for item in items[:2]:
            try:
                if not build.allowed(item["url"]):
                    out["pages"].append("robots.txt forbids"); continue
                body = build.load(item["url"], 5_000_000)
                meta = trafilatura.extract_metadata(body)
                out["pages"].append([len(trafilatura.extract(body) or ""), bool(meta and meta.image)])
            except Exception as error:
                out["pages"].append(str(error)[:80])
    except Exception as error:
        out["error"] = repr(error)[:200]
    return out

here = Path(__file__).parent
lines = [l for l in (here / "candidates.txt").read_text().splitlines() if l.strip()]
with ThreadPoolExecutor(8) as pool:
    results = list(pool.map(probe, lines))
(here / "results.json").write_text(json.dumps(results, indent=1, ensure_ascii=False))
