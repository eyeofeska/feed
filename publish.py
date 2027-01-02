"""Turns work/draft.json into picks.json, checks it and pushes it to branch picks.

draft.json: {"today": [...], "items": [...]}, both best first.
today: {"kind", "title", "points": [3 to 5], "watch": text or null, "keys": [the stories it was written from]}
       kind is conflict, forces, land, ideas or solution, and keeps the mix; it stays out of picks.json.
items: {"key", "teaser", "summary"}, or {"key", "teaser", "points": [3 to 5], "watch"} where the full article was read:
       its summary is then made from the points. An entry with only "key" reuses the copy of the current list.
python3 publish.py --check stops before the push. --same-list keeps "at", for additions to the current list.
A "watch" worth following up also gets "due" ("2027-08", "2027-02-06" or "open") and "words" (1 to 3 that a headline on it must hold, all of them).
It goes into watch.json, where prep.py looks for news on it. "closed": [ids] in the draft ends those that were settled.
A briefing story of kind followup says what became of earlier lines: 1 to 5 points, outside the mix, at most one.
An audio episode in feed.json ("listen", with finished copy) is added by itself at rank 3, for as long as it is there.
--preview publishes an early look at the next list: its stories stay unused for the next daily run.
"""
import calendar
import hashlib
import json
import re
import subprocess
import sys
import time
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).parent
STAY = 5.5  # days that a story may stay in the list
KINDS = {"conflict": 2, "forces": 3, "land": 2, "ideas": 2, "solution": 2, "followup": 1}  # most briefing stories of each kind
LISTEN_RANK = 3
FOLLOW = 30  # days that a watch line with no date stays open, and that one with a date stays after it
MOST_LINES = 40
LEAST = {"world": 6, "land": 4, "architecture": 4, "tech": 3, "hopeful": 3}


def git(*args):
    subprocess.run(["git", "-C", str(ROOT), *args], check=True)


def load(name, default):
    path = ROOT / name
    return json.loads(path.read_text()) if path.exists() else default


def key_of(url):
    return hashlib.sha1(url.encode()).hexdigest()[:12]


def tidy(text):
    return " ".join((text or "").split())


def check(where, text, low, high):
    if not low <= len(text) <= high:
        wrong.append(f"{where}: {len(text)} characters, wanted {low} to {high}: {text[:50]}")
    if re.search(r"\u2014|\s\u2013\s|\bnot (just|only|merely|simply)\b|\b(isn't|is not|aren't|are not)\b[^.]{0,60}, (it's|it is|they're|they are)\b", text, re.I):
        wrong.append(f"{where}: an em dash or a 'not X, it's Y' phrase: {text[:50]}")


def extras(where, entry):
    """The points and the line to watch, checked."""
    points, watch = [tidy(p) for p in entry.get("points") or []], tidy(entry.get("watch")) or None
    least = 1 if entry.get("kind") == "followup" else 3
    if points and not least <= len(points) <= 5:
        wrong.append(f"{where}: {len(points)} points, wanted {least} to 5")
    for text in points + ([watch] if watch else []):
        check(where, text, 15, 200)
    if entry.get("due"):
        follow(where, entry, watch)
    return points, watch


def follow(where, entry, watch):
    """Notes a watch line that later runs look out for."""
    due, words = str(entry["due"]), [tidy(w) for w in entry.get("words") or []]
    if not watch or not re.fullmatch(r"open|20\d\d-(0[1-9]|1[0-2])(-(0[1-9]|[12]\d|3[01]))?", due) or not 1 <= len(words) <= 3 or min(map(len, words)) < 3:
        wrong.append(f"{where}: to follow it up it needs watch, due (2027-08, 2027-02-06 or open) and 1 to 3 words")
        return
    story = known.get((entry.get("keys") or [entry.get("key")])[0]) or {}
    lines[hashlib.sha1(watch.encode()).hexdigest()[:6]] = {
        "title": tidy(entry.get("title") or story.get("title") or old.get(entry.get("key"), {}).get("title")), "watch": watch, "due": due, "words": words, "since": now,
        "urls": [known[k]["url"] for k in entry.get("keys") or [entry.get("key")] if k in known],
    }


def still_open(line):
    if line["due"] == "open":
        return now - line["since"] < FOLLOW * 86400
    year, month, day = (line["due"].split("-") + ["31"])[:3]
    return now < calendar.timegm((int(year), int(month), int(day), 0, 0, 0)) + FOLLOW * 86400


feed = load("work/feed.json", None)
known = {i["key"]: i for i in feed["items"]}
last = load("picks.json", {"items": []})
old = {key_of(i["url"]): i for i in last["items"]}
draft = load("work/draft.json", None)
now = last["at"] if "--same-list" in sys.argv else int(time.time())
items, today, wrong = [], [], []
first = load("history.json", {})
had = load("watch.json", {})
lines = {}
for id in draft.get("closed") or []:
    if id not in had:
        wrong.append(f"closed: no open watch line {id}")
for entry in draft["items"]:
    key, item = entry["key"], known.get(entry["key"])
    before = old.get(key, {})
    if before.get("listen") or (item or {}).get("listen"):
        continue  # added below, or dropped once it has left feed.json
    if item:
        source = feed["sources"][item["source"]]
        pick = {
            "url": item["url"], "title": item["title"], "source": item["source"], "topic": source["topic"],
            "published": item["at"], "key": key if item["pic"] else None, "visual": bool(source.get("visual")),
        }
        if item.get("full"):
            pick["full"] = item["full"]
        if item.get("from"):  # the year of a hand-picked older article
            pick["from"] = item["from"]
    elif before:  # it has left feed.json since it was picked
        pick = {k: before[k] for k in ("url", "title", "source", "topic", "published", "key", "visual", "full", "from") if k in before}
    else:
        wrong.append(f"{key}: not in feed.json")
        continue
    points, watch = extras(key, entry if entry.get("points") else before)
    teaser = tidy(entry.get("teaser") or before.get("teaser"))
    summary = tidy(entry.get("summary") or before.get("summary") or " ".join(p if p[-1] in ".!?" else p + "." for p in points))
    check(f"{key} teaser", teaser, 20, 110)
    check(f"{key} summary", summary, 80, 1100 if points else 700)
    pick |= {"rank": len(items) + 1, "teaser": teaser, "summary": summary}
    if points:
        pick |= {"points": points, "watch": watch}
    items.append(pick)

for story in draft.get("today") or []:
    title = tidy(story["title"])
    check("today title", title, 15, 100)
    points, watch = extras(f"today '{title}'", story)
    sources = [known.get(key) for key in story["keys"]]
    if not points or not sources or None in sources:
        wrong.append(f"today '{title}': needs points, and keys that are in feed.json")
        continue
    links = {feed["sources"][s["source"]]["name"]: s["url"] for s in reversed(sources)}  # one link per publication, the first one named
    today.append({"title": title, "points": points, "watch": watch, "sources": [{"name": n, "url": links[n]} for n in reversed(links)]})
kinds = Counter(story.get("kind") for story in draft.get("today") or [])
wrong += [f"today: kind {kind} is unknown" for kind in kinds if kind not in KINDS]
wrong += [f"today: {kinds[kind]} stories of kind {kind}, at most {most}" for kind, most in KINDS.items() if kinds[kind] > most]
if today and sum(kinds[kind] > 0 for kind in ("land", "ideas", "solution")) < 2:
    wrong.append("today: needs stories of at least 2 of the kinds land, ideas and solution")
if today and not 5 <= len(today) <= 8:
    wrong.append(f"today: {len(today)} stories, wanted 5 to 8")
if sum("trump" in s["title"].lower() for s in today) > 1:
    wrong.append("today: more than 1 title about Trump")

news = Counter(i["topic"] for i in items if not i["visual"])
wrong += [f"{topic}: {news[topic]} stories, wanted at least {n}" for topic, n in LEAST.items() if news[topic] < n]
if not 22 <= len(items) <= 45:
    wrong.append(f"{len(items)} stories, wanted about 25")
if sum(i["visual"] for i in items) > 3:
    wrong.append("more than 3 infographics")
texts = [(i["title"] + i["teaser"] + i["summary"]).lower() for i in items]
if sum("trump" in t and "canad" not in t for t in texts) > 1:  # Canada-US trade does not count
    wrong.append("more than 1 Trump story")
wrong += [f"{key_of(i['url'])}: in the list for over 5 days, or back from an earlier list" for i in items if now - first.get(i["url"], now) > STAY * 86400]
if len({i["url"] for i in items}) < len(items):
    wrong.append("a story is in twice")
episode = max((i for i in feed["items"] if i.get("listen")), key=lambda i: i["at"], default=None)
if episode:  # after the checks above, since it counts for none of them
    points, watch = [tidy(p) for p in episode.get("points") or []], tidy(episode.get("watch")) or None
    teaser = tidy(episode.get("teaser"))
    if teaser and 3 <= len(points) <= 5 and max(map(len, points)) <= 200:
        items.insert(LISTEN_RANK - 1, {
            "url": episode["url"], "title": episode["title"], "source": episode["source"], "topic": feed["sources"][episode["source"]]["topic"],
            "published": episode["at"], "key": episode["key"] if episode.get("pic") else None, "visual": False, "listen": 1,
            "teaser": teaser, "summary": " ".join(p if p[-1] in ".!?" else p + "." for p in points), "points": points, "watch": watch,
        })
        for rank, item in enumerate(items, 1):
            item["rank"] = rank
    else:  # never a reason to hold back the whole list
        print("Left out the audio episode, its copy is incomplete:", episode["title"])

if wrong:
    sys.exit("Not published:\n" + "\n".join(wrong))

preview = {"preview": True} if "--preview" in sys.argv else {}
(ROOT / "picks.json").write_text(json.dumps({"version": 1, "at": now, **preview, "today": today, "items": items}, ensure_ascii=False, indent=1) + "\n")
history = {u: t for u, t in load("history.json", {}).items() if t > now - 60 * 86400}
for item in [] if preview else items:
    history.setdefault(item["url"], now)
for url in [] if preview else [s["url"] for story in today for s in story["sources"]]:  # so that a briefing story does not come back as new
    history.setdefault(url, now)
(ROOT / "history.json").write_text(json.dumps(history, indent=0) + "\n")
if not preview:
    lines = {id: line for id, line in {**lines, **had}.items() if id not in (draft.get("closed") or []) and still_open(line)}
    for id in sorted((i for i in lines if lines[i]["due"] == "open"), key=lambda i: lines[i]["since"])[:max(0, len(lines) - MOST_LINES)]:
        del lines[id]  # the oldest with no date make room
    (ROOT / "watch.json").write_text(json.dumps(lines, ensure_ascii=False, indent=1) + "\n")
written = [i for i in items if not i.get("listen")]
print(len(written), "stories,", sum(key_of(i["url"]) not in old for i in written), "new:", dict(news), "+", sum(i["visual"] for i in items), "infographics,", sum("points" in i for i in written), "with points,", len(items) - len(written), "to listen to,", len(today), "in today:", dict(kinds), "|", len(load("watch.json", {})), "watch lines open")
if "--check" not in sys.argv:
    git("add", "picks.json", "history.json", *([] if preview else ["watch.json"]))
    git("commit", "-q", "-m", "Daily picks")
    git("push", "-q", "origin", "HEAD:refs/heads/picks")
    print("Pushed to picks")
