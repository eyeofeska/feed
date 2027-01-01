"""Shows Claude what to pick from. Writes nothing but work/.

python3 prep.py            the candidate headlines, one line each
python3 prep.py KEY KEY..  the openings of those articles
"""
import json
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).parent
WORK = ROOT / "work"
MOST = {"world": 60, "land": 26, "tech": 20, "architecture": 22, "hopeful": 18}  # headlines shown per topic
PER_SOURCE = 5
MAX_AGE = {"world": 3, "tech": 10, "hopeful": 14}  # days; land and architecture keep


def git(*args, binary=False):
    out = subprocess.run(["git", "-C", str(ROOT), *args], check=True, capture_output=True).stdout
    return out if binary else out.decode()


def load(name, default):
    path = ROOT / name
    return json.loads(path.read_text()) if path.exists() else default


def main():
    WORK.mkdir(exist_ok=True)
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
    have = {i["url"] for i in load("picks.json", {"items": []})["items"]}
    print(f"Collected {(now - feed['at']) / 3600:.1f} hours ago. * = in the current list (its copy can be reused), d = days since first picked.")
    for topic in feed["topics"]:
        print(f"\n== {topic}")
        count, shown, charts = {}, 0, 0
        for item in sorted(feed["items"], key=lambda i: -i["at"]):
            source = feed["sources"][item["source"]]
            age = (now - item["at"]) / 86400
            visual = bool(source.get("visual"))
            if source["topic"] != topic or item["filler"] or (charts >= 10 if visual else shown >= MOST[topic]):
                continue
            if age > (14 if visual else MAX_AGE.get(topic, 45)) and not source.get("place"):
                continue
            if count.get(item["source"], 0) >= (3 if visual else PER_SOURCE):
                continue
            count[item["source"]] = count.get(item["source"], 0) + 1
            shown += not visual
            charts += visual
            marks = ("*" if item["url"] in have else "") + (f" d{int((now - first[item['url']]) / 86400)}" if item["url"] in first else "")
            print(f"{item['key']}{marks} | {source['name']}{' INFOGRAPHIC' if visual else ''} | {f'{age * 24:.0f}h' if age < 2 else f'{age:.0f}d'} | {item['title']} | {item['blurb'][:110]}")


main()
