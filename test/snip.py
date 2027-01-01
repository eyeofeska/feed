import re, requests, sys
sys.path.insert(0, ".")
import build, json
d = json.load(open("data/feed.json"))
out = []
for x in [x for x in d["items"] if x["source"] == "archdaily"][:3]:
    p = build.load(x["url"], 5_000_000).decode("utf-8", "replace")
    out.append(x["url"])
    out += ["  free: " + re.sub(r"\s+", " ", p[max(0, m.start() - 200):m.end() + 250]) for m in re.finditer("isAccessibleForFree", p)]
    out += ["  meter: " + re.sub(r"\s+", " ", p[max(0, m.start() - 100):m.end() + 500]) for m in list(re.finditer("piano-meter", p))[:3]]
open("test/snip.txt", "w").write("\n".join(out))
