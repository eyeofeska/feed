"""What each tab would show, ranked as the widget does without votes. Reads data/feed.json, writes test/shown.txt."""
import json, sys, time
from pathlib import Path
d = json.load(open(sys.argv[1])); now = d["at"]; out = []
for topic in d["topics"]:
    count, rows = {}, []
    for x in d["items"]:
        s = d["sources"][x["source"]]
        if s["topic"] != topic or s.get("visual"): continue
        n = count[x["source"]] = count.get(x["source"], 0) + 1
        rows.append((-min(4, (now - x["at"]) / 86400 * (.8 if topic == "world" else .15)) - n * .9 - 5 * x["filler"], s["name"], x))
    rows.sort(key=lambda r: -r[0])
    out.append(f"\n== {topic}: {len(rows)} articles, {len(count)} sources")
    out += [f"{time.strftime('%m-%d', time.gmtime(x['at']))} pic{x['pic']} text{x['text']} {'sheet' if 'cell' in x else '-----'} | {name} | {x['title'][:100]}" for _, name, x in [r for r in rows if "cell" in r[2]][:13]]
    out.append("   all: " + ", ".join(f"{d['sources'][k]['name']} {v}" for k, v in count.items()))
Path(sys.argv[2]).write_text("\n".join(out))
