"""Turns work/draft.json into picks.json, checks it and pushes it to branch picks.

draft.json: [{"key": ..., "teaser": ..., "summary": ...}, ...], best first.
An entry with only "key" reuses the teaser and summary of the current list.
python3 publish.py --check stops before the push.
"""
import json
import re
import subprocess
import sys
import time
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).parent
LEAST = {"world": 10, "land": 6, "architecture": 6, "tech": 4, "hopeful": 4}


def git(*args):
    subprocess.run(["git", "-C", str(ROOT), *args], check=True)


def load(name, default):
    path = ROOT / name
    return json.loads(path.read_text()) if path.exists() else default


feed = load("work/feed.json", None)
known = {i["key"]: i for i in feed["items"]}
old = {i["url"]: i for i in load("picks.json", {"items": []})["items"]}
now = int(time.time())
items, wrong = [], []
for entry in load("work/draft.json", None):
    item = known.get(entry["key"])
    if not item:
        wrong.append(f"{entry['key']}: not in feed.json")
        continue
    source = feed["sources"][item["source"]]
    copy = entry if entry.get("summary") else old.get(item["url"], {})
    teaser, summary = (" ".join((copy.get(k) or "").split()) for k in ("teaser", "summary"))
    pick = {
        "url": item["url"], "title": item["title"], "source": item["source"], "topic": source["topic"],
        "published": item["at"], "key": item["key"] if item["pic"] else None, "visual": bool(source.get("visual")),
        "rank": len(items) + 1, "teaser": teaser, "summary": summary,
    }
    if item.get("full"):
        pick["full"] = item["full"]
    items.append(pick)
    for name, text, low, high in (("teaser", teaser, 20, 110), ("summary", summary, 80, 700)):
        if not low <= len(text) <= high:
            wrong.append(f"{entry['key']}: {name} has {len(text)} characters, wanted {low} to {high}")
        if re.search(r"—|\s–\s|\bnot (just|only|merely|simply)\b|\b(isn't|is not|aren't|are not)\b[^.]{0,60}, (it's|it is|they're|they are)\b", text, re.I):
            wrong.append(f"{entry['key']}: {name} has an em dash or a 'not X, it's Y' phrase")

news = Counter(i["topic"] for i in items if not i["visual"])
wrong += [f"{topic}: {news[topic]} stories, wanted at least {n}" for topic, n in LEAST.items() if news[topic] < n]
if not 34 <= len(items) <= 45:
    wrong.append(f"{len(items)} stories, wanted about 40")
if sum(i["visual"] for i in items) > 3:
    wrong.append("more than 3 infographics")
if sum("trump" in (i["title"] + i["teaser"] + i["summary"]).lower() for i in items) > 1:
    wrong.append("more than 1 Trump story")
if len({i["url"] for i in items}) < len(items):
    wrong.append("a story is in twice")
if wrong:
    sys.exit("Not published:\n" + "\n".join(wrong))

(ROOT / "picks.json").write_text(json.dumps({"version": 1, "at": now, "items": items}, ensure_ascii=False, indent=1) + "\n")
history = {u: t for u, t in load("history.json", {}).items() if t > now - 60 * 86400}
for item in items:
    history.setdefault(item["url"], now)
(ROOT / "history.json").write_text(json.dumps(history, indent=0) + "\n")
print(len(items), "stories:", dict(news), "+", sum(i["visual"] for i in items), "infographics")
if "--check" not in sys.argv:
    git("add", "picks.json", "history.json")
    git("commit", "-q", "-m", "Daily picks")
    git("push", "-q", "origin", "HEAD:refs/heads/picks")
    print("Pushed to picks")
