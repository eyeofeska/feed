"""Shows Claude what to pick from. Writes nothing but work/.

python3 prep.py            the candidate headlines, one line each
python3 prep.py KEY KEY..  the openings of those articles
"""
import hashlib
import json
import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).parent
WORK = ROOT / "work"
MOST = {"world": 60, "land": 32, "tech": 32, "architecture": 26, "hopeful": 20}  # headlines shown per topic
PER_SOURCE = 4
MAX_AGE = {"world": 16, "tech": 30, "hopeful": 30, "architecture": 45, "land": 60}  # days; analysis and how-to keep
WIRES = {"bbc", "guardian", "aljazeera", "globalvoices"}  # plain news, shown for 3 days
COUNTRIES = {  # shown in a block of their own, newest first, so that the other world sources do not crowd them out
    "Canada": {"policymag", "policyoptions", "conversationca", "globalnews", "cdhowe"},
    "Portugal": {"ptresident", "econews", "ecohabitacao", "ferroviario", "shifter"},
}
PER_COUNTRY_SOURCE = 6
FRESH, WAIT = 40, 300  # minutes that headlines count as new, and seconds to wait for a new collection


def git(*args, binary=False):
    out = subprocess.run(["git", "-C", str(ROOT), *args], check=True, capture_output=True).stdout
    return out if binary else out.decode()


def load(name, default):
    path = ROOT / name
    return json.loads(path.read_text()) if path.exists() else default


def collect():
    """Starts the collector on GitHub and waits for its headlines. Whatever goes wrong, the run goes on with those already there."""
    def head():
        return git("ls-remote", "origin", "refs/heads/data").split()[0]
    try:
        git("fetch", "-q", "--depth", "1", "origin", "data")
        age = time.time() - json.loads(git("show", "FETCH_HEAD:feed.json"))["at"]
        if age < FRESH * 60:
            return f"Headlines were {age / 60:.0f} minutes old, no new collection needed."
        before, start = head(), time.time()
        subprocess.run(["gh", "api", "-X", "POST", "repos/eyeofeska/feed/actions/workflows/build.yml/dispatches", "-f", "ref=main"], check=True, capture_output=True, timeout=60)
        while time.time() - start < WAIT:
            time.sleep(10)
            if head() != before:
                return f"New headlines collected in {time.time() - start:.0f} seconds."
        return f"The new collection was not ready after {WAIT // 60} minutes, going on with the last one."
    except (subprocess.SubprocessError, OSError, ValueError, KeyError, IndexError) as error:
        detail = getattr(error, "stderr", None) or b""
        return f"Could not start a new collection, going on with the last one: {type(error).__name__} {detail if isinstance(detail, str) else detail.decode()}".strip()[:300]


def followed(feed, now):
    """The watch lines still open, each with the newer headlines that hold all its words."""
    lines = load("watch.json", {})
    print("\n== OPEN WATCH LINES (id | since | due | story | what to watch), under each the newer headlines with its words, to be judged")
    for id, line in sorted(lines.items(), key=lambda x: (x[1]["due"] == "open", x[1]["due"], x[1]["since"])):
        print(f"{id} | {time.strftime('%-d %b', time.gmtime(line['since'] + 9 * 3600))} | {line['due']} | {line['title']} | {line['watch']}")
        words = [re.compile(r"\b" + re.escape(w), re.I) for w in line["words"]]
        hits = [i for i in feed["items"] if i["at"] > line["since"] - 86400 and i["url"] not in line["urls"] and all(w.search(i["title"] + " " + i["blurb"]) for w in words)]
        for item in sorted(hits, key=lambda i: -i["at"])[:4]:
            print(f"   {item['key']} | {feed['sources'][item['source']]['name']} | {(now - item['at']) / 86400:.0f}d | {item['title']}")
    if not lines:
        print("(none)")


def main():
    WORK.mkdir(exist_ok=True)
    if sys.argv[1:] == ["--fresh"]:
        print(collect())
        del sys.argv[1:]
    if len(sys.argv) > 1:
        items = {i["key"]: i for i in json.loads((WORK / "feed.json").read_text())["items"]}
        ref = (WORK / "ref").read_text()
        for key in sys.argv[1:]:
            if key not in items:
                print(f"### {key} | not in feed.json any more\n")
                continue
            item = items[key]
            try:
                text = git("show", f"{ref}:text/{key}.txt").strip()
            except subprocess.CalledProcessError:
                text = ""
            print(f"### {key} | {item['title']}\n{text[:1300] or '(no text, blurb only) ' + item['blurb']}\n")
        return
    git("fetch", "-q", "--depth", "1", "origin", "data")
    ref = git("rev-parse", "FETCH_HEAD").strip()
    (WORK / "ref").write_text(ref)
    raw = git("show", f"{ref}:feed.json")
    (WORK / "feed.json").write_text(raw)
    feed, now = json.loads(raw), time.time()
    first = load("history.json", {})
    last = load("picks.json", {"items": []})
    have = {i["url"] for i in last["items"]}
    try:
        lessons = json.loads(git("show", f"{ref}:lessons.json"))
    except subprocess.CalledProcessError:
        lessons = {}
    print(f"Collected {(now - feed['at']) / 3600:.1f} hours ago. dN = first picked N days ago, LESSON = hand-picked older article, its age is unknown unless the blurb names the year.")
    if last.get("preview"):
        print("The current list was an early preview, made by day. Treat it as any current list. Its briefing does not count as yesterday's: update it freely.")
    print("\n== CURRENT LIST (key | days in the list | topic | publication | title | teaser)")
    for item in last["items"]:
        if item.get("listen"):  # publish.py adds audio episodes by itself
            continue
        days = (now - first.get(item["url"], last["at"])) / 86400
        kind = "infographic" if item["visual"] else item["topic"]
        full = "" if item.get("points") else " | summary only"
        print(f"{hashlib.sha1(item['url'].encode()).hexdigest()[:12]} | {days:.0f}d | {kind} | {feed['sources'].get(item['source'], {}).get('name', item['source'])} | {item['title']} | {item['teaser']}{full}")
    followed(feed, now)
    print("\nCANDIDATES (none is in the current list; one with a dN has been in an earlier list)")
    blocks = [(topic, None) for topic in feed["topics"]]
    at = [topic for topic, _ in blocks].index("world") + 1
    blocks[at:at] = [("world", country) for country in COUNTRIES]
    for topic, country in blocks:
        print(f"\n== {topic}{', ' + country if country else ''}")
        count, news, charts = {}, [], []
        for item in sorted(feed["items"], key=lambda i: -i["at"]):
            source = feed["sources"][item["source"]]
            age = (now - item["at"]) / 86400
            visual = bool(source.get("visual"))
            if country != next((c for c, ids in COUNTRIES.items() if item["source"] in ids), None):
                continue
            if source["topic"] != topic or item["filler"] or item.get("listen") or item["url"] in have:
                continue
            most = 30 if visual else 3 if item["source"] in WIRES else MAX_AGE[topic]
            if age > most and not source.get("place"):
                continue
            nth = count[item["source"]] = count.get(item["source"], 0) + 1
            if nth <= (3 if visual else PER_COUNTRY_SOURCE if country else PER_SOURCE):
                (charts if visual else news).append((item["url"] not in lessons, nth, age, item))
        # every publication's newest first, then the second ones, so that slow ones are not crowded out
        shown = sorted(news, key=lambda n: n[:3])[:MOST[topic]] + sorted(charts, key=lambda n: n[:3])[:10]
        for plain, _, age, item in sorted(shown, key=lambda n: n[2]):
            source = feed["sources"][item["source"]]
            marks = f" d{int((now - first[item['url']]) / 86400)}" if item["url"] in first else ""
            old = "LESSON" if not plain else f"{age * 24:.0f}h" if age < 2 else f"{age:.0f}d"
            print(f"{item['key']}{marks} | {source['name']}{' INFOGRAPHIC' if source.get('visual') else ''} | {old} | {item['title']} | {item['blurb'][:110]}")


main()
