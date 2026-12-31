"""Reads every publication in sources.json and writes feed.json (headlines) and STATUS.md (what worked).

sources.json is the only file to edit. A source that fails keeps its last headlines.
"""
import calendar
import html
import json
import re
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import feedparser
import requests

ROOT = Path(__file__).parent
AGENT = "eyeofeska-feed/1.0 (+https://github.com/eyeofeska/feed)"
PER_SOURCE = 10          # headlines kept from each publication
MAX_AGE_DAYS = 45        # older ones go, but a slow publication keeps its newest 2
MAX_TITLE = 160
SKIP = re.compile(r"\b(sponsored|giveaway|gift guide|newsletter|webinar)\b", re.I)
NOW = int(time.time())


def clean(text):
    return re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]*>", "", text or ""))).strip()


def parse(body):
    items = []
    for entry in feedparser.parse(body).entries:
        when = entry.get("published_parsed") or entry.get("updated_parsed")
        title, url = clean(entry.get("title")), (entry.get("link") or "").strip()
        if not when or not title or len(title) > MAX_TITLE or SKIP.search(title):
            continue
        if not url.startswith("https://") or len(url) > 380:
            continue
        items.append({"title": title, "url": url, "at": min(calendar.timegm(when), NOW)})
    items.sort(key=lambda item: -item["at"])
    fresh = NOW - MAX_AGE_DAYS * 86400
    return [item for n, item in enumerate(items) if n < 2 or item["at"] > fresh][:PER_SOURCE]


def read(source):
    """Returns (items, feed that worked, problems)."""
    problems = []
    for feed in source["feeds"]:
        try:
            reply = requests.get(feed, headers={"User-Agent": AGENT}, timeout=30)
            if reply.status_code != 200:
                problems.append(f"{feed} answered {reply.status_code}")
                continue
            items = parse(reply.content)
            if items:
                return items, feed, problems
            problems.append(f"{feed} has no usable items")
        except requests.RequestException as error:
            problems.append(f"{feed}: {type(error).__name__}")
    return [], None, problems


def main():
    config = json.loads((ROOT / "sources.json").read_text())
    sources = config["sources"]
    path = ROOT / "feed.json"
    old = json.loads(path.read_text())["items"] if path.exists() else []
    with ThreadPoolExecutor(8) as pool:
        results = list(pool.map(read, sources))

    out, rows = [], []
    for source, (items, feed, problems) in zip(sources, results):
        kept = [{"source": source["id"], **item} for item in items] or [item for item in old if item["source"] == source["id"]]
        out += kept
        newest = time.strftime("%Y-%m-%d", time.gmtime(kept[0]["at"])) if kept else ""
        state = "ok" if feed else ("old headlines" if kept else "FAILED")
        rows.append(f"| {source['name']} | {source['topic']} | {state} | {len(kept)} | {newest} | {feed or ''} | {'; '.join(problems)} |")
        print(state, source["name"], len(kept), newest, feed or "", problems)

    seen, unique = set(), []
    for item in sorted(out, key=lambda item: -item["at"]):
        if item["url"] not in seen:
            seen.add(item["url"])
            unique.append(item)
    if not unique:
        raise SystemExit("No source answered, so nothing was written")

    lookup = {source["id"]: {"name": source["name"], "topic": source["topic"]} for source in sources}
    path.write_text(json.dumps({"at": NOW, "topics": config["topics"], "sources": lookup, "items": unique}, ensure_ascii=False, separators=(",", ":")))
    (ROOT / "STATUS.md").write_text(
        f"# Status\n\nLast run: {time.strftime('%Y-%m-%d %H:%M', time.gmtime(NOW))} UTC, {len(unique)} headlines.\n\n"
        "| Publication | Topic | State | Headlines | Newest | Feed | Problems |\n|---|---|---|---|---|---|---|\n" + "\n".join(rows) + "\n")


if __name__ == "__main__":
    main()
